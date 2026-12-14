//! The hub's listeners.
//!
//! - Port 8765 speaks plain HTTP and TLS on the same port: the first byte of a connection says which
//!   (0x16 starts a TLS handshake). TLS there uses the hub's own certificate (access.rs), which the apps
//!   trust by its pin; home-network devices and old apps use plain HTTP.
//! - The HTTPS port (options https_port and https_domain) uses the real certificate in
//!   <ssl>/<domain>/fullchain.pem and privkey.pem, read again once the files change (looked at at most
//!   once a minute), for browsers and players that want a certificate they already trust.
//!
//! Every request carries a `Conn` (access.rs): who from, and whether it came over TLS.

use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime};

use axum::Router;
use axum::extract::ConnectInfo;
use hyper_util::rt::{TokioExecutor, TokioIo};
use hyper_util::server::conn::auto::Builder;
use hyper_util::service::TowerToHyperService;
use rustls::pki_types::pem::PemObject;
use rustls::pki_types::{CertificateDer, PrivateKeyDer};
use rustls::server::{ClientHello, ResolvesServerCert};
use rustls::sign::CertifiedKey;
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::net::TcpStream;
use tokio_rustls::TlsAcceptor;

use crate::access::Conn;

/// A certificate and key in two PEM files, and the pair last read from them.
#[derive(Debug)]
pub struct CertFiles {
    cert: PathBuf,
    key: PathBuf,
    look_every: Duration,
    st: Mutex<CertState>,
}

#[derive(Debug, Default)]
struct CertState {
    pair: Option<Arc<CertifiedKey>>,
    modified: Option<SystemTime>,
    looked: Option<Instant>,
}

impl CertFiles {
    pub fn new(cert: PathBuf, key: PathBuf, look_every: Duration) -> CertFiles {
        CertFiles { cert, key, look_every, st: Mutex::new(CertState::default()) }
    }

    fn load(&self) -> Result<CertifiedKey, String> {
        let certs = CertificateDer::pem_file_iter(&self.cert)
            .and_then(|i| i.collect::<Result<Vec<_>, _>>())
            .map_err(|e| format!("{}: {e}", self.cert.display()))?;
        let key = PrivateKeyDer::from_pem_file(&self.key).map_err(|e| format!("{}: {e}", self.key.display()))?;
        let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
        CertifiedKey::from_der(certs, key, &provider).map_err(|e| e.to_string())
    }

    /// The pair to answer with: the last one read, read again when the certificate file changed.
    pub fn get(&self) -> Option<Arc<CertifiedKey>> {
        let mut s = self.st.lock().unwrap();
        if s.pair.is_some() && s.looked.is_some_and(|t| t.elapsed() < self.look_every) {
            return s.pair.clone();
        }
        s.looked = Some(Instant::now());
        let modified = match std::fs::metadata(&self.cert).and_then(|m| m.modified()) {
            Ok(m) => m,
            Err(e) => {
                logf!("https: {}: {e}", self.cert.display());
                return s.pair.clone();
            }
        };
        if s.pair.is_some() && s.modified == Some(modified) {
            return s.pair.clone();
        }
        let renewed = s.pair.is_some();
        match self.load() {
            Ok(p) => {
                s.pair = Some(Arc::new(p));
                s.modified = Some(modified);
                let dir = self.cert.parent().unwrap_or(Path::new("")).display();
                if renewed {
                    logf!("https: the certificate in {dir} was renewed; using it");
                } else {
                    logf!("https: using the certificate in {dir}");
                }
            }
            Err(e) => logf!("https: {e}"),
        }
        s.pair.clone()
    }
}

impl ResolvesServerCert for CertFiles {
    fn resolve(&self, _: ClientHello<'_>) -> Option<Arc<CertifiedKey>> {
        self.get()
    }
}

/// The folder for `domain` under `ssl`, when the domain is one folder name (no HTTPS otherwise).
pub fn cert_dir(ssl: &Path, domain: &str) -> Option<PathBuf> {
    let one = !domain.is_empty()
        && domain != "."
        && domain != ".."
        && !domain.contains(['/', '\\'])
        && Path::new(domain).file_name().is_some_and(|f| f == domain);
    one.then(|| ssl.join(domain))
}

/// TLS 1.2 and up, the certificate from `certs`, HTTP/1.1 and HTTP/2.
pub fn server_config(certs: Arc<CertFiles>) -> rustls::ServerConfig {
    let mut c = rustls::ServerConfig::builder_with_provider(Arc::new(rustls::crypto::aws_lc_rs::default_provider()))
        .with_protocol_versions(&[&rustls::version::TLS13, &rustls::version::TLS12])
        .expect("tls versions")
        .with_no_client_auth()
        .with_cert_resolver(certs);
    c.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
    c
}

async fn serve_conn<S>(io: S, router: Router, conn: Conn)
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let svc = TowerToHyperService::new(
        router
            .layer(axum::Extension(conn))
            .layer(axum::Extension(ConnectInfo::<SocketAddr>(conn.peer))),
    );
    let _ = Builder::new(TokioExecutor::new())
        .serve_connection_with_upgrades(TokioIo::new(io), svc)
        .await;
}

/// Plain HTTP and TLS on one port: a connection whose first byte is 0x16 gets TLS with `tls`.
pub async fn serve_split(l: tokio::net::TcpListener, router: Router, tls: Option<TlsAcceptor>) {
    loop {
        let (tcp, peer) = match l.accept().await {
            // An IPv4 caller on the dual-stack socket comes as ::ffff:a.b.c.d: logged and checked as a.b.c.d, like Go.
            Ok((tcp, peer)) => (tcp, SocketAddr::new(peer.ip().to_canonical(), peer.port())),
            Err(e) => {
                logf!("listen: {e}");
                tokio::time::sleep(Duration::from_millis(100)).await;
                continue;
            }
        };
        let tls = tls.clone();
        let r = router.clone();
        tokio::spawn(async move {
            let _ = tcp.set_nodelay(true);
            // A client that sends nothing for 10 s is dropped.
            let first = match tokio::time::timeout(Duration::from_secs(10), peek_byte(&tcp)).await {
                Ok(Some(b)) => b,
                _ => return,
            };
            match (first, tls) {
                (0x16, Some(tls)) => {
                    if let Ok(Ok(s)) = tokio::time::timeout(Duration::from_secs(10), tls.accept(tcp)).await {
                        serve_conn(s, r, Conn { peer, tls: true }).await;
                    }
                }
                (0x16, None) => {}
                _ => serve_conn(tcp, r, Conn { peer, tls: false }).await,
            }
        });
    }
}

async fn peek_byte(tcp: &TcpStream) -> Option<u8> {
    let mut b = [0u8; 1];
    match tcp.peek(&mut b).await {
        Ok(1) => Some(b[0]),
        _ => None,
    }
}

/// TLS only on `l`.
pub async fn serve_tls(l: tokio::net::TcpListener, router: Router, tls: TlsAcceptor) {
    loop {
        let (tcp, peer) = match l.accept().await {
            // An IPv4 caller on the dual-stack socket comes as ::ffff:a.b.c.d: logged and checked as a.b.c.d, like Go.
            Ok((tcp, peer)) => (tcp, SocketAddr::new(peer.ip().to_canonical(), peer.port())),
            Err(e) => {
                logf!("https: {e}");
                tokio::time::sleep(Duration::from_millis(100)).await;
                continue;
            }
        };
        let tls = tls.clone();
        let r = router.clone();
        tokio::spawn(async move {
            if let Ok(Ok(s)) = tokio::time::timeout(Duration::from_secs(10), tls.accept(tcp)).await {
                serve_conn(s, r, Conn { peer, tls: true }).await;
            }
        });
    }
}

/// Starts HTTPS on `port` for `domain`'s certificate under `ssl`, beside port 8765.
pub async fn start_https(router: Router, port: u16, ssl: &Path, domain: &str) {
    let Some(dir) = cert_dir(ssl, domain) else {
        logf!("https: {domain:?} isn't one folder name in {}; no HTTPS", ssl.display());
        return;
    };
    let l = match tokio::net::TcpListener::bind(("::", port)).await {
        Ok(l) => l,
        Err(_) => match tokio::net::TcpListener::bind(("0.0.0.0", port)).await {
            Ok(l) => l,
            Err(e) => {
                logf!("https: {e}");
                return;
            }
        },
    };
    logf!("https on :{port} with the certificate in {}", dir.display());
    let certs = Arc::new(CertFiles::new(dir.join("fullchain.pem"), dir.join("privkey.pem"), Duration::from_secs(60)));
    tokio::spawn(serve_tls(l, router, TlsAcceptor::from(Arc::new(server_config(certs)))));
}

/// Binds a port on every address, IPv6 and IPv4 alike where the machine allows.
pub async fn bind(port: u16) -> std::io::Result<tokio::net::TcpListener> {
    match tokio::net::TcpListener::bind(("::", port)).await {
        Ok(l) => Ok(l),
        Err(_) => tokio::net::TcpListener::bind(("0.0.0.0", port)).await,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn one_folder_name() {
        let s = Path::new("/ssl");
        assert_eq!(cert_dir(s, "home.example.org"), Some(PathBuf::from("/ssl/home.example.org")));
        for bad in ["", ".", "..", "a/b", "../x", "a\\b"] {
            assert_eq!(cert_dir(s, bad), None, "{bad}");
        }
    }

    /// A throwaway self-signed pair, as a renewal would leave it, with the files' time set exactly.
    fn write_cert(cert: &Path, key: &Path, name: &str, modified: SystemTime) -> Vec<u8> {
        let pair = rcgen::KeyPair::generate_for(&rcgen::PKCS_ECDSA_P256_SHA256).unwrap();
        let mut params = rcgen::CertificateParams::new(Vec::<String>::new()).unwrap();
        params.distinguished_name.push(rcgen::DnType::CommonName, name);
        let c = params.self_signed(&pair).unwrap();
        std::fs::write(cert, c.pem()).unwrap();
        std::fs::write(key, pair.serialize_pem()).unwrap();
        for p in [cert, key] {
            std::fs::File::options().write(true).open(p).unwrap().set_modified(modified).unwrap();
        }
        c.der().to_vec()
    }

    fn served(c: &CertFiles) -> Vec<u8> {
        c.get().expect("a certificate").cert[0].to_vec()
    }

    #[test]
    fn reloading_cert_follows_renewal() {
        let d = tempfile::tempdir().unwrap();
        let (cert, key) = (d.path().join("fullchain.pem"), d.path().join("privkey.pem"));
        let start = SystemTime::now() - Duration::from_secs(3600);
        let first = write_cert(&cert, &key, "first", start);
        let c = CertFiles::new(cert.clone(), key.clone(), Duration::from_millis(300));
        assert_eq!(served(&c), first);
        // Renewed, but not yet time to look again: the old one is still served.
        let second = write_cert(&cert, &key, "second", start + Duration::from_secs(600));
        assert_eq!(served(&c), first, "looked again too soon");
        std::thread::sleep(Duration::from_millis(400));
        assert_eq!(served(&c), second, "renewal not picked up");
        let third = write_cert(&cert, &key, "third", start + Duration::from_secs(1200));
        std::thread::sleep(Duration::from_millis(400));
        assert_eq!(served(&c), third, "second renewal not picked up");
    }

    #[test]
    fn reloading_cert_waits_for_files() {
        let d = tempfile::tempdir().unwrap();
        let (cert, key) = (d.path().join("fullchain.pem"), d.path().join("privkey.pem"));
        let c = CertFiles::new(cert.clone(), key.clone(), Duration::from_millis(300));
        assert!(c.get().is_none(), "no files yet");
        let later = write_cert(&cert, &key, "later", SystemTime::now() - Duration::from_secs(60));
        assert_eq!(served(&c), later, "files written later should be used at once");
    }
}

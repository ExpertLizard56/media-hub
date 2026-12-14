//! Who gets in. Reaching the hub from outside the house goes through one port forwarded on the home router:
//!
//! - The port speaks plain HTTP and TLS (listen.rs). The TLS certificate is the hub's own, made once and
//!   kept in <root>/tls; the app trusts that certificate alone (its fingerprint, pin.txt).
//! - From the home network (and VPNs into it) everything works with no key.
//! - From anywhere else: TLS with the hub key (X-Hub-Key), except a new device's first install,
//!   /i/<install code>, and an app pairing, /pair/<install code>, which hands it a key of its own, the
//!   certificate's fingerprint and the internet address. Browsing diagnostics stays home-only.
//! - Pairing at home without the code: while <root>/pair-home-until.txt holds a time to come (RFC 3339),
//!   an app on the home network that asks /pair/home is paired as if it had the install code.
//!
//! The shared key and install code are in access.json; each paired device's own key in devices.json, so
//! one device can be blocked or removed on the hub's page (admin.rs) without the others. Blocking works
//! from outside the home only (at home no key is asked for).

use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use axum::extract::{Request, State};
use axum::http::{HeaderValue, Method, StatusCode, header};
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use base64::Engine;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;

use crate::hub::{GoTime, is_home, json, not_found, parse_time, random_text, read_json, write_json};

pub const KEY_ALPHABET: &str = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
/// Easy to read off a screen and type with a remote: no 0/o, 1/l.
pub const CODE_ALPHABET: &str = "abcdefghjkmnpqrstuvwxyz23456789";

/// How a request reached the hub: who from, and over TLS or not (set by listen.rs for every connection).
#[derive(Debug, Clone, Copy)]
pub struct Conn {
    pub peer: SocketAddr,
    pub tls: bool,
}

impl Conn {
    pub fn ip(&self) -> IpAddr {
        crate::hub::peer_ip(&self.peer)
    }
    pub fn from_home(&self) -> bool {
        is_home(self.ip())
    }
}

/// The request's Conn; a request without one (only in tests) counts as from this machine over plain HTTP.
pub fn conn_of(req: &Request) -> Conn {
    req.extensions().get::<Conn>().copied().unwrap_or(Conn {
        peer: SocketAddr::from(([127, 0, 0, 1], 0)),
        tls: false,
    })
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct Secrets {
    pub key: String,
    #[serde(rename = "installCode")]
    pub install_code: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct PairedDevice {
    pub id: String,
    pub name: String,
    pub key: String,
    pub paired: GoTime,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub blocked: bool,
    /// When it last used the hub from outside the home.
    #[serde(rename = "lastAway", default)]
    pub last_away: GoTime,
}

struct Inner {
    secrets: Secrets,
    devices: HashMap<String, PairedDevice>,
    saved_at: Option<Instant>,
}

/// The shared key, the install code and the paired devices; the page changes them while the hub runs.
pub struct Access {
    root: PathBuf,
    inner: Mutex<Inner>,
}

impl Access {
    /// Reads access.json and devices.json, making the key and install code the first time.
    pub fn load(root: &Path) -> std::io::Result<Access> {
        let file = root.join("access.json");
        let mut secrets: Secrets = read_json(&file).unwrap_or_default();
        if secrets.key.is_empty() || secrets.install_code.is_empty() {
            secrets = Secrets {
                key: random_text(32, KEY_ALPHABET),
                install_code: random_text(6, CODE_ALPHABET),
            };
            write_json(&file, &secrets, 0o600)?;
            crate::event!("access_created");
        }
        let list: Vec<PairedDevice> = read_json(&root.join("devices.json")).unwrap_or_default();
        Ok(Access {
            root: root.to_path_buf(),
            inner: Mutex::new(Inner {
                secrets,
                devices: list.into_iter().map(|d| (d.id.clone(), d)).collect(),
                saved_at: None,
            }),
        })
    }

    pub fn install_code(&self) -> String {
        self.inner.lock().unwrap().secrets.install_code.clone()
    }

    /// Replaces the install code: nobody can pair or install with the old one. Paired devices keep working.
    pub fn new_install_code(&self) -> std::io::Result<()> {
        let mut i = self.inner.lock().unwrap();
        i.secrets.install_code = random_text(6, CODE_ALPHABET);
        crate::event!("install_code_changed");
        write_json(&self.root.join("access.json"), &i.secrets, 0o600)
    }

    /// Gives the device a key of its own (a new one each time it pairs) and returns it.
    pub fn pair(&self, id: &str, name: &str) -> String {
        let mut i = self.inner.lock().unwrap();
        let d = i.devices.entry(id.to_string()).or_insert_with(|| PairedDevice {
            id: id.to_string(),
            ..Default::default()
        });
        d.name = name.to_string();
        d.key = random_text(32, KEY_ALPHABET);
        d.paired = GoTime::now();
        d.blocked = false;
        let key = d.key.clone();
        self.save(&mut i);
        key
    }

    /// Whether a key may use the hub from outside: the shared key, or a device's own while it isn't
    /// blocked. The device is "" for the shared key or an unknown one.
    pub fn allowed(&self, key: &str) -> (String, bool) {
        if key.is_empty() {
            return (String::new(), false);
        }
        let mut i = self.inner.lock().unwrap();
        if bool::from(key.as_bytes().ct_eq(i.secrets.key.as_bytes())) {
            return (String::new(), true);
        }
        let found = i
            .devices
            .values()
            .find(|d| !d.key.is_empty() && bool::from(key.as_bytes().ct_eq(d.key.as_bytes())))
            .map(|d| (d.id.clone(), d.blocked));
        match found {
            None => (String::new(), false),
            Some((id, true)) => (id, false),
            Some((id, false)) => {
                if let Some(d) = i.devices.get_mut(&id) {
                    d.last_away = GoTime::now();
                }
                // Last-seen times are saved at most every 10 minutes, not on every request.
                if i.saved_at.is_none_or(|t| t.elapsed() > Duration::from_secs(600)) {
                    self.save(&mut i);
                }
                (id, true)
            }
        }
    }

    /// Every device, by name.
    pub fn list(&self) -> Vec<PairedDevice> {
        let i = self.inner.lock().unwrap();
        let mut out: Vec<PairedDevice> = i.devices.values().cloned().collect();
        out.sort_by(|a, b| a.name.cmp(&b.name).then(a.id.cmp(&b.id)));
        out
    }

    /// Gives a device the name shown on the page; a device that never paired gets an entry with no key.
    pub fn rename(&self, id: &str, name: &str) {
        let mut i = self.inner.lock().unwrap();
        let d = i.devices.entry(id.to_string()).or_insert_with(|| PairedDevice {
            id: id.to_string(),
            ..Default::default()
        });
        d.name = name.to_string();
        self.save(&mut i);
    }

    pub fn set_blocked(&self, id: &str, blocked: bool) {
        let mut i = self.inner.lock().unwrap();
        if let Some(d) = i.devices.get_mut(id) {
            d.blocked = blocked;
            crate::event!("device_blocked", "device" => id, "blocked" => blocked);
            self.save(&mut i);
        }
    }

    /// Forgets a device: its key stops working and its logs go.
    pub fn remove(&self, id: &str, diagnostics: &Path) {
        {
            let mut i = self.inner.lock().unwrap();
            i.devices.remove(id);
            self.save(&mut i);
        }
        crate::event!("device_removed", "device" => id);
        if let Err(e) = std::fs::remove_dir_all(diagnostics.join(id))
            && e.kind() != std::io::ErrorKind::NotFound
        {
            logf!("devices: removing {id}'s logs: {e}");
        }
    }

    fn save(&self, i: &mut Inner) {
        let mut list: Vec<&PairedDevice> = i.devices.values().collect();
        list.sort_by(|a, b| a.id.cmp(&b.id));
        if let Err(e) = write_json(&self.root.join("devices.json"), &list, 0o600) {
            logf!("devices: {e}");
        }
        i.saved_at = Some(Instant::now());
    }
}

/// Box and device ids are the app's own random ids: letters, digits and dashes, so safe as folder names.
pub fn valid_id(id: &str) -> bool {
    (1..=64).contains(&id.len()) && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
}

/// Whether home pairing is open now: pair-home-until.txt holds a time still to come.
pub fn home_pairing_open(root: &Path) -> bool {
    std::fs::read_to_string(root.join("pair-home-until.txt"))
        .ok()
        .and_then(|t| parse_time(&t))
        .is_some_and(|until| chrono::Utc::now() < until)
}

/// What an app needs to use this hub from anywhere.
#[derive(Serialize)]
struct Pairing {
    key: String,
    pin: String,
    #[serde(rename = "remoteUrl")]
    remote_url: String,
}

/// Answers an app that was given this hub's address and install code: a key of the device's own
/// (?id=<its diagnostics id>&name=<its name>; one is made up for an app that sends none).
fn serve_pair(hub: &crate::App, req: &Request) -> Response {
    let pin = match std::fs::read_to_string(hub.hub.paths.tls().join("pin.txt")) {
        Ok(p) => p.trim().to_string(),
        Err(_) => return crate::hub::error(StatusCode::SERVICE_UNAVAILABLE, "no certificate yet"),
    };
    let q = query_map(req.uri().query());
    let mut id = q.get("id").cloned().unwrap_or_default();
    if !valid_id(&id) {
        id = format!("device-{}", random_text(12, CODE_ALPHABET));
    }
    let mut name = q.get("name").map(|n| n.trim().to_string()).unwrap_or_default();
    if name.is_empty() || name.len() > 80 {
        name = "Device".into();
    }
    let from = conn_of(req).ip();
    crate::event!("app_paired", "from" => from, "device" => id.as_str(), "name" => name.as_str());
    let p = Pairing {
        key: hub.access.pair(&id, &name),
        pin,
        remote_url: hub.hub.options.remote_url(),
    };
    let mut r = json(&p);
    r.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    r
}

/// A query string's values, decoded (the last of a repeated name wins... the first, as Go's Get).
pub fn query_map(q: Option<&str>) -> HashMap<String, String> {
    let mut out = HashMap::new();
    for (k, v) in form_urlencoded_pairs(q.unwrap_or("")) {
        out.entry(k).or_insert(v);
    }
    out
}

fn form_urlencoded_pairs(q: &str) -> Vec<(String, String)> {
    q.split('&')
        .filter(|p| !p.is_empty())
        .map(|p| {
            let (k, v) = p.split_once('=').unwrap_or((p, ""));
            (percent_decode(k), percent_decode(v))
        })
        .collect()
}

pub fn percent_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'+' => out.push(b' '),
            b'%' if i + 2 < b.len() => match std::str::from_utf8(&b[i + 1..i + 3])
                .ok()
                .and_then(|h| u8::from_str_radix(h, 16).ok())
            {
                Some(v) => {
                    out.push(v);
                    i += 2;
                }
                None => out.push(b'%'),
            },
            c => out.push(c),
        }
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// The guard in front of everything: home-network requests through as they are, and from elsewhere only
/// what the top of this file says.
pub async fn guard(State(app): State<crate::App>, req: Request, next: Next) -> Response {
    let conn = conn_of(&req);
    let path = req.uri().path().to_string();
    let get = req.method() == Method::GET;
    let code = app.access.install_code();
    if get && path == format!("/pair/{code}") {
        return serve_pair(&app, &req);
    }
    if get && path == "/pair/home" {
        if conn.from_home() && home_pairing_open(&app.hub.paths.root) {
            return serve_pair(&app, &req);
        }
        return not_found();
    }
    if conn.from_home() || path == "/health" {
        return next.run(req).await;
    }
    if get && path == format!("/i/{code}") {
        crate::event!("remote_install", "from" => conn.ip());
        return crate::apps::newest_apk(&app.hub.paths.updates(), req.headers()).await;
    }
    if !conn.tls {
        return not_found();
    }
    let key = req.headers().get("x-hub-key").and_then(|v| v.to_str().ok()).unwrap_or("");
    let (device, ok) = app.access.allowed(key);
    if !ok {
        crate::event!("remote_refused", "from" => conn.ip(), "path" => path.as_str(), "device" => device.as_str());
        return not_found();
    }
    if get && path.starts_with("/diagnostics/") {
        return not_found(); // the boxes' logs are read at home
    }
    next.run(req).await
}

/// The hub's own certificate (good for 30 years), made the first time, with its pin written beside it.
/// Returns the certificate chain and key, as PEM files on disk.
pub fn load_certificate(tls_dir: &Path) -> Result<(PathBuf, PathBuf), String> {
    let cert = tls_dir.join("cert.pem");
    let key = tls_dir.join("key.pem");
    if !(cert.exists() && key.exists()) {
        std::fs::create_dir_all(tls_dir).map_err(|e| e.to_string())?;
        let pair = rcgen::KeyPair::generate_for(&rcgen::PKCS_ECDSA_P256_SHA256).map_err(|e| e.to_string())?;
        let mut params = rcgen::CertificateParams::new(Vec::<String>::new()).map_err(|e| e.to_string())?;
        params.distinguished_name = rcgen::DistinguishedName::new();
        params.distinguished_name.push(rcgen::DnType::CommonName, "Media Hub");
        use chrono::Datelike;
        let today = chrono::Utc::now() - chrono::Duration::days(1);
        let (m, d) = (today.month() as u8, today.day().min(28) as u8);
        params.not_before = rcgen::date_time_ymd(today.year(), m, d);
        params.not_after = rcgen::date_time_ymd(today.year() + 30, m, d);
        params.key_usages = vec![rcgen::KeyUsagePurpose::DigitalSignature];
        params.extended_key_usages = vec![rcgen::ExtendedKeyUsagePurpose::ServerAuth];
        params.serial_number = Some(rcgen::SerialNumber::from(
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_nanos() as u64)
                .unwrap_or(1)
                .to_be_bytes()
                .to_vec(),
        ));
        let c = params.self_signed(&pair).map_err(|e| e.to_string())?;
        crate::hub::write_atomic(&cert, c.pem().as_bytes(), 0o644).map_err(|e| e.to_string())?;
        crate::hub::write_atomic(&key, pair.serialize_pem().as_bytes(), 0o600).map_err(|e| e.to_string())?;
        crate::event!("certificate_created");
    }
    write_pin(&cert, &tls_dir.join("pin.txt"))?;
    Ok((cert, key))
}

/// Saves the certificate's public-key fingerprint, as OkHttp writes pins: sha256/<base64>.
pub fn write_pin(cert: &Path, pin: &Path) -> Result<(), String> {
    let text = std::fs::read_to_string(cert).map_err(|e| format!("{}: {e}", cert.display()))?;
    let der = pem_first_block(&text).ok_or("no certificate in cert.pem")?;
    let spki = spki_of(&der).ok_or("can't read the certificate")?;
    let sum = Sha256::digest(spki);
    let line = format!("sha256/{}\n", base64::engine::general_purpose::STANDARD.encode(sum));
    crate::hub::write_atomic(pin, line.as_bytes(), 0o644).map_err(|e| e.to_string())
}

fn pem_first_block(text: &str) -> Option<Vec<u8>> {
    let start = text.find("-----BEGIN CERTIFICATE-----")? + "-----BEGIN CERTIFICATE-----".len();
    let end = text[start..].find("-----END")? + start;
    let b64: String = text[start..end].chars().filter(|c| !c.is_whitespace()).collect();
    base64::engine::general_purpose::STANDARD.decode(b64).ok()
}

/// One DER element at the start of `b`: (tag, the element's whole bytes, its content).
fn der_element(b: &[u8]) -> Option<(u8, &[u8], &[u8])> {
    let tag = *b.first()?;
    let first = *b.get(1)? as usize;
    let (len, head) = if first < 0x80 {
        (first, 2)
    } else {
        let n = first & 0x7f;
        if n == 0 || n > 4 {
            return None;
        }
        let mut len = 0usize;
        for i in 0..n {
            len = (len << 8) | *b.get(2 + i)? as usize;
        }
        (len, 2 + n)
    };
    let all = b.get(..head + len)?;
    Some((tag, all, &all[head..]))
}

/// The certificate's SubjectPublicKeyInfo, whole (what pins are a hash of).
pub fn spki_of(cert: &[u8]) -> Option<&[u8]> {
    let (_, _, certificate) = der_element(cert)?;
    let (_, _, tbs) = der_element(certificate)?;
    let mut rest = tbs;
    let mut index = 0;
    // version [0] (optional), serial, signature, issuer, validity, subject, then the key.
    while !rest.is_empty() {
        let (tag, all, _) = der_element(rest)?;
        rest = &rest[all.len()..];
        if index == 0 && tag == 0xa0 {
            continue;
        }
        if index == 5 {
            return Some(all);
        }
        index += 1;
    }
    None
}

impl IntoResponse for Pairing {
    fn into_response(self) -> Response {
        json(&self)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn devices_pair_block_remove() {
        let d = tempfile::tempdir().unwrap();
        let a = Access::load(d.path()).unwrap();
        let shared = a.inner.lock().unwrap().secrets.key.clone();
        assert_eq!(shared.len(), 32);
        assert_eq!(a.install_code().len(), 6);
        assert_eq!(a.allowed(&shared), (String::new(), true));
        let k = a.pair("box-1", "Living Room");
        assert_eq!(a.allowed(&k), ("box-1".into(), true));
        a.set_blocked("box-1", true);
        assert_eq!(a.allowed(&k), ("box-1".into(), false));
        assert_eq!(a.allowed("nope"), (String::new(), false));
        assert_eq!(a.allowed(""), (String::new(), false));
        // A second load reads the same files.
        let b = Access::load(d.path()).unwrap();
        assert_eq!(b.list().len(), 1);
        assert!(b.list()[0].blocked);
        let k2 = b.pair("box-1", "Living Room");
        assert_ne!(k, k2);
        assert_eq!(b.allowed(&k2).1, true, "pairing again unblocks");
        b.remove("box-1", &d.path().join("diagnostics"));
        assert!(b.list().is_empty());
    }

    #[test]
    fn reads_go_devices_file() {
        let d = tempfile::tempdir().unwrap();
        std::fs::write(d.path().join("access.json"), r#"{"key":"K","installCode":"abc234"}"#).unwrap();
        std::fs::write(
            d.path().join("devices.json"),
            r#"[{"id":"x","name":"S26","key":"KK","paired":"2026-11-15T03:20:11.123456789Z","lastAway":"0001-01-01T00:00:00Z"}]"#,
        )
        .unwrap();
        let a = Access::load(d.path()).unwrap();
        assert_eq!(a.install_code(), "abc234");
        assert_eq!(a.list()[0].name, "S26");
        assert!(a.list()[0].last_away.is_zero());
    }

    #[test]
    fn ids_and_queries() {
        assert!(valid_id("c13c8dfc-12ab"));
        assert!(!valid_id("../x"));
        assert!(!valid_id(""));
        let q = query_map(Some("id=box-1&name=Living+Room%20TV&id=2"));
        assert_eq!(q["id"], "box-1");
        assert_eq!(q["name"], "Living Room TV");
        assert_eq!(percent_decode("100%"), "100%");
    }

    #[test]
    fn certificate_and_pin() {
        let d = tempfile::tempdir().unwrap();
        let (cert, _) = load_certificate(d.path()).unwrap();
        let pin = std::fs::read_to_string(d.path().join("pin.txt")).unwrap();
        assert!(pin.starts_with("sha256/") && pin.ends_with("=\n"), "{pin}");
        // Loading again keeps the same certificate and pin.
        let before = std::fs::read(&cert).unwrap();
        load_certificate(d.path()).unwrap();
        assert_eq!(std::fs::read(&cert).unwrap(), before);
        assert_eq!(std::fs::read_to_string(d.path().join("pin.txt")).unwrap(), pin);
    }
}

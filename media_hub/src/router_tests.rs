//! The guard and the apps' routes, through the whole router (as Go's access_test, health_test).

use std::net::SocketAddr;
use std::path::Path;
use std::sync::Arc;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use tower::ServiceExt;

use crate::access::{Access, Conn};
use crate::hub::{Hub, Options, Paths};

pub fn test_app(dir: &Path, options: Options) -> crate::App {
    let paths = Paths {
        root: dir.join("media-hub"),
        share: dir.to_path_buf(),
        ssl: dir.join("ssl"),
        data: dir.join("data"),
    };
    std::fs::create_dir_all(paths.updates()).unwrap();
    std::fs::create_dir_all(paths.diagnostics()).unwrap();
    let hub = Arc::new(Hub::new(paths.clone(), options, "test"));
    let music = crate::music::Library::open(&paths.root);
    crate::App {
        fetcher: crate::music::fetch::Fetcher::new(&paths.root, &hub.options.torbox_api_key, &hub.options.nzbgeek_api_key, music.clone()),
        music,
        antenna: crate::antenna::Antenna::new(&hub.options.hdhomerun, &hub),
        catalog: Arc::new(crate::catalog::Catalog::new(&hub.options.tmdb_api_key, &paths.catalog(), "test")),
        hub,
        access: Arc::new(Access::load(&paths.root).unwrap()),
        boxes: Default::default(),
        shares: Default::default(),
        files: Arc::new(crate::catalog::files::FileTrack::new(&paths.catalog())),
        devices: Arc::new(crate::catalog::devices::DeviceTrack::new(&paths.catalog())),
    }
}

pub async fn call(app: &crate::App, method: &str, path: &str, from: &str, tls: bool) -> (StatusCode, axum::http::HeaderMap, String) {
    call_with(app, Request::builder().method(method).uri(path).body(Body::empty()).unwrap(), from, tls).await
}

pub async fn call_with(app: &crate::App, mut req: Request<Body>, from: &str, tls: bool) -> (StatusCode, axum::http::HeaderMap, String) {
    let peer: SocketAddr = format!("{from}:4000").parse().unwrap();
    req.extensions_mut().insert(Conn { peer, tls });
    let r = crate::router(app.clone()).oneshot(req).await.unwrap();
    let status = r.status();
    let headers = r.headers().clone();
    let body = axum::body::to_bytes(r.into_body(), usize::MAX).await.unwrap();
    (status, headers, String::from_utf8_lossy(&body).into_owned())
}

#[tokio::test]
async fn away_install_over_https() {
    let d = tempfile::tempdir().unwrap();
    let app = test_app(d.path(), Options::default());
    let up = app.hub.paths.updates();
    std::fs::write(up.join("update.json"), r#"{"apk":"tv-9.apk"}"#).unwrap();
    std::fs::write(up.join("tv-9.apk"), "apk").unwrap();
    let code = app.access.install_code();
    for tls in [false, true] {
        let (s, h, b) = call(&app, "GET", &format!("/i/{code}"), "203.0.113.5", tls).await;
        assert_eq!((s, b.as_str()), (StatusCode::OK, "apk"), "tls={tls}");
        assert_eq!(h["content-type"], "application/vnd.android.package-archive");
        assert_eq!(h["content-disposition"], "attachment; filename=\"tv-9.apk\"");
        assert_eq!(call(&app, "GET", "/i/wrong", "203.0.113.5", tls).await.0, StatusCode::NOT_FOUND);
        assert_eq!(call(&app, "GET", "/health", "203.0.113.5", tls).await.0, StatusCode::OK);
        assert_eq!(call(&app, "GET", "/update/update.json", "203.0.113.5", tls).await.0, StatusCode::NOT_FOUND, "no key");
    }
    // At home: the bare address is the install.
    let (s, _, b) = call(&app, "GET", "/", "192.168.1.50", false).await;
    assert_eq!((s, b.as_str()), (StatusCode::OK, "apk"));
}

#[tokio::test]
async fn keys_from_away() {
    let d = tempfile::tempdir().unwrap();
    let app = test_app(d.path(), Options::default());
    std::fs::write(app.hub.paths.updates().join("update.json"), "{}").unwrap();
    let key = app.access.pair("box-1", "Box");
    let with_key = |k: &str| {
        Request::builder().uri("/update/update.json").header("X-Hub-Key", k).body(Body::empty()).unwrap()
    };
    let (s, h, _) = call_with(&app, with_key(&key), "203.0.113.5", true).await;
    assert_eq!(s, StatusCode::OK);
    assert_eq!(h["cache-control"], "no-store");
    assert_eq!(call_with(&app, with_key(&key), "203.0.113.5", false).await.0, StatusCode::NOT_FOUND, "plain HTTP");
    assert_eq!(call_with(&app, with_key("nope"), "203.0.113.5", true).await.0, StatusCode::NOT_FOUND);
    app.access.set_blocked("box-1", true);
    assert_eq!(call_with(&app, with_key(&key), "203.0.113.5", true).await.0, StatusCode::NOT_FOUND, "blocked");
    // Diagnostics are read at home only.
    app.access.set_blocked("box-1", false);
    let req = Request::builder().uri("/diagnostics/").header("X-Hub-Key", &key).body(Body::empty()).unwrap();
    assert_eq!(call_with(&app, req, "203.0.113.5", true).await.0, StatusCode::NOT_FOUND);
    let (s, _, b) = call(&app, "GET", "/diagnostics/", "192.168.1.50", false).await;
    assert_eq!(s, StatusCode::OK);
    assert!(b.contains("<pre>"), "{b}");
}

#[tokio::test]
async fn pair_with_code_and_at_home() {
    let d = tempfile::tempdir().unwrap();
    let app = test_app(
        d.path(),
        Options { remote_address: "pi.example:8766".into(), ..Default::default() },
    );
    let code = app.access.install_code();
    assert_eq!(call(&app, "GET", &format!("/pair/{code}"), "203.0.113.5", true).await.0, StatusCode::SERVICE_UNAVAILABLE);
    crate::access::load_certificate(&app.hub.paths.tls()).unwrap();
    let (s, h, b) = call(&app, "GET", &format!("/pair/{code}?id=box-1&name=Box"), "203.0.113.5", false).await;
    assert_eq!(s, StatusCode::OK);
    assert_eq!(h["cache-control"], "no-store");
    let v: serde_json::Value = serde_json::from_str(&b).unwrap();
    assert_eq!(v["remoteUrl"], "https://pi.example:8766");
    assert!(v["pin"].as_str().unwrap().starts_with("sha256/"));
    assert_eq!(app.access.allowed(v["key"].as_str().unwrap()), ("box-1".into(), true));

    let pair_home = |from: &'static str| {
        let app = app.clone();
        async move { call(&app, "GET", "/pair/home?id=box-2&name=Box", from, false).await.0 }
    };
    assert_eq!(pair_home("192.168.1.50").await, StatusCode::NOT_FOUND, "no window");
    let until = app.hub.paths.root.join("pair-home-until.txt");
    std::fs::write(&until, (chrono::Utc::now() + chrono::Duration::hours(1)).to_rfc3339()).unwrap();
    assert_eq!(pair_home("192.168.1.50").await, StatusCode::OK);
    assert_eq!(pair_home("203.0.113.5").await, StatusCode::NOT_FOUND, "from away");
    std::fs::write(&until, (chrono::Utc::now() - chrono::Duration::minutes(1)).to_rfc3339()).unwrap();
    assert_eq!(pair_home("192.168.1.50").await, StatusCode::NOT_FOUND, "window passed");
}

#[tokio::test]
async fn health_says_where() {
    let d = tempfile::tempdir().unwrap();
    let app = test_app(d.path(), Options { remote_address: "pi.example.com:8766".into(), ..Default::default() });
    for (from, where_, remote) in [
        ("192.168.1.50", "home", Some("https://pi.example.com:8766")),
        ("172.27.66.2", "home", Some("https://pi.example.com:8766")),
        ("203.0.113.9", "away", None),
    ] {
        let (s, h, b) = call(&app, "GET", "/health", from, false).await;
        assert_eq!((s, b.as_str()), (StatusCode::OK, "ok\n"));
        assert_eq!(h["x-hub-where"], where_, "{from}");
        assert_eq!(h.get("x-hub-remote").map(|v| v.to_str().unwrap()), remote, "{from}");
    }
}

#[tokio::test]
async fn diagnostics_upload() {
    let d = tempfile::tempdir().unwrap();
    let app = test_app(d.path(), Options::default());
    let post = |id: &str, body: Vec<u8>, gzip: bool| {
        let mut b = Request::builder().method("POST").uri("/diagnostics").header("X-Box-Id", id).header("X-Box-Name", "Living Room").header("X-Box-Version", "350");
        if gzip {
            b = b.header("Content-Encoding", "gzip");
        }
        b.body(Body::from(body)).unwrap()
    };
    assert_eq!(call_with(&app, post("../x", b"a".to_vec(), false), "192.168.1.50", false).await.0, StatusCode::BAD_REQUEST);
    assert_eq!(call_with(&app, post("box-1", b"nope".to_vec(), true), "192.168.1.50", false).await.0, StatusCode::BAD_REQUEST);
    let mut gz = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
    std::io::Write::write_all(&mut gz, b"2026-11-01T10:00:00Z hello\n").unwrap();
    let body = gz.finish().unwrap();
    assert_eq!(call_with(&app, post("c13c8dfc-12ab", body, true), "192.168.1.50", false).await.0, StatusCode::NO_CONTENT);
    let dir = app.hub.paths.diagnostics().join("c13c8dfc-12ab");
    assert_eq!(std::fs::read_to_string(dir.join("2026-11-01.log")).unwrap(), "2026-11-01T10:00:00Z hello\n");
    let info: serde_json::Value = serde_json::from_slice(&std::fs::read(dir.join("box.json")).unwrap()).unwrap();
    assert_eq!(info["name"], "Living Room");
    assert_eq!(info["version"], "350");
    assert_eq!(app.boxes.label_for("192.168.1.50").unwrap(), "Living Room (c13c8dfc)");
    assert_eq!(call_with(&app, post("box-1", vec![b'a'; crate::apps::MAX_UPLOAD + 1], false), "192.168.1.50", false).await.0, StatusCode::PAYLOAD_TOO_LARGE);
}

#[tokio::test]
async fn login_share_once() {
    let d = tempfile::tempdir().unwrap();
    let app = test_app(d.path(), Options::default());
    let id = "a".repeat(64);
    let put = |id: &str, body: &'static str| Request::builder().method("PUT").uri(format!("/share/{id}")).body(Body::from(body)).unwrap();
    assert_eq!(call_with(&app, put("xyz", "locked"), "192.168.1.50", false).await.0, StatusCode::BAD_REQUEST);
    assert_eq!(call_with(&app, put(&id, ""), "192.168.1.50", false).await.0, StatusCode::BAD_REQUEST);
    assert_eq!(call_with(&app, put(&id, "locked"), "192.168.1.50", false).await.0, StatusCode::NO_CONTENT);
    let (s, h, b) = call(&app, "GET", &format!("/share/{id}"), "192.168.1.51", false).await;
    assert_eq!((s, b.as_str()), (StatusCode::OK, "locked"));
    assert_eq!(h["content-type"], "application/octet-stream");
    assert_eq!(call(&app, "GET", &format!("/share/{id}"), "192.168.1.51", false).await.0, StatusCode::NOT_FOUND, "taken once");
    for i in 0..20 {
        let id = format!("{i:064x}");
        assert_eq!(call_with(&app, put(&id, "x"), "192.168.1.50", false).await.0, StatusCode::NO_CONTENT);
    }
    assert_eq!(call_with(&app, put(&id, "x"), "192.168.1.50", false).await.0, StatusCode::TOO_MANY_REQUESTS);
}

#[tokio::test]
async fn admin_allowed_and_actions() {
    let d = tempfile::tempdir().unwrap();
    let app = test_app(d.path(), Options::default());
    let get = |from: &str, user: &str| {
        let mut r = Request::builder().uri("/admin/");
        if !user.is_empty() {
            r = r.header("X-Remote-User-Id", user);
        }
        let from = from.to_string();
        let app = app.clone();
        let req = r.body(Body::empty()).unwrap();
        async move { call_with(&app, req, &from, false).await }
    };
    for (name, from, user, want) in [
        ("ingress proxy", "172.30.32.2", "", true),
        ("local proxy with user", "127.0.0.1", "user1", true),
        ("local proxy ipv6 with user", "[::1]", "user1", true),
        ("local without user", "127.0.0.1", "", false),
        ("local blank user", "127.0.0.1", "  ", false),
        ("home network with user", "192.168.1.50", "user1", false),
        ("home network", "192.168.1.50", "", false),
    ] {
        let (s, _, _) = get(from, user).await;
        assert_eq!(s == StatusCode::OK, want, "{name}: {s}");
    }
    app.access.pair("box-1", "Box");
    let (s, h, body) = get("172.30.32.2", "").await;
    assert!(s == StatusCode::OK && h["cache-control"] == "no-store" && body.contains("<h1>Media Hub</h1>") && body.contains("Box"), "page: {s}");
    let post = |path: &str, body: &'static str| {
        let req = Request::builder()
            .method("POST")
            .uri(path)
            .header("content-type", "application/x-www-form-urlencoded")
            .body(Body::from(body))
            .unwrap();
        let app = app.clone();
        async move { call_with(&app, req, "172.30.32.2", false).await }
    };
    let (s, h, _) = post("/admin/device/box-1/rename", "name=Bedroom+box").await;
    assert!(s == StatusCode::SEE_OTHER && h["location"] == "/admin/", "rename: {s}");
    assert!(get("172.30.32.2", "").await.2.contains("Bedroom box"), "renamed");
    assert_eq!(post("/admin/device/box-1/block", "").await.0, StatusCode::SEE_OTHER);
    assert!(get("172.30.32.2", "").await.2.contains("blocked"), "blocked");
    assert_eq!(post("/admin/device/box-1/explode", "").await.0, StatusCode::NOT_FOUND);
    assert_eq!(post("/admin/new-code", "").await.0, StatusCode::SEE_OTHER);
    let (s, h, _) = call(&app, "GET", "/admin/everything.zip", "172.30.32.2", false).await;
    assert!(s == StatusCode::OK && h["content-type"] == "application/zip", "everything.zip: {s}");
}

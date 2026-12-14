//! The apps' own needs: updates and first installs, the boxes' diagnostics, and the health check.
//!
//! - GET /update/<file>: the published versions (update.json, developers.json, the APKs), JSON never cached.
//! - GET / and /install: the newest TV app APK (named by updates/update.json's "apk"); /music/install the
//!   Music app's (updates/music).
//! - POST /diagnostics: a box's log lines (X-Box-Id, X-Box-Name, X-Box-Version; gzip allowed), kept by
//!   day in diagnostics/<box>/<day>.log for 30 days. GET /diagnostics/... lists and serves them (home only).
//! - GET /health: "ok", with X-Hub-Where home|away so an app knows where it reached the hub from.

use std::collections::{BTreeMap, HashMap};
use std::io::Read;
use std::path::{Component, Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

use axum::body::{Body, Bytes};
use axum::extract::{Request, State};
use axum::http::{HeaderMap, HeaderValue, StatusCode, header};
use axum::response::{IntoResponse, Response};
use chrono::{Local, Utc};
use serde::Serialize;
use tower::ServiceExt;

use crate::access::{conn_of, valid_id};
use crate::hub::{append_file, error, not_found, rfc3339, write_json};

pub const DIAGNOSTICS_DAYS: u64 = 30;
pub const MAX_UPLOAD: usize = 8 << 20;

/// What the apps' part of the hub remembers between requests.
#[derive(Default)]
pub struct Boxes {
    /// One lock per box, so two uploads from the same box don't interleave lines.
    locks: Mutex<HashMap<String, Arc<tokio::sync::Mutex<()>>>>,
    /// The box last seen at each address ("Living Room (c13c8dfc)"), to name who did what in the hub log.
    by_address: Mutex<HashMap<String, String>>,
}

impl Boxes {
    pub fn label_for(&self, address: &str) -> Option<String> {
        self.by_address.lock().unwrap().get(address).cloned()
    }
    fn lock(&self, id: &str) -> Arc<tokio::sync::Mutex<()>> {
        self.locks.lock().unwrap().entry(id.to_string()).or_default().clone()
    }
}

/// The newest APK in `dir`, as update.json names it.
pub async fn newest_apk(dir: &Path, headers: &HeaderMap) -> Response {
    #[derive(serde::Deserialize)]
    struct Update {
        #[serde(default)]
        apk: String,
    }
    let apk = crate::hub::read_json::<Update>(&dir.join("update.json")).map(|u| u.apk).unwrap_or_default();
    let base_only = !apk.is_empty() && Path::new(&apk).file_name().is_some_and(|f| f.to_string_lossy() == apk);
    if !base_only || apk == "." || apk == ".." {
        return error(StatusCode::NOT_FOUND, "no version published yet");
    }
    let mut r = serve_file(&dir.join(&apk), headers).await;
    if r.status().is_success() {
        let h = r.headers_mut();
        h.insert(header::CONTENT_TYPE, HeaderValue::from_static("application/vnd.android.package-archive"));
        if let Ok(v) = HeaderValue::from_str(&format!("attachment; filename=\"{apk}\"")) {
            h.insert(header::CONTENT_DISPOSITION, v);
        }
        h.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    }
    r
}

pub async fn install(State(app): State<crate::App>, req: Request) -> Response {
    newest_apk(&app.hub.paths.updates(), req.headers()).await
}

pub async fn music_install(State(app): State<crate::App>, req: Request) -> Response {
    newest_apk(&app.hub.paths.music_updates(), req.headers()).await
}

/// One file with ranges, Last-Modified and the type by its name.
pub async fn serve_file(path: &Path, headers: &HeaderMap) -> Response {
    let mut req = axum::http::Request::new(Body::empty());
    for name in [header::RANGE, header::IF_MODIFIED_SINCE, header::IF_NONE_MATCH, header::IF_RANGE] {
        if let Some(v) = headers.get(&name) {
            req.headers_mut().insert(name, v.clone());
        }
    }
    match tower_http::services::ServeFile::new(path).oneshot(req).await {
        Ok(r) => r.map(Body::new),
        Err(_) => error(StatusCode::INTERNAL_SERVER_ERROR, "500 Internal Server Error"),
    }
}

/// A folder served as Go's http.FileServer did: files as they are, folders as a list of links.
pub async fn serve_dir(base: &Path, rel: &str, uri_path: &str, headers: &HeaderMap) -> Response {
    let mut path = base.to_path_buf();
    for c in Path::new(rel.trim_start_matches('/')).components() {
        match c {
            Component::Normal(p) => path.push(p),
            Component::CurDir => {}
            _ => return not_found(),
        }
    }
    let Ok(meta) = std::fs::metadata(&path) else { return not_found() };
    if meta.is_dir() {
        if !uri_path.ends_with('/') {
            let last = uri_path.rsplit('/').next().unwrap_or("");
            return Response::builder()
                .status(StatusCode::MOVED_PERMANENTLY)
                .header(header::LOCATION, format!("{last}/"))
                .body(Body::empty())
                .unwrap();
        }
        let index = path.join("index.html");
        if index.is_file() {
            return serve_file(&index, headers).await;
        }
        return list_dir(&path);
    }
    serve_file(&path, headers).await
}

fn list_dir(dir: &Path) -> Response {
    let mut names: Vec<String> = match std::fs::read_dir(dir) {
        Ok(rd) => rd
            .flatten()
            .map(|e| {
                let mut n = e.file_name().to_string_lossy().to_string();
                if e.file_type().is_ok_and(|t| t.is_dir()) {
                    n.push('/');
                }
                n
            })
            .collect(),
        Err(_) => return error(StatusCode::INTERNAL_SERVER_ERROR, "Error reading directory"),
    };
    names.sort();
    let mut html = String::from("<!doctype html>\n<meta name=\"viewport\" content=\"width=device-width\">\n<pre>\n");
    for n in names {
        let href = n.replace('%', "%25").replace('?', "%3F").replace('#', "%23").replace(' ', "%20");
        let text = n.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&#34;");
        html.push_str(&format!("<a href=\"{href}\">{text}</a>\n"));
    }
    html.push_str("</pre>\n");
    ([(header::CONTENT_TYPE, "text/html; charset=utf-8")], html).into_response()
}

pub async fn updates(State(app): State<crate::App>, req: Request) -> Response {
    let rel = req.uri().path().strip_prefix("/update").unwrap_or("").to_string();
    let mut r = serve_dir(&app.hub.paths.updates(), &rel, req.uri().path(), req.headers()).await;
    if rel.ends_with(".json") {
        r.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    }
    r
}

pub async fn diagnostics_files(State(app): State<crate::App>, req: Request) -> Response {
    let rel = req.uri().path().strip_prefix("/diagnostics").unwrap_or("").to_string();
    serve_dir(&app.hub.paths.diagnostics(), &rel, req.uri().path(), req.headers()).await
}

#[derive(Serialize)]
struct BoxFile {
    id: String,
    name: String,
    version: String,
    #[serde(rename = "lastSeen")]
    last_seen: String,
}

fn header_str(h: &HeaderMap, name: &str) -> String {
    h.get(name).and_then(|v| v.to_str().ok()).unwrap_or("").trim().to_string()
}

/// A box's log lines, appended to the file of the day each line starts with.
pub async fn receive_diagnostics(State(app): State<crate::App>, req: Request) -> Response {
    let headers = req.headers().clone();
    let id = header_str(&headers, "x-box-id");
    if !valid_id(&id) {
        return error(StatusCode::BAD_REQUEST, "missing or bad X-Box-Id");
    }
    let from = conn_of(&req).ip().to_string();
    let body = match axum::body::to_bytes(req.into_body(), MAX_UPLOAD + 1).await {
        Ok(b) if b.len() <= MAX_UPLOAD => b,
        _ => return error(StatusCode::PAYLOAD_TOO_LARGE, "too big"),
    };
    let text = if header_str(&headers, "content-encoding").eq_ignore_ascii_case("gzip") {
        let mut out = Vec::new();
        let mut d = flate2::read::MultiGzDecoder::new(&body[..]).take(MAX_UPLOAD as u64 + 1);
        if d.read_to_end(&mut out).is_err() {
            return error(StatusCode::BAD_REQUEST, "bad gzip");
        }
        if out.len() > MAX_UPLOAD {
            return error(StatusCode::PAYLOAD_TOO_LARGE, "too big");
        }
        Bytes::from(out)
    } else {
        body
    };
    let name = header_str(&headers, "x-box-name");
    let version = header_str(&headers, "x-box-version");
    let dir = app.hub.paths.diagnostics().join(&id);
    let lock = app.boxes.lock(&id);
    let _held = lock.lock().await;
    if let Err(e) = write_box_lines(&dir, &text) {
        logf!("diagnostics {id}: {e}");
        return error(StatusCode::INTERNAL_SERVER_ERROR, "can't save");
    }
    let short: String = id.chars().take(8).collect();
    app.boxes.by_address.lock().unwrap().insert(from, format!("{name} ({short})"));
    let info = BoxFile { id: id.clone(), name, version, last_seen: rfc3339(&Local::now()) };
    if let Err(e) = write_json(&dir.join("box.json"), &info, 0o644) {
        logf!("diagnostics {id}: {e}");
    }
    StatusCode::NO_CONTENT.into_response()
}

/// Splits lines by the day each starts with (yyyy-mm-dd); a line without one goes to today's (UTC) file.
fn write_box_lines(dir: &Path, text: &[u8]) -> std::io::Result<()> {
    std::fs::create_dir_all(dir)?;
    let today = Utc::now().format("%Y-%m-%d").to_string();
    let mut by_day: BTreeMap<String, String> = BTreeMap::new();
    for line in String::from_utf8_lossy(text).lines() {
        if line.is_empty() {
            continue;
        }
        let day = line.get(..10).filter(|d| is_day(d)).map(str::to_string).unwrap_or_else(|| today.clone());
        let out = by_day.entry(day).or_default();
        out.push_str(line);
        out.push('\n');
    }
    for (day, lines) in by_day {
        append_file(&dir.join(format!("{day}.log")), &lines)?;
    }
    Ok(())
}

fn is_day(d: &str) -> bool {
    let b = d.as_bytes();
    b.len() == 10
        && b.iter().enumerate().all(|(i, c)| if i == 4 || i == 7 { *c == b'-' } else { c.is_ascii_digit() })
}

pub async fn health(State(app): State<crate::App>, req: Request) -> Response {
    let conn = conn_of(&req);
    let mut r = (
        [(header::CONTENT_TYPE, HeaderValue::from_static("text/plain; charset=utf-8"))],
        "ok\n",
    )
        .into_response();
    let h = r.headers_mut();
    if conn.from_home() {
        h.insert("x-hub-where", HeaderValue::from_static("home"));
        let remote = app.hub.options.remote_url();
        if !remote.is_empty()
            && let Ok(v) = HeaderValue::from_str(&remote)
        {
            h.insert("x-hub-remote", v);
        }
    } else {
        h.insert("x-hub-where", HeaderValue::from_static("away"));
    }
    r
}

/// Deletes box and hub logs older than 30 days, now and once a day.
pub async fn prune_daily(diagnostics: PathBuf) {
    loop {
        prune(&diagnostics, Duration::from_secs(DIAGNOSTICS_DAYS * 24 * 3600));
        tokio::time::sleep(Duration::from_secs(24 * 3600)).await;
    }
}

pub fn prune(diagnostics: &Path, keep: Duration) {
    let Ok(boxes) = std::fs::read_dir(diagnostics) else { return };
    let cutoff = SystemTime::now() - keep;
    for b in boxes.flatten() {
        let Ok(files) = std::fs::read_dir(b.path()) else { continue };
        for f in files.flatten() {
            let p = f.path();
            if p.extension().is_some_and(|e| e == "log")
                && f.metadata().and_then(|m| m.modified()).is_ok_and(|t| t < cutoff)
            {
                let _ = std::fs::remove_file(&p);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lines_by_day() {
        let d = tempfile::tempdir().unwrap();
        write_box_lines(d.path(), b"2026-11-01T10:00:00Z a\n2026-11-02T00:00:01Z b\nno day\n\n").unwrap();
        assert_eq!(std::fs::read_to_string(d.path().join("2026-11-01.log")).unwrap(), "2026-11-01T10:00:00Z a\n");
        assert_eq!(std::fs::read_to_string(d.path().join("2026-11-02.log")).unwrap(), "2026-11-02T00:00:01Z b\n");
        let today = Utc::now().format("%Y-%m-%d").to_string();
        assert_eq!(std::fs::read_to_string(d.path().join(format!("{today}.log"))).unwrap(), "no day\n");
        assert!(!is_day("2026-1-012"));
    }
}

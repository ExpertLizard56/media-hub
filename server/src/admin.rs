//! The hub's own page in Home Assistant (the add-on's web UI, "ingress"): how to connect a device (the
//! address and install code an app asks for); every device, paired or reporting in, with its logs and what can be
//! done with it (rename, block, remove); a new install code; and the hub's own log split by what it's about. Logs
//! download whole (a device's every day or one day, a section, or everything as one zip), never by line counts.
//!
//! It shows the install code, so it answers only through Home Assistant (which signs the person in): requests from
//! Home Assistant's own proxy address. Links are relative, since Home Assistant serves it under a path of its own.

use std::collections::HashMap;
use std::io::{BufRead, Write};
use std::path::Path;

use axum::body::Body;
use axum::extract::{Path as UrlPath, Request, State};
use axum::http::{HeaderValue, StatusCode, header};
use axum::response::{IntoResponse, Response};
use chrono::{DateTime, Days, FixedOffset, Local, TimeZone, Utc};

use crate::access::{conn_of, percent_decode, valid_id};
use crate::hub::{error, not_found};

/// The address Home Assistant's ingress proxy always uses to reach an add-on.
const INGRESS_PROXY: &str = "172.30.32.2";

/// One part of the hub's own log: the events it holds, by the start of their names.
pub struct LogSection {
    pub id: &'static str,
    pub title: &'static str,
    pub about: &'static str,
    pub prefixes: &'static [&'static str],
}

/// The hub's log, split by what it's about. An event in none of these is in "hub".
pub const LOG_SECTIONS: [LogSection; 6] = [
    LogSection {
        id: "antenna",
        title: "Antenna & HDHomeRun",
        about: "The tuner, its signal, the lineup and guide, who's watching, stream errors.",
        prefixes: &["hdhomerun_", "signal_survey", "tuner_", "tuned", "tune_failed", "stream_errors", "viewer_", "lineup_", "guide_"],
    },
    LogSection {
        id: "music",
        title: "Music library",
        about: "Scanning the music folder, covers, the phone-sized copies.",
        prefixes: &["music_scanned", "music_wave", "music_mobile", "musicbrainz_"],
    },
    LogSection {
        id: "downloads",
        title: "Music downloads",
        about: "Albums looked up and fetched (MusicBrainz, the indexer, the download service).",
        prefixes: &["music_fetch", "music_album", "music_lookup"],
    },
    LogSection {
        id: "connections",
        title: "Connections",
        about: "Devices pairing, installing or refused from outside, blocked or removed, logins handed between devices.",
        prefixes: &["remote_", "app_paired", "login_share_", "access_created", "certificate_created", "install_code_", "device_"],
    },
    LogSection {
        id: "catalog",
        title: "On Demand",
        about: "The daily TMDB refresh of movies and shows, corrections read, catalog files, versions looked for.",
        prefixes: &["catalog_", "ondemand_"],
    },
    LogSection { id: "hub", title: "Hub", about: "Starts, memory, the home's internet address, notifications.", prefixes: &[] },
];

pub fn section_of(event: &str) -> &'static str {
    for s in &LOG_SECTIONS {
        if s.prefixes.iter().any(|p| event.starts_with(p)) {
            return s.id;
        }
    }
    "hub"
}

/// Home Assistant's ingress proxy, or a same-machine proxy that names the signed-in user.
pub fn allowed(req: &Request) -> bool {
    let ip = conn_of(req).ip();
    if ip.to_string() == INGRESS_PROXY {
        return true;
    }
    let user = req.headers().get("x-remote-user-id").and_then(|v| v.to_str().ok()).unwrap_or("");
    ip.is_loopback() && !user.trim().is_empty()
}

#[derive(Clone, Debug)]
pub struct DeviceRow {
    pub id: String,
    pub name: String,
    pub version: String,
    pub last_seen: String,
    /// "own" (paired, a key of its own), "shared" (reports in, uses the one shared key or none), "blocked".
    pub access: &'static str,
    pub paired: bool,
    /// Whether it may use On Demand.
    pub on_demand: bool,
    /// Seen in the last week: listed first; the rest fold under "Older devices".
    pub recent: bool,
    seen: Option<DateTime<FixedOffset>>,
    pub days: Vec<String>,
}

/// Every device: those paired (devices.json) and those that report in (diagnostics/<id>), newest first.
pub fn devices(app: &crate::App) -> Vec<DeviceRow> {
    let diagnostics = app.hub.paths.diagnostics();
    let mut rows: HashMap<String, DeviceRow> = HashMap::new();
    fn row<'a>(rows: &'a mut HashMap<String, DeviceRow>, id: &str) -> &'a mut DeviceRow {
        rows.entry(id.to_string()).or_insert_with(|| DeviceRow {
            id: id.to_string(),
            name: "Unnamed device".into(),
            version: String::new(),
            last_seen: String::new(),
            access: "shared",
            paired: false,
            on_demand: false,
            recent: false,
            seen: None,
            days: vec![],
        })
    }
    if let Ok(entries) = std::fs::read_dir(&diagnostics) {
        for e in entries.flatten() {
            let name = e.file_name().to_string_lossy().to_string();
            if !e.file_type().is_ok_and(|t| t.is_dir()) || name == "hub" || !valid_id(&name) {
                continue;
            }
            let r = row(&mut rows, &name);
            if let Ok(data) = std::fs::read(diagnostics.join(&name).join("box.json"))
                && let Ok(info) = serde_json::from_slice::<HashMap<String, String>>(&data)
            {
                if let Some(n) = info.get("name").filter(|n| !n.is_empty()) {
                    r.name = n.clone();
                }
                r.version = info.get("version").cloned().unwrap_or_default();
                if let Some(t) = info.get("lastSeen").and_then(|s| parse_rfc3339(s)) {
                    r.seen = Some(t);
                }
            }
            r.days = log_days(&diagnostics.join(&name));
        }
    }
    for d in app.access.list() {
        let r = row(&mut rows, &d.id);
        if !d.name.is_empty() {
            r.name = d.name.clone();
        }
        if !d.key.is_empty() {
            r.paired = true;
            r.on_demand = d.on_demand;
            r.access = if d.blocked { "blocked" } else { "own" };
        }
        for t in [&d.last_away, &d.paired] {
            if !t.is_zero() && r.seen.is_none_or(|s| t.0 > s) {
                r.seen = Some(t.0);
            }
        }
    }
    let now = Utc::now();
    let mut out: Vec<DeviceRow> = rows
        .into_values()
        .map(|mut r| {
            r.last_seen = when(r.seen);
            r.recent = r.seen.is_some_and(|s| now.signed_duration_since(s) < chrono::Duration::days(7));
            r
        })
        .collect();
    out.sort_by(|a, b| b.seen.cmp(&a.seen).then_with(|| a.id.cmp(&b.id)));
    out
}

fn parse_rfc3339(s: &str) -> Option<DateTime<FixedOffset>> {
    if s.as_bytes().get(10) != Some(&b'T') {
        return None;
    }
    DateTime::parse_from_rfc3339(s).ok()
}

/// A time the short way: "Today 2:14 PM", "Yesterday 9:02 AM", "Nov 3, 9:02 AM"; "" for none.
pub fn when(t: Option<DateTime<FixedOffset>>) -> String {
    let Some(t) = t else { return String::new() };
    let t = t.with_timezone(&Local);
    let today = Local::now().date_naive();
    if t.date_naive() == today {
        format!("Today {}", t.format("%-I:%M %p"))
    } else if Some(t.date_naive()) == today.checked_sub_days(Days::new(1)) {
        format!("Yesterday {}", t.format("%-I:%M %p"))
    } else {
        t.format("%b %-d, %-I:%M %p").to_string()
    }
}

/// A folder's day files ("2026-11-09"), newest first.
pub fn log_days(dir: &Path) -> Vec<String> {
    let mut days: Vec<String> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|e| e.file_name().to_str()?.strip_suffix(".log").map(str::to_string))
        .filter(|d| is_day(d))
        .collect();
    days.sort_by(|a, b| b.cmp(a));
    days
}

fn is_day(d: &str) -> bool {
    let b = d.as_bytes();
    b.len() == 10
        && b.iter().enumerate().all(|(i, c)| if i == 4 || i == 7 { *c == b'-' } else { c.is_ascii_digit() })
}

/// The hub's own address on the home network, shown for connecting a device.
#[cfg(unix)]
fn lan_address() -> String {
    let mut out = String::new();
    unsafe {
        let mut ifap: *mut libc::ifaddrs = std::ptr::null_mut();
        if libc::getifaddrs(&mut ifap) != 0 {
            return out;
        }
        let mut p = ifap;
        while !p.is_null() {
            let a = (*p).ifa_addr;
            if !a.is_null() && (*a).sa_family as i32 == libc::AF_INET {
                let sin = &*(a as *const libc::sockaddr_in);
                let ip = std::net::Ipv4Addr::from(u32::from_be(sin.sin_addr.s_addr));
                if ip.is_private() && !ip.to_string().starts_with("172.") {
                    out = ip.to_string();
                    break;
                }
            }
            p = (*p).ifa_next;
        }
        libc::freeifaddrs(ifap);
    }
    out
}

#[cfg(not(unix))]
fn lan_address() -> String {
    String::new()
}

/// The text after a log line's time: its event name.
fn event_name(line: &str) -> &str {
    let mut f = line.splitn(3, ' ');
    f.next();
    f.next().unwrap_or("")
}

fn for_each_line(path: &Path, mut each: impl FnMut(&str)) {
    let Ok(f) = std::fs::File::open(path) else { return };
    let mut r = std::io::BufReader::new(f);
    let mut buf = Vec::new();
    loop {
        buf.clear();
        match r.read_until(b'\n', &mut buf) {
            Ok(0) | Err(_) => return,
            Ok(_) => {
                if buf.last() == Some(&b'\n') {
                    buf.pop();
                }
                if buf.last() == Some(&b'\r') {
                    buf.pop();
                }
                each(&String::from_utf8_lossy(&buf));
            }
        }
    }
}

fn line_time(line: &str) -> Option<DateTime<FixedOffset>> {
    parse_rfc3339(line.split(' ').next().unwrap_or(""))
}

/// A line's leading time (UTC, "2026-11-10T01:02:15.022875Z") in local time ("2026-11-09 8:02:15 PM"); a line
/// without one is left as it is.
pub fn local_time(line: &str) -> String {
    let (stamp, rest) = line.split_once(' ').unwrap_or((line, ""));
    match parse_rfc3339(stamp) {
        Some(t) => format!("{} {rest}", t.with_timezone(&Local).format("%Y-%m-%d %-I:%M:%S %p")),
        None => line.to_string(),
    }
}

fn copy_log(out: &mut Vec<u8>, path: &Path) {
    for_each_line(path, |line| {
        out.extend_from_slice(local_time(line).as_bytes());
        out.push(b'\n');
    });
}

fn short_id(id: &str) -> &str {
    let mut n = id.len().min(8);
    while !id.is_char_boundary(n) {
        n -= 1;
    }
    &id[..n]
}

// --- handlers ---

/// GET /admin/
pub async fn index(State(app): State<crate::App>, req: Request) -> Response {
    if !allowed(&req) {
        return not_found();
    }
    let html = tokio::task::spawn_blocking(move || page(&app)).await.unwrap_or_default();
    let mut r = html.into_response();
    let h = r.headers_mut();
    h.insert(header::CONTENT_TYPE, HeaderValue::from_static("text/html; charset=utf-8"));
    h.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    r
}

/// POST /admin/device/{id}/{action}: rename (form "name"), block, unblock, allow-on-demand,
/// stop-on-demand or remove, then back to the page.
pub async fn device_action(
    State(app): State<crate::App>,
    UrlPath((id, action)): UrlPath<(String, String)>,
    req: Request,
) -> Response {
    if !allowed(&req) || !valid_id(&id) {
        return not_found();
    }
    match action.as_str() {
        "rename" => {
            let query = req.uri().query().unwrap_or("").to_string();
            let form_body = req
                .headers()
                .get(header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok())
                .is_some_and(|v| v.starts_with("application/x-www-form-urlencoded"));
            let body = axum::body::to_bytes(req.into_body(), 10 << 20).await.unwrap_or_default();
            let mut name = None;
            if form_body {
                name = form_value(&String::from_utf8_lossy(&body), "name");
            }
            if name.is_none() {
                name = form_value(&query, "name");
            }
            let name = name.unwrap_or_default();
            let name = name.trim();
            if !name.is_empty() && name.len() <= 80 {
                app.access.rename(&id, name);
            }
        }
        "block" => app.access.set_blocked(&id, true),
        "unblock" => app.access.set_blocked(&id, false),
        "allow-on-demand" => app.access.set_on_demand(&id, true),
        "stop-on-demand" => app.access.set_on_demand(&id, false),
        "remove" => app.access.remove(&id, &app.hub.paths.diagnostics()),
        _ => return not_found(),
    }
    see_other("/admin/")
}

/// POST /admin/new-code
pub async fn new_code(State(app): State<crate::App>, req: Request) -> Response {
    if !allowed(&req) {
        return not_found();
    }
    if let Err(e) = app.access.new_install_code() {
        logf!("new install code: {e}");
        return error(StatusCode::INTERNAL_SERVER_ERROR, "couldn't save the new code");
    }
    see_other("/admin/")
}

/// Go's http.Redirect for a POST: the status and Location, no body.
fn see_other(to: &'static str) -> Response {
    (StatusCode::SEE_OTHER, [(header::LOCATION, HeaderValue::from_static(to))]).into_response()
}

/// The first value of a form or query field.
fn form_value(q: &str, key: &str) -> Option<String> {
    all_values(q, key).into_iter().next()
}

fn all_values(q: &str, key: &str) -> Vec<String> {
    q.split('&')
        .filter(|p| !p.is_empty())
        .filter_map(|p| {
            let (k, v) = p.split_once('=').unwrap_or((p, ""));
            (percent_decode(k) == key).then(|| percent_decode(v))
        })
        .collect()
}

/// GET /admin/device-logs: the chosen devices' logs (?id=…&id=…, or all=1) for the last ?days= days (0: every
/// day kept): one device as a plain log, several as a zip with a folder each.
pub async fn device_logs(State(app): State<crate::App>, req: Request) -> Response {
    if !allowed(&req) {
        return not_found();
    }
    let q = req.uri().query().unwrap_or("").to_string();
    tokio::task::spawn_blocking(move || device_logs_now(&app, &q)).await.unwrap_or_else(|_| not_found())
}

fn device_logs_now(app: &crate::App, q: &str) -> Response {
    let days: i64 = form_value(q, "days").and_then(|v| v.parse().ok()).unwrap_or(0);
    let chosen = all_values(q, "id");
    let all = form_value(q, "all").as_deref() == Some("1");
    let picked: Vec<DeviceRow> =
        devices(app).into_iter().filter(|d| (all || chosen.contains(&d.id)) && !d.days.is_empty()).collect();
    if picked.is_empty() {
        return error(StatusCode::NOT_FOUND, "No logs for the devices chosen.");
    }
    // The window starts at local midnight [days]-1 days ago ("Today" = since midnight). Day files are named by
    // UTC day, so the files that can hold it are picked by UTC date and each line is checked by its own time.
    let since: Option<DateTime<FixedOffset>> = (days > 0).then(|| {
        let today = Local::now().date_naive();
        let day = if days > 1 { today - chrono::Duration::days(days - 1) } else { today };
        Local
            .from_local_datetime(&day.and_hms_opt(0, 0, 0).unwrap())
            .earliest()
            .map(|t| t.fixed_offset())
            .unwrap_or_else(|| Utc::now().fixed_offset())
    });
    let diagnostics = app.hub.paths.diagnostics();
    let first = since.map(|s| s.with_timezone(&Utc).format("%Y-%m-%d").to_string()).unwrap_or_default();
    let files = |d: &DeviceRow| -> Vec<String> {
        d.days.iter().rev().filter(|day| days == 0 || **day >= first).cloned().collect()
    };
    let copy_day = |out: &mut Vec<u8>, d: &DeviceRow, day: &str| {
        for_each_line(&diagnostics.join(&d.id).join(format!("{day}.log")), |line| {
            if let (Some(t), Some(s)) = (line_time(line), since)
                && t < s
            {
                return;
            }
            out.extend_from_slice(local_time(line).as_bytes());
            out.push(b'\n');
        });
    };
    if picked.len() == 1 {
        let d = &picked[0];
        let mut out = Vec::new();
        for day in files(d) {
            copy_day(&mut out, d, &day);
        }
        return send_log(&format!("{}.log", crate::music::fetch::safe_name(&d.name)), out);
    }
    let mut z = Zip::new();
    for d in &picked {
        let folder = format!("{} ({})/", crate::music::fetch::safe_name(&d.name), short_id(&d.id));
        for day in files(d) {
            let mut out = Vec::new();
            copy_day(&mut out, d, &day);
            z.add(&format!("{folder}{day}.log"), &out);
        }
    }
    zip_response(&format!("device-logs-{}.zip", Local::now().format("%Y-%m-%d")), z.finish())
}

/// GET /admin/section/{id}: one section of the hub's own log, every day kept, oldest first.
pub async fn section_log(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    if !allowed(&req) {
        return not_found();
    }
    let id = id.strip_suffix(".log").unwrap_or(&id).to_string();
    if !LOG_SECTIONS.iter().any(|s| s.id == id) {
        return not_found();
    }
    let dir = app.hub.paths.hub_log();
    let body = tokio::task::spawn_blocking(move || {
        let mut out = Vec::new();
        for day in log_days(&dir).iter().rev() {
            for_each_line(&dir.join(format!("{day}.log")), |line| {
                if section_of(event_name(line)) == id {
                    out.extend_from_slice(local_time(line).as_bytes());
                    out.push(b'\n');
                }
            });
        }
        (id, out)
    })
    .await;
    match body {
        Ok((id, out)) => send_log(&format!("hub-{id}.log"), out),
        Err(_) => not_found(),
    }
}

/// GET /admin/everything.zip: all the logs kept, devices and hub, as one zip, each device in a folder by its name.
pub async fn everything(State(app): State<crate::App>, req: Request) -> Response {
    if !allowed(&req) {
        return not_found();
    }
    let data = tokio::task::spawn_blocking(move || {
        let mut z = Zip::new();
        let dir = app.hub.paths.hub_log();
        for day in log_days(&dir) {
            let mut out = Vec::new();
            copy_log(&mut out, &dir.join(format!("{day}.log")));
            z.add(&format!("hub/{day}.log"), &out);
        }
        let diagnostics = app.hub.paths.diagnostics();
        for d in devices(&app) {
            let folder = format!("devices/{} ({})/", crate::music::fetch::safe_name(&d.name), short_id(&d.id));
            for day in &d.days {
                let mut out = Vec::new();
                copy_log(&mut out, &diagnostics.join(&d.id).join(format!("{day}.log")));
                z.add(&format!("{folder}{day}.log"), &out);
            }
        }
        z.finish()
    })
    .await
    .unwrap_or_default();
    zip_response(&format!("media-hub-logs-{}.zip", Local::now().format("%Y-%m-%d")), data)
}

fn send_log(name: &str, body: Vec<u8>) -> Response {
    attachment("text/plain; charset=utf-8", name, body)
}

fn zip_response(name: &str, body: Vec<u8>) -> Response {
    attachment("application/zip", name, body)
}

fn attachment(kind: &'static str, name: &str, body: Vec<u8>) -> Response {
    let mut r = Response::new(Body::from(body));
    let h = r.headers_mut();
    h.insert(header::CONTENT_TYPE, HeaderValue::from_static(kind));
    if let Ok(v) = HeaderValue::from_str(&format!("attachment; filename=\"{name}\"")) {
        h.insert(header::CONTENT_DISPOSITION, v);
    }
    r
}

/// A zip built in memory (deflated, as Go's zip.Writer.Create writes).
struct Zip(zip::ZipWriter<std::io::Cursor<Vec<u8>>>);

impl Zip {
    fn new() -> Zip {
        Zip(zip::ZipWriter::new(std::io::Cursor::new(Vec::new())))
    }
    fn add(&mut self, name: &str, data: &[u8]) {
        let opts = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        if self.0.start_file(name, opts).is_ok() {
            let _ = self.0.write_all(data);
        }
    }
    fn finish(self) -> Vec<u8> {
        match self.0.finish() {
            Ok(c) => c.into_inner(),
            Err(e) => {
                logf!("admin zip: {e}");
                Vec::new()
            }
        }
    }
}

// --- the page ---

/// html/template's escaping of text and quoted attribute values.
fn esc(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '\0' => out.push('\u{FFFD}'),
            '"' => out.push_str("&#34;"),
            '&' => out.push_str("&amp;"),
            '\'' => out.push_str("&#39;"),
            '+' => out.push_str("&#43;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            c => out.push(c),
        }
    }
    out
}

/// html/template's escaping of a value inside a quoted JS string in an attribute.
fn esc_js(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '\t' => out.push_str("\\t"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\x0c' => out.push_str("\\f"),
            '\\' => out.push_str("\\\\"),
            '/' => out.push_str("\\/"),
            '"' | '`' | '&' | '\'' | '+' | '<' | '>' | '\u{2028}' | '\u{2029}' => {
                out.push_str(&format!("\\u{:04x}", c as u32))
            }
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    esc(&out)
}

fn days_label(n: usize) -> String {
    if n == 1 { "1 day".into() } else { format!("{n} days") }
}

fn device_html(d: &DeviceRow) -> String {
    let tag = match d.access {
        "own" => r#"<span class="tag">Own key</span>"#,
        "blocked" => r#"<span class="tag blocked">Blocked</span>"#,
        _ => r#"<span class="tag">Shared key</span>"#,
    };
    let mut seen = String::new();
    if !d.last_seen.is_empty() {
        seen.push_str(&format!("Last seen {}", esc(&d.last_seen)));
    }
    if !d.version.is_empty() {
        seen.push_str(&format!(" · App {}", esc(&d.version)));
    }
    let block = match d.access {
        "own" => format!(r#"<form method="post" action="device/{}/block"><button class="bad">Block</button></form>"#, d.id),
        "blocked" => format!(r#"<form method="post" action="device/{}/unblock"><button>Unblock</button></form>"#, d.id),
        _ => String::new(),
    };
    // Only a device with a key of its own can be told apart from the others.
    let (on_demand_tag, on_demand) = match (d.access, d.on_demand) {
        ("own", true) => (
            r#"<span class="tag">On Demand</span>"#,
            format!(r#"<form method="post" action="device/{}/stop-on-demand"><button>Stop On Demand</button></form>"#, d.id),
        ),
        ("own", false) => (
            "",
            format!(r#"<form method="post" action="device/{}/allow-on-demand"><button>Allow On Demand</button></form>"#, d.id),
        ),
        _ => ("", String::new()),
    };
    let (id, name) = (&d.id, esc(&d.name));
    format!(
        r#"<div class="item">
<div class="top"><span class="name">{name}</span>{tag}{on_demand_tag}</div>
<div class="dim">{seen} · {short}</div>
<div class="actions">
<details><summary class="btn">Rename</summary><div class="more"><form method="post" action="device/{id}/rename"><input type="text" name="name" value="{name}" maxlength="80"> <button>Save</button></form></div></details>
{on_demand}
{block}
<form method="post" action="device/{id}/remove" onsubmit="return confirm('Remove {js}? Its key stops working and its logs are deleted.')"><button class="bad">Remove</button></form>
</div>
</div>"#,
        short = esc(short_id(id)),
        js = esc_js(&d.name),
    )
}

fn page(app: &crate::App) -> String {
    // Each section's last entry: its newest day file is enough, unless a section had nothing that day.
    let dir = app.hub.paths.hub_log();
    let mut last: HashMap<&'static str, DateTime<FixedOffset>> = HashMap::new();
    for day in log_days(&dir) {
        for_each_line(&dir.join(format!("{day}.log")), |line| {
            if let Some(t) = line_time(line) {
                let s = section_of(event_name(line));
                if last.get(s).is_none_or(|l| t > *l) {
                    last.insert(s, t);
                }
            }
        });
        if last.len() == LOG_SECTIONS.len() {
            break;
        }
    }
    let (recent, older): (Vec<DeviceRow>, Vec<DeviceRow>) = devices(app).into_iter().partition(|d| d.recent);
    let lan = lan_address();
    let remote = &app.hub.options.remote_address;

    let mut h = String::from(HEAD);
    h.push_str(&format!("<div class=\"dim\">Version {}</div>\n\n", esc(crate::VERSION)));
    h.push_str("<div class=\"card\">\n<h2>Connect a device</h2>\n<div class=\"dim\">TV app: Settings, Sources, Media Hub. The Music app asks when it opens.</div>\n<div class=\"pair\">\n");
    let address = if lan.is_empty() { "Not known: this machine's address on your network" } else { &lan };
    h.push_str(&format!("<div><div class=\"dim\">Hub address</div><div class=\"big\">{}</div></div>\n", esc(address)));
    h.push_str(&format!(
        "<div><div class=\"dim\">Install code</div><div class=\"big\">{}</div></div>\n</div>\n",
        esc(&app.access.install_code())
    ));
    h.push_str("<div class=\"actions\"><form method=\"post\" action=\"new-code\" onsubmit=\"return confirm('Make a new install code? Nobody can connect with the old one. Connected devices keep working.')\"><button>New install code</button></form></div>\n");
    h.push_str("<p class=\"dim\">");
    if !remote.is_empty() {
        h.push_str(&format!("Away from home, connected devices use {} by themselves.", esc(remote)));
    } else {
        h.push_str("No internet address set (Configuration, remote_address): devices work at home only.");
    }
    h.push_str("\nOnly give the code to people you'd let in.</p>\n");
    if !remote.is_empty() {
        h.push_str(&format!(
            "<p class=\"dim\">Stremio test add-on (home network only, needs tmdb_api_key): https://{}/stremio/manifest.json</p>",
            esc(remote)
        ));
    }
    h.push_str("\n</div>\n\n\n\n");

    h.push_str("<div class=\"card\">\n<h2>Devices</h2>\n<div class=\"dim\">Block works from outside the home only. On Demand (movies and shows in the TV app) is only for the devices you allow. Their logs are under Logs, below.</div>\n");
    if recent.is_empty() {
        h.push_str("<p class=\"dim\">No device seen this week.</p>");
    }
    for d in &recent {
        h.push_str(&device_html(d));
    }
    h.push('\n');
    if !older.is_empty() {
        h.push_str(&format!("<details class=\"older\"><summary>Older devices ({})</summary>", older.len()));
        for d in &older {
            h.push_str(&device_html(d));
        }
        h.push_str("</details>");
    }
    h.push_str("\n</div>\n\n");

    h.push_str(&format!("<div class=\"card\">\n<h2>Logs</h2>\n<div class=\"dim\">Kept {} days.</div>\n", crate::apps::DIAGNOSTICS_DAYS));
    h.push_str("<div class=\"item\">\n<details id=\"devlogs\"><summary><span class=\"name\">Device logs</span> <span class=\"dim\">&#9662;</span><div class=\"dim\">Each phone, tablet and box's health and playback log.</div></summary>\n");
    h.push_str("<form method=\"get\" action=\"device-logs\" class=\"picker\">\n<label class=\"check\"><input type=\"checkbox\" name=\"all\" value=\"1\" id=\"allDevices\"> <strong>All devices</strong></label>\n");
    for (list, more) in [(&recent, ""), (&older, " · older")] {
        for d in list.iter().filter(|d| !d.days.is_empty()) {
            h.push_str(&format!(
                "<label class=\"check\"><input type=\"checkbox\" name=\"id\" value=\"{}\" class=\"dev\"> {} <span class=\"dim\">{}{more}</span></label>",
                esc(&d.id),
                esc(&d.name),
                days_label(d.days.len())
            ));
        }
        h.push('\n');
    }
    h.push_str(MIDDLE);
    for s in &LOG_SECTIONS {
        let l = when(last.get(s.id).copied());
        let last_text = if l.is_empty() { "Nothing yet".to_string() } else { format!("Last entry {}", esc(&l)) };
        h.push_str(&format!(
            "<div class=\"item\">\n<div class=\"top\"><span class=\"name\">{}</span><span class=\"tag\">Hub</span></div>\n<div class=\"dim\">{}</div>\n<div class=\"actions\"><a class=\"btn\" href=\"section/{}.log\">Download</a><span class=\"dim\">{last_text}</span></div>\n</div>",
            esc(s.title),
            esc(s.about),
            s.id
        ));
    }
    h.push_str(TAIL);
    h
}

const MIDDLE: &str = r#"<div id="howFar" hidden>
<div class="dim" style="margin-top:10px">How far back</div>
<select name="days"><option value="1">Today</option><option value="3">Last 3 days</option><option value="7" selected>Last 7 days</option><option value="14">Last 14 days</option><option value="0">Everything kept</option></select>
<button>Download</button>
</div>
</form>
</details>
</div>
"#;

const HEAD: &str = r##"<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Media Hub</title>
<style>
:root { color-scheme: light dark; --bg:#f5f6f8; --card:#fff; --text:#1c1f24; --dim:#5f6670; --line:#e1e4e8; --accent:#03a9f4; --bad:#d93025; }
@media (prefers-color-scheme: dark) { :root { --bg:#111418; --card:#1c2026; --text:#e6e8eb; --dim:#9aa1aa; --line:#2b3038; --bad:#f28b82; } }
* { box-sizing:border-box; }
body { margin:0; background:var(--bg); color:var(--text); font:15px/1.45 system-ui, sans-serif; }
main { max-width:760px; margin:0 auto; padding:20px 14px 48px; }
h1 { font-size:24px; margin:0; } h2 { font-size:17px; margin:0 0 4px; }
.dim { color:var(--dim); font-size:14px; } .card { background:var(--card); border:1px solid var(--line); border-radius:14px; padding:16px; margin:14px 0; }
.big { font:600 22px/1.3 ui-monospace, monospace; letter-spacing:.5px; }
.pair { display:flex; flex-wrap:wrap; gap:18px 32px; margin:12px 0; }
.item { border-top:1px solid var(--line); padding:12px 0; } .item:first-of-type { border-top:none; }
.top { display:flex; align-items:center; gap:8px; flex-wrap:wrap; } .name { font-weight:600; }
.actions { display:flex; flex-wrap:wrap; gap:6px; margin-top:8px; align-items:center; }
a { color:var(--accent); text-decoration:none; }
.btn, button { display:inline-block; padding:5px 12px; border:1px solid var(--accent); border-radius:999px; background:none; color:var(--accent); font:inherit; font-size:14px; cursor:pointer; white-space:nowrap; line-height:1.3; }
button.bad { border-color:var(--bad); color:var(--bad); } form { display:inline; margin:0; }
input[type=text] { font:inherit; padding:5px 9px; border:1px solid var(--line); border-radius:8px; background:var(--bg); color:var(--text); width:200px; max-width:100%; }
.tag { font-size:12px; padding:1px 8px; border-radius:999px; border:1px solid var(--line); color:var(--dim); white-space:nowrap; }
.tag.blocked { border-color:var(--bad); color:var(--bad); }
details > summary { list-style:none; cursor:pointer; } details > summary::-webkit-details-marker { display:none; }
.more { margin-top:8px; display:flex; flex-wrap:wrap; gap:6px 12px; }
.older > summary { color:var(--accent); padding-top:10px; }
.picker { margin-top:10px; } .check { display:flex; gap:10px; align-items:center; padding:7px 0; border-top:1px solid var(--line); }
.check input { width:18px; height:18px; } select { font:inherit; padding:5px 8px; border-radius:8px; border:1px solid var(--line); background:var(--bg); color:var(--text); margin:6px 8px 0 0; }
</style></head><body><main>
<h1>Media Hub</h1>
"##;

const TAIL: &str = r##"
<div class="actions" style="margin-top:12px"><a class="btn" href="everything.zip">Download everything (zip)</a></div>
</div>
</main>
<script>
// Device logs: All devices ticks every device; the How far back choice shows once one is ticked.
const all = document.getElementById("allDevices"), devs = [...document.querySelectorAll(".dev")], howFar = document.getElementById("howFar");
function update() { howFar.hidden = !(all.checked || devs.some(d => d.checked)); }
all.addEventListener("change", () => { devs.forEach(d => { d.checked = all.checked; d.disabled = all.checked; }); update(); });
devs.forEach(d => d.addEventListener("change", update));
</script>
</body></html>"##;


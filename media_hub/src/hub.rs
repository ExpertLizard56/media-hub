//! What every part of the hub shares: where its files are, its settings, one HTTP client, and small
//! helpers for files, times and answers.

use std::io::Write;
use std::net::{IpAddr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use axum::http::{HeaderValue, StatusCode, header};
use axum::response::{IntoResponse, Response};
use chrono::{DateTime, FixedOffset, SecondsFormat, TimeZone, Utc};
use serde::{Deserialize, Deserializer, Serialize, Serializer};

/// Where the hub keeps things. Every path comes from here, so a second copy of the hub can run beside
/// the first on a copy of its files (`--root`, `--share`, `--ssl`, `--data`).
#[derive(Debug, Clone)]
pub struct Paths {
    /// The hub's own folder: /share/media-hub.
    pub root: PathBuf,
    /// The household's shared folder (phone-quiet-until.txt): /share.
    pub share: PathBuf,
    /// Real certificates, one folder per name: /ssl.
    pub ssl: PathBuf,
    /// options.json's folder: /data.
    pub data: PathBuf,
}

impl Paths {
    pub fn updates(&self) -> PathBuf {
        self.root.join("updates")
    }
    pub fn music_updates(&self) -> PathBuf {
        self.root.join("updates").join("music")
    }
    pub fn diagnostics(&self) -> PathBuf {
        self.root.join("diagnostics")
    }
    pub fn hub_log(&self) -> PathBuf {
        self.diagnostics().join("hub")
    }
    pub fn catalog(&self) -> PathBuf {
        self.root.join("catalog")
    }
    pub fn music(&self) -> PathBuf {
        self.root.join("music")
    }
    pub fn tls(&self) -> PathBuf {
        self.root.join("tls")
    }
}

/// The hub's settings, options.json in the data folder, read at start (restart after a change).
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct Options {
    /// The HDHomeRun's address; empty to find it by SiliconDust's discovery.
    pub hdhomerun: String,
    /// For getting new music (music::fetch): TorBox downloads, NZBgeek searches.
    pub torbox_api_key: String,
    pub nzbgeek_api_key: String,
    /// The hub's address from the internet (name:port), handed to an app as it pairs; empty = home only.
    pub remote_address: String,
    /// An HTTPS listener beside port 8765 with the certificate of <ssl>/<https_domain>: both must be set.
    pub https_port: u16,
    pub https_domain: String,
    /// TMDB's API key (v3 key or read access token) for the movie catalog; empty = no catalog.
    pub tmdb_api_key: String,
}

impl Options {
    pub fn read(path: &Path) -> Options {
        match std::fs::read(path) {
            Ok(data) => serde_json::from_slice(&data).unwrap_or_else(|e| {
                logf!("options: {e}");
                Options::default()
            }),
            Err(_) => Options::default(),
        }
    }

    /// The hub's internet address as an https URL, or "" when it is home-only.
    pub fn remote_url(&self) -> String {
        remote_url(&self.remote_address)
    }

    /// Every key the hub holds, to take out of anything logged or shown.
    pub fn secrets(&self) -> Vec<String> {
        [&self.torbox_api_key, &self.nzbgeek_api_key, &self.tmdb_api_key]
            .into_iter()
            .filter(|k| !k.is_empty())
            .cloned()
            .collect()
    }
}

pub fn remote_url(address: &str) -> String {
    if address.is_empty() {
        return String::new();
    }
    let a = address.strip_prefix("https://").unwrap_or(address);
    let a = a.strip_prefix("http://").unwrap_or(a);
    format!("https://{a}")
}

/// Everything shared, handed to every part.
pub struct Hub {
    pub paths: Paths,
    pub options: Options,
    /// For lookups: 20 s at most, the hub's own name (SiliconDust's services refuse a default one).
    pub http: reqwest::Client,
    /// For streams: no overall time limit (a stream runs as long as it's watched).
    pub stream_http: reqwest::Client,
    pub version: String,
}

pub type Shared = Arc<Hub>;

pub const USER_AGENT: &str = "Media-Hub";

impl Hub {
    pub fn new(paths: Paths, options: Options, version: &str) -> Hub {
        Hub {
            paths,
            options,
            http: reqwest::Client::builder()
                .user_agent(USER_AGENT)
                .timeout(Duration::from_secs(20))
                .build()
                .expect("http client"),
            stream_http: reqwest::Client::builder()
                .user_agent(USER_AGENT)
                .connect_timeout(Duration::from_secs(20))
                .build()
                .expect("http client"),
            version: version.to_string(),
        }
    }
}

/// Writes a file whole: into a temporary file beside it, then renamed over it, so nothing reading it
/// ever sees half a file.
pub fn write_atomic(path: &Path, data: &[u8], mode: u32) -> std::io::Result<()> {
    let dir = path.parent().unwrap_or(Path::new("."));
    std::fs::create_dir_all(dir)?;
    let name = path.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
    let tmp = dir.join(format!(".{name}.tmp{}", std::process::id()));
    {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(data)?;
    }
    set_mode(&tmp, mode);
    std::fs::rename(&tmp, path).inspect_err(|_| {
        let _ = std::fs::remove_file(&tmp);
    })
}

#[cfg(unix)]
fn set_mode(path: &Path, mode: u32) {
    use std::os::unix::fs::PermissionsExt;
    let _ = std::fs::set_permissions(path, std::fs::Permissions::from_mode(mode));
}
#[cfg(not(unix))]
fn set_mode(_: &Path, _: u32) {}

/// Writes `value` as indented JSON (two spaces, as the Go hub wrote it).
pub fn write_json<T: Serialize + ?Sized>(path: &Path, value: &T, mode: u32) -> std::io::Result<()> {
    let data = go_bytes(value, b"  ").map_err(std::io::Error::other)?;
    write_atomic(path, &data, mode)
}

/// JSON as Go's encoding/json writes it, so the files and answers read the same as the Go hub's:
/// a whole float64 without ".0" (8, not 8.0), and <, >, &, U+2028 and U+2029 escaped inside strings.
/// `indent` empty = compact. (Go sorts a map's keys: answers that were Go maps use BTreeMap or keys
/// written in order.)
pub fn go_bytes<T: Serialize + ?Sized>(value: &T, indent: &[u8]) -> serde_json::Result<Vec<u8>> {
    let mut v = serde_json::to_value(value)?;
    whole_floats(&mut v);
    let mut out = Vec::new();
    if indent.is_empty() {
        serde_json::to_writer(&mut out, &v)?;
    } else {
        let mut ser = serde_json::Serializer::with_formatter(&mut out, serde_json::ser::PrettyFormatter::with_indent(indent));
        v.serialize(&mut ser)?;
    }
    Ok(go_escape(out))
}

fn whole_floats(v: &mut serde_json::Value) {
    match v {
        serde_json::Value::Number(n) => {
            if let Some(f) = n.as_f64().filter(|_| n.is_f64())
                && f.is_finite()
                && f == f.trunc()
                && f.abs() < 9e18
            {
                *n = serde_json::Number::from(f as i64);
            }
        }
        serde_json::Value::Array(a) => a.iter_mut().for_each(whole_floats),
        serde_json::Value::Object(o) => o.values_mut().for_each(whole_floats),
        _ => {}
    }
}

/// These bytes only ever appear inside strings in JSON, so replacing them anywhere is safe.
fn go_escape(data: Vec<u8>) -> Vec<u8> {
    if !data.iter().any(|b| matches!(b, b'<' | b'>' | b'&' | 0xe2)) {
        return data;
    }
    let mut out = Vec::with_capacity(data.len() + 16);
    let mut i = 0;
    while i < data.len() {
        match data[i] {
            b'<' => out.extend_from_slice(b"\\u003c"),
            b'>' => out.extend_from_slice(b"\\u003e"),
            b'&' => out.extend_from_slice(b"\\u0026"),
            0xe2 if i + 2 < data.len() && data[i + 1] == 0x80 && (data[i + 2] == 0xa8 || data[i + 2] == 0xa9) => {
                out.extend_from_slice(if data[i + 2] == 0xa8 { b"\\u2028" } else { b"\\u2029" });
                i += 2;
            }
            b => out.push(b),
        }
        i += 1;
    }
    out
}

pub fn read_json<T: for<'a> Deserialize<'a>>(path: &Path) -> Option<T> {
    let data = std::fs::read(path).ok()?;
    match serde_json::from_slice(&data) {
        Ok(v) => Some(v),
        Err(e) => {
            logf!("{}: {e}", path.display());
            None
        }
    }
}

pub fn append_file(path: &Path, text: &str) -> std::io::Result<()> {
    let mut f = std::fs::OpenOptions::new().create(true).append(true).open(path)?;
    f.write_all(text.as_bytes())
}

/// A time as the Go hub wrote it in its JSON files: RFC 3339 with up to nine decimals (trailing zeros
/// dropped), "Z" for UTC; the zero time is 0001-01-01T00:00:00Z.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct GoTime(pub DateTime<FixedOffset>);

impl Default for GoTime {
    fn default() -> GoTime {
        GoTime::zero()
    }
}

impl GoTime {
    pub fn zero() -> GoTime {
        GoTime(Utc.with_ymd_and_hms(1, 1, 1, 0, 0, 0).unwrap().fixed_offset())
    }
    pub fn now() -> GoTime {
        GoTime(Utc::now().fixed_offset())
    }
    pub fn is_zero(&self) -> bool {
        *self == GoTime::zero()
    }
    pub fn utc(&self) -> DateTime<Utc> {
        self.0.with_timezone(&Utc)
    }
}

impl From<DateTime<Utc>> for GoTime {
    fn from(t: DateTime<Utc>) -> GoTime {
        GoTime(t.fixed_offset())
    }
}

impl std::fmt::Display for GoTime {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&rfc3339_nano(&self.0))
    }
}

impl Serialize for GoTime {
    fn serialize<S: Serializer>(&self, s: S) -> Result<S::Ok, S::Error> {
        s.serialize_str(&self.to_string())
    }
}

impl<'de> Deserialize<'de> for GoTime {
    fn deserialize<D: Deserializer<'de>>(d: D) -> Result<GoTime, D::Error> {
        let s = String::deserialize(d)?;
        parse_time(&s).map(GoTime).ok_or_else(|| serde::de::Error::custom(format!("bad time {s:?}")))
    }
}

pub fn parse_time(s: &str) -> Option<DateTime<FixedOffset>> {
    DateTime::parse_from_rfc3339(s.trim()).ok()
}

/// Go's time.RFC3339Nano: decimals only as many as needed, "Z" for UTC.
pub fn rfc3339_nano<Tz: TimeZone>(t: &DateTime<Tz>) -> String
where
    Tz::Offset: std::fmt::Display,
{
    let fixed = t.fixed_offset();
    let utc = fixed.offset().local_minus_utc() == 0;
    let mut s = fixed.to_rfc3339_opts(SecondsFormat::Nanos, utc);
    // "2026-09-30T04:24:16.022875000Z" -> "2026-09-30T04:24:16.022875Z"
    if let Some(dot) = s.find('.') {
        let end = s[dot..].find(['Z', '+', '-']).map(|i| dot + i).unwrap_or(s.len());
        let frac = s[dot + 1..end].trim_end_matches('0').to_string();
        let tail = s[end..].to_string();
        s.truncate(dot);
        if !frac.is_empty() {
            s.push('.');
            s.push_str(&frac);
        }
        s.push_str(&tail);
    }
    s
}

/// Go's time.RFC3339 (whole seconds).
pub fn rfc3339<Tz: TimeZone>(t: &DateTime<Tz>) -> String
where
    Tz::Offset: std::fmt::Display,
{
    let fixed = t.fixed_offset();
    let utc = fixed.offset().local_minus_utc() == 0;
    fixed.to_rfc3339_opts(SecondsFormat::Secs, utc)
}

/// A duration as Go prints one: "1.5s", "2m3s", "1h0m0s", "350ms".
pub fn go_duration(d: Duration) -> String {
    let nanos = d.as_nanos();
    if nanos == 0 {
        return "0s".into();
    }
    if nanos < 1_000 {
        return format!("{nanos}ns");
    }
    if nanos < 1_000_000 {
        return format!("{}µs", trim_float(nanos as f64 / 1e3));
    }
    if nanos < 1_000_000_000 {
        return format!("{}ms", trim_float(nanos as f64 / 1e6));
    }
    let total = d.as_secs();
    let (h, m) = (total / 3600, (total / 60) % 60);
    let secs = (total % 60) as f64 + d.subsec_nanos() as f64 / 1e9;
    let s = format!("{}s", trim_float(secs));
    if h > 0 {
        format!("{h}h{m}m{s}")
    } else if m > 0 {
        format!("{m}m{s}")
    } else {
        s
    }
}

fn trim_float(v: f64) -> String {
    let s = format!("{v:.9}");
    let s = s.trim_end_matches('0').trim_end_matches('.');
    s.to_string()
}

/// A number as Go's fmt prints a float64 (%v): shortest form, no ".0".
pub fn go_float(v: f64) -> String {
    if v.is_finite() && v == v.trunc() && v.abs() < 1e21 {
        format!("{}", v as i64)
    } else {
        format!("{v}")
    }
}

/// The address a request came from, without a zone ("fe80::1%end0" -> fe80::1).
pub fn peer_ip(peer: &SocketAddr) -> IpAddr {
    match peer.ip() {
        IpAddr::V6(v6) => v6.to_ipv4_mapped().map(IpAddr::V4).unwrap_or(IpAddr::V6(v6)),
        ip => ip,
    }
}

/// The home network, this machine, or a VPN into the home (Tailscale's 100.64.0.0/10, WireGuard).
pub fn is_home(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            let o = v4.octets();
            v4.is_loopback()
                || v4.is_private()
                || v4.is_link_local()
                || (o[0] == 100 && (o[1] & 0xc0) == 64)
        }
        IpAddr::V6(v6) => {
            let s = v6.segments();
            v6.is_loopback()
                || (s[0] & 0xfe00) == 0xfc00 // unique local (Go's IsPrivate)
                || (s[0] & 0xffc0) == 0xfe80 // link local
        }
    }
}

/// A JSON answer, compact, as the Go hub's json.Encoder wrote it (with a trailing newline).
pub fn json<T: Serialize + ?Sized>(value: &T) -> Response {
    json_indented(value, b"")
}

/// A JSON answer with its lines indented (Go's Encoder.SetIndent("", indent)).
pub fn json_indented<T: Serialize + ?Sized>(value: &T, indent: &[u8]) -> Response {
    let mut body = go_bytes(value, indent).unwrap_or_else(|_| b"null".to_vec());
    body.push(b'\n');
    (
        [(header::CONTENT_TYPE, HeaderValue::from_static("application/json"))],
        body,
    )
        .into_response()
}

/// JSON that must not be kept by the app (it changes).
pub fn json_no_store<T: Serialize + ?Sized>(value: &T) -> Response {
    let mut r = json(value);
    r.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    r
}

/// A plain-text error, as Go's http.Error writes one.
pub fn error(status: StatusCode, text: &str) -> Response {
    (
        status,
        [
            (header::CONTENT_TYPE, HeaderValue::from_static("text/plain; charset=utf-8")),
            (header::X_CONTENT_TYPE_OPTIONS, HeaderValue::from_static("nosniff")),
        ],
        format!("{text}\n"),
    )
        .into_response()
}

pub fn not_found() -> Response {
    error(StatusCode::NOT_FOUND, "404 page not found")
}

/// Takes every key out of a text before it is logged or shown.
pub fn redact(text: &str, secrets: &[String]) -> String {
    let mut out = text.to_string();
    for s in secrets {
        if !s.is_empty() {
            out = out.replace(s.as_str(), "REDACTED");
        }
    }
    out
}

/// A random text from an alphabet.
pub fn random_text(n: usize, alphabet: &str) -> String {
    use rand::Rng;
    let chars: Vec<char> = alphabet.chars().collect();
    let mut rng = rand::rng();
    (0..n).map(|_| chars[rng.random_range(0..chars.len())]).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn json_like_go() {
        let v = serde_json::json!({"a": 8.0, "b": 8.5, "c": 3, "d": "<x> & \u{2028}", "e": [1.0]});
        let got = String::from_utf8(go_bytes(&v, b"").unwrap()).unwrap();
        assert_eq!(got, r#"{"a":8,"b":8.5,"c":3,"d":"\u003cx\u003e \u0026 \u2028","e":[1]}"#);
        let got = String::from_utf8(go_bytes(&serde_json::json!({"a": [1]}), b" ").unwrap()).unwrap();
        assert_eq!(got, "{\n \"a\": [\n  1\n ]\n}");
    }

    #[test]
    fn times_like_go() {
        let t = parse_time("2026-09-30T04:24:16.022875Z").unwrap();
        assert_eq!(rfc3339_nano(&t), "2026-09-30T04:24:16.022875Z");
        let t = parse_time("2026-09-30T04:24:16Z").unwrap();
        assert_eq!(rfc3339_nano(&t), "2026-09-30T04:24:16Z");
        let t = parse_time("2026-11-09T20:02:15.5-05:00").unwrap();
        assert_eq!(rfc3339_nano(&t), "2026-11-09T20:02:15.5-05:00");
        let z: GoTime = serde_json::from_str("\"0001-01-01T00:00:00Z\"").unwrap();
        assert!(z.is_zero());
        assert_eq!(serde_json::to_string(&z).unwrap(), "\"0001-01-01T00:00:00Z\"");
    }

    #[test]
    fn durations_like_go() {
        assert_eq!(go_duration(Duration::from_millis(1500)), "1.5s");
        assert_eq!(go_duration(Duration::from_secs(123)), "2m3s");
        assert_eq!(go_duration(Duration::from_secs(3600)), "1h0m0s");
        assert_eq!(go_duration(Duration::from_millis(350)), "350ms");
        assert_eq!(go_float(49.0), "49");
        assert_eq!(go_float(12.5), "12.5");
    }

    #[test]
    fn home_addresses() {
        for a in ["192.168.1.5", "10.0.0.1", "127.0.0.1", "100.100.1.1", "172.27.66.2", "fe80::1", "fd00::1", "::1"] {
            assert!(is_home(a.parse().unwrap()), "{a}");
        }
        for a in ["8.8.8.8", "100.128.0.1", "2001:db8::1"] {
            assert!(!is_home(a.parse().unwrap()), "{a}");
        }
        let mapped: SocketAddr = "[::ffff:192.168.1.9]:5".parse().unwrap();
        assert!(is_home(peer_ip(&mapped)));
    }

    #[test]
    fn atomic_write() {
        let d = tempfile::tempdir().unwrap();
        let p = d.path().join("a").join("x.json");
        write_json(&p, &serde_json::json!({"a": 1}), 0o600).unwrap();
        assert_eq!(std::fs::read_to_string(&p).unwrap(), "{\n  \"a\": 1\n}");
        assert_eq!(std::fs::read_dir(p.parent().unwrap()).unwrap().count(), 1);
    }
}

/// Reads a JSON null (or a missing field, with #[serde(default)]) as the type's zero value, as Go does.
pub fn null_default<'de, D: Deserializer<'de>, T: Default + Deserialize<'de>>(d: D) -> Result<T, D::Error> {
    Ok(Option::<T>::deserialize(d)?.unwrap_or_default())
}

/// Writes an empty list as null, as Go writes a nil slice.
pub fn null_if_empty<S: Serializer, T: Serialize>(v: &[T], s: S) -> Result<S::Ok, S::Error> {
    if v.is_empty() { s.serialize_none() } else { v.serialize(s) }
}

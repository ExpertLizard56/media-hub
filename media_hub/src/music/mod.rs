//! The music library: the files in music/ (any folders), read for their tags, listed for the Music app
//! and served with ranges; waveform shapes (wave.rs) and small copies for phones (mobile.rs) made in
//! the background; finding and getting albums (brainz.rs, matching.rs, fetch.rs); removing songs (remove.rs).
//!
//! - GET /music/library.json: every track ({"tracks":[...]}, and "removed", remove.rs), gzipped when asked; rescanned every 5 minutes.
//! - GET /music/track/<id> (?quality=mobile for the small copy), /music/art/<id>, /music/wave/<id>.

pub mod brainz;
pub mod fetch;
pub mod matching;
pub mod mobile;
pub mod remove;
pub mod tags;
pub mod wave;

use std::collections::{HashMap, HashSet};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{Arc, LazyLock, Mutex, RwLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use axum::body::Body;
use axum::extract::{Path as UrlPath, Request, State};
use axum::http::{HeaderValue, StatusCode, header};
use axum::response::Response;
use regex::Regex;
use serde::Serialize;
use sha1::{Digest, Sha1};

use crate::hub::not_found;

pub const RESCAN: Duration = Duration::from_secs(5 * 60);

/// One track as the app sees it. Empty and zero fields are left out.
#[derive(Debug, Clone, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Track {
    pub id: String,
    pub title: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub artist: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub album_artist: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub album: String,
    #[serde(skip_serializing_if = "is_zero")]
    pub track: i64,
    #[serde(skip_serializing_if = "is_zero")]
    pub disc: i64,
    #[serde(skip_serializing_if = "is_zero")]
    pub year: i64,
    #[serde(skip_serializing_if = "is_zero")]
    pub duration_ms: i64,
    pub format: String,
    pub bytes: i64,
    #[serde(skip_serializing_if = "is_false")]
    pub has_art: bool,
    /// The small copy's size, once it's made (mobile.rs); 0 when there's none.
    #[serde(skip_serializing_if = "is_zero")]
    pub mobile_bytes: i64,
    /// When its waveform shape was made (unix seconds; wave.rs), 0 if not yet. The app keeps shapes,
    /// so a new one needs a new number.
    #[serde(skip_serializing_if = "is_zero")]
    pub wave: i64,
    #[serde(skip)]
    pub has_wave: bool,
    /// When the file arrived (its modification time, ms): "recently added".
    pub added: i64,

    #[serde(skip)]
    pub path: PathBuf,
    #[serde(skip)]
    pub modified: Option<SystemTime>,
    /// Where the embedded cover is, if any.
    #[serde(skip)]
    pub art_offset: i64,
    #[serde(skip)]
    pub art_length: i64,
    #[serde(skip)]
    pub art_mime: String,
    /// A cover file beside it, when there's no embedded one.
    #[serde(skip)]
    pub art_file: Option<PathBuf>,
}

fn is_zero(n: &i64) -> bool {
    *n == 0
}
fn is_false(b: &bool) -> bool {
    !*b
}

pub fn format_of(ext: &str) -> Option<&'static str> {
    Some(match ext {
        "mp3" => "mp3",
        "flac" => "flac",
        "wav" => "wav",
        "m4a" => "m4a",
        "aac" => "aac",
        "ogg" => "ogg",
        "opus" => "opus",
        _ => return None,
    })
}

fn content_type(format: &str) -> &'static str {
    match format {
        "mp3" => "audio/mpeg",
        "flac" => "audio/flac",
        "wav" => "audio/wav",
        "m4a" => "audio/mp4",
        "aac" => "audio/aac",
        _ => "audio/ogg",
    }
}

/// A file name's extension, lower case, without the dot ("" if none).
pub fn ext_of(name: &str) -> String {
    Path::new(name).extension().map(|e| e.to_string_lossy().to_lowercase()).unwrap_or_default()
}

pub fn is_audio(name: &str) -> bool {
    format_of(&ext_of(name)).is_some()
}

#[derive(Default)]
struct Listing {
    tracks: Vec<Arc<Track>>,
    by_id: HashMap<String, Arc<Track>>,
    json: Vec<u8>,
    /// The same, gzipped once per scan: a big library's list is several MB, a fraction of that zipped.
    gz: Vec<u8>,
}

pub struct Library {
    pub dir: PathBuf,
    waves: PathBuf,
    mobiles: PathBuf,
    /// One scan at a time (the 5-minute one, and one after a fetch).
    scanning: Mutex<()>,
    listing: RwLock<Listing>,
    /// Tracks whose small copy came out no smaller: not tried again until the hub restarts.
    not_worth_it: Mutex<HashSet<String>>,
    /// Songs taken off albums that are still here (remove.rs), and the file they're kept in.
    gone: Mutex<Vec<remove::RemovedSong>>,
    gone_file: PathBuf,
}

impl Library {
    /// The library under root (music/, music-waves/, music-mobile/), scanned once; no background work.
    pub fn open(root: &Path) -> Arc<Library> {
        let l = Arc::new(Library {
            dir: root.join("music"),
            waves: root.join("music-waves"),
            mobiles: root.join("music-mobile"),
            scanning: Mutex::new(()),
            listing: RwLock::new(Listing::default()),
            not_worth_it: Mutex::new(HashSet::new()),
            gone: Mutex::new(crate::hub::read_json(&root.join(remove::REMOVED_FILE)).unwrap_or_default()),
            gone_file: root.join(remove::REMOVED_FILE),
        });
        if let Err(e) = std::fs::create_dir_all(&l.dir) {
            logf!("music: {e}");
        }
        l.scan();
        l
    }

    /// Waveforms and small copies now, then a rescan every 5 minutes (on its own thread: it's files
    /// and ffmpeg, all blocking).
    pub fn start(self: &Arc<Library>) {
        let l = self.clone();
        std::thread::spawn(move || {
            l.make_waves();
            l.convert_mobile();
            loop {
                std::thread::sleep(RESCAN);
                l.scan();
                l.make_waves();
                l.convert_mobile();
            }
        });
    }

    pub fn tracks(&self) -> Vec<Arc<Track>> {
        self.listing.read().unwrap().tracks.clone()
    }

    pub fn track(&self, id: &str) -> Option<Arc<Track>> {
        self.listing.read().unwrap().by_id.get(id).cloned()
    }

    /// Reads the music folder, reusing what's known about files that haven't changed.
    pub fn scan(&self) {
        let _one = self.scanning.lock().unwrap();
        let start = Instant::now();
        let known = self.listing.read().unwrap().by_id.clone();
        let mut covers: HashMap<PathBuf, PathBuf> = HashMap::new();
        let mut tracks: Vec<Track> = Vec::new();
        let mut read = 0;
        self.walk(&self.dir.clone(), &known, &mut covers, &mut tracks, &mut read);
        let not_worth_it = self.not_worth_it.lock().unwrap().clone();
        for t in &mut tracks {
            t.art_file = None;
            if t.art_length == 0 {
                t.art_file = t.path.parent().and_then(|d| covers.get(d)).cloned();
            }
            t.has_art = t.art_length > 0 || t.art_file.is_some();
            t.wave = wave::made(&self.waves, &t.id);
            t.has_wave = t.wave > 0;
            t.mobile_bytes = 0;
            if mobile::needs(t, &not_worth_it) {
                t.mobile_bytes = mobile::size(&self.mobiles, &t.id);
            }
        }
        tracks.sort_by(|a, b| a.path.cmp(&b.path));
        #[derive(Serialize)]
        struct Body<'a> {
            tracks: &'a [Track],
            #[serde(skip_serializing_if = "Vec::is_empty")]
            removed: Vec<remove::RemovedSong>,
        }
        let removed = self.removed_from(&tracks);
        let body = match serde_json::to_vec(&Body { tracks: &tracks, removed }) {
            Ok(b) => b,
            Err(e) => {
                logf!("music: {e}");
                return;
            }
        };
        let mut zw = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::best());
        if let Err(e) = zw.write_all(&body) {
            logf!("music: {e}");
        }
        let gz = zw.finish().unwrap_or_default();
        let tracks: Vec<Arc<Track>> = tracks.into_iter().map(Arc::new).collect();
        let by_id = tracks.iter().map(|t| (t.id.clone(), t.clone())).collect();
        let n = tracks.len();
        let changed = {
            let mut l = self.listing.write().unwrap();
            let changed = l.tracks.len() != n || read > 0;
            *l = Listing { tracks, by_id, json: body, gz };
            changed
        };
        if changed {
            crate::event!("music_scanned", "tracks" => n, "read" => read, "ms" => start.elapsed().as_millis() as u64);
        }
    }

    fn walk(
        &self,
        dir: &Path,
        known: &HashMap<String, Arc<Track>>,
        covers: &mut HashMap<PathBuf, PathBuf>,
        tracks: &mut Vec<Track>,
        read: &mut usize,
    ) {
        let entries = match std::fs::read_dir(dir) {
            Ok(e) => e,
            Err(e) => {
                logf!("music: {e}");
                return;
            }
        };
        // Go's WalkDir goes in name order.
        let mut entries: Vec<_> = entries.flatten().collect();
        entries.sort_by_key(|e| e.file_name());
        for e in entries {
            let name = e.file_name().to_string_lossy().to_string();
            let path = e.path();
            let Ok(kind) = e.file_type() else { continue };
            if kind.is_dir() {
                if !name.starts_with('.') {
                    self.walk(&path, known, covers, tracks, read);
                }
                continue;
            }
            if cover_name(&name) {
                if !covers.contains_key(dir) || name.to_lowercase().starts_with("cover") {
                    covers.insert(dir.to_path_buf(), path);
                }
                continue;
            }
            let Some(format) = format_of(&ext_of(&name)) else { continue };
            if name.starts_with('.') {
                continue;
            }
            let Ok(info) = e.metadata() else { continue };
            let rel = path.strip_prefix(&self.dir).unwrap_or(&path).to_string_lossy().replace('\\', "/");
            let id = music_id(&rel);
            let modified = info.modified().ok();
            if let Some(old) = known.get(&id)
                && old.bytes == info.len() as i64
                && old.modified == modified
            {
                tracks.push((**old).clone());
                continue;
            }
            *read += 1;
            tracks.push(describe_track(&path, &rel, &id, format, info.len() as i64, modified));
        }
    }

    /// Marks the album's songs already in the library (by the same artist, same title).
    pub fn mark_have(&self, a: &mut brainz::AlbumInfo) {
        let artist = fold_words(&a.artist);
        let titles: HashSet<String> = self
            .tracks()
            .iter()
            .filter(|t| fold_words(&t.artist) == artist || fold_words(&t.album_artist) == artist)
            .map(|t| fold_words(&t.title))
            .collect();
        for s in &mut a.tracks {
            s.have = titles.contains(&fold_words(&s.title));
        }
    }

    /// Marks the search answers with songs in the library.
    pub fn mark_in_library(&self, albums: &mut [brainz::AlbumInfo]) {
        let mut have = HashSet::new();
        for t in self.tracks() {
            let album = fold_words(&strip_edition(&t.album));
            have.insert(format!("{}|{album}", fold_words(&t.album_artist)));
            have.insert(format!("{}|{album}", fold_words(&t.artist)));
        }
        for a in albums {
            a.in_library = have.contains(&format!("{}|{}", fold_words(&a.artist), fold_words(&strip_edition(&a.title))));
        }
    }
}

fn unix_ms(t: Option<SystemTime>) -> i64 {
    t.and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map(|d| d.as_millis() as i64).unwrap_or(0)
}

pub fn describe_track(path: &Path, rel: &str, id: &str, format: &str, size: i64, modified: Option<SystemTime>) -> Track {
    let mut t = Track {
        id: id.to_string(),
        format: format.to_string(),
        bytes: size,
        added: unix_ms(modified),
        path: path.to_path_buf(),
        modified,
        ..Default::default()
    };
    if let Ok(f) = std::fs::File::open(path) {
        let tg = match tags::read_tags(&f, size, format) {
            Ok(tg) => tg,
            Err(e) => {
                logf!("music: {rel}: {e}");
                tags::Tags::default()
            }
        };
        t.title = tg.title;
        t.artist = tg.artist;
        t.album_artist = tg.album_artist;
        t.album = tg.album;
        t.track = tg.track;
        t.disc = tg.disc;
        t.year = tg.year;
        t.duration_ms = tg.duration_ms;
        t.art_offset = tg.art_offset;
        t.art_length = tg.art_length;
        t.art_mime = tg.art_mime;
    }
    let from_name = names_from_path(rel);
    if t.title.is_empty() {
        t.title = from_name.title;
    }
    if t.artist.is_empty() {
        t.artist = from_name.artist;
    }
    if t.album.is_empty() {
        t.album = from_name.album;
    }
    if t.track == 0 {
        t.track = from_name.track;
    }
    apply_album_file(&mut t); // a fetched album's MusicBrainz details beat its files' tags
    t
}

fn re(s: &str) -> Regex {
    Regex::new(s).unwrap()
}

static LEADING_TRACK: LazyLock<Regex> = LazyLock::new(|| re(r"^(?:\d{1,2}-)?(\d{1,3})\s*[-.]\s+(.+)$"));
static LEADING_ZERO_TRACK: LazyLock<Regex> = LazyLock::new(|| re(r"^(?:\d{1,2}-)?(0\d{1,2})\s+(.+)$"));
static ARTIST_ALBUM: LazyLock<Regex> = LazyLock::new(|| re(r"^(.+?)\s+-\s+(.+?)(?:\s*[\(\[]\d{4}[\)\]])?$"));
static TRAILING_YEAR: LazyLock<Regex> = LazyLock::new(|| re(r"\s*[\(\[]\d{4}[\)\]]$"));
static DISC_FOLDER: LazyLock<Regex> = LazyLock::new(|| re(r"(?i)^(cd|disc|disk)\s*\d+$"));

/// What the folders and file name say: "Artist/Album (2004)/03 - Title.mp3", "Artist - Album/...",
/// "Artist - Title.mp3".
pub fn names_from_path(rel: &str) -> tags::Tags {
    let mut t = tags::Tags::default();
    let rel = rel.replace('\\', "/");
    let parts: Vec<&str> = rel.split('/').collect();
    let last = parts[parts.len() - 1];
    let mut name = match last.rfind('.') {
        Some(i) => &last[..i],
        None => last,
    }
    .replace('_', " ")
    .trim()
    .to_string();
    let m = LEADING_TRACK.captures(&name).or_else(|| LEADING_ZERO_TRACK.captures(&name));
    if let Some(m) = m {
        t.track = tags::leading_number(&m[1]);
        name = m[2].to_string();
    }
    let mut folders = &parts[..parts.len() - 1];
    if folders.is_empty()
        && let Some((artist, title)) = name.split_once(" - ")
    {
        t.artist = artist.trim().to_string();
        name = title.trim().to_string();
    }
    t.title = name;
    if let Some(last) = folders.last()
        && DISC_FOLDER.is_match(last)
    {
        folders = &folders[..folders.len() - 1];
    }
    let n = folders.len();
    if n >= 2 {
        t.artist = folders[n - 2].to_string();
        t.album = TRAILING_YEAR.replace_all(folders[n - 1], "").to_string();
        if let Some(m) = ARTIST_ALBUM.captures(folders[n - 1])
            && m[1].to_lowercase() == t.artist.to_lowercase()
        {
            t.album = m[2].to_string();
        }
    } else if n == 1 {
        if let Some(m) = ARTIST_ALBUM.captures(folders[0]) {
            t.artist = m[1].to_string();
            t.album = m[2].to_string();
        } else {
            t.album = TRAILING_YEAR.replace_all(folders[0], "").to_string();
        }
    }
    t
}

pub fn cover_name(name: &str) -> bool {
    let lower = name.to_lowercase();
    let Some((base, ext)) = lower.rsplit_once('.') else { return false };
    matches!(ext, "jpg" | "jpeg" | "png") && matches!(base, "cover" | "folder" | "front" | "album")
}

pub fn hex8(data: &[u8]) -> String {
    let sum = Sha1::digest(data);
    sum[..8].iter().map(|b| format!("{b:02x}")).collect()
}

pub fn music_id(rel: &str) -> String {
    hex8(rel.replace('\\', "/").as_bytes())
}

pub const ALBUM_FILE: &str = "album.json";

/// A fetched album's album.json (its MusicBrainz details) names the album and its songs.
fn apply_album_file(t: &mut Track) {
    let Some(dir) = t.path.parent() else { return };
    let Some(a) = crate::hub::read_json::<brainz::AlbumInfo>(&dir.join(ALBUM_FILE)) else { return };
    if a.title.is_empty() {
        return;
    }
    t.album = a.title.clone();
    t.album_artist = a.artist.clone();
    if t.artist.is_empty() {
        t.artist = a.artist.clone();
    }
    if a.year > 0 {
        t.year = a.year;
    }
    for s in &a.tracks {
        if s.number == t.track && (t.disc == 0 || s.disc == t.disc) {
            t.title = s.title.clone();
            if t.disc == 0 && s.disc > 1 {
                t.disc = s.disc;
            }
            break;
        }
    }
}

static NOT_WORD: LazyLock<Regex> = LazyLock::new(|| re(r"[^\p{L}\p{N}]+"));

/// Text as words to compare: lower case, "&" as "and", no apostrophes, no punctuation.
pub fn fold_words(s: &str) -> String {
    let s = s.to_lowercase().replace('&', " and ").replace(['\'', '’', '`'], "");
    NOT_WORD.replace_all(&s, " ").split_whitespace().collect::<Vec<_>>().join(" ")
}

pub fn word_set(s: &str) -> HashSet<String> {
    fold_words(s).split_whitespace().map(str::to_string).collect()
}

static EDITION: LazyLock<Regex> = LazyLock::new(|| re(r"\s*[\(\[][^\)\]]*[\)\]]\s*$"));

/// "Dookie (30th Anniversary Deluxe)" searched as "Dookie", which finds every edition.
pub fn strip_edition(title: &str) -> String {
    let stripped = EDITION.replace_all(title, "");
    let s = stripped.trim();
    if s.is_empty() { title.to_string() } else { s.to_string() }
}

/// Go's jsonError: {"error":kind,"message":msg} with the status.
pub fn json_error(status: StatusCode, kind: &str, message: &str) -> Response {
    let mut r = crate::hub::json(&serde_json::json!({"error": kind, "message": message}));
    *r.status_mut() = status;
    r
}

/// Takes the keys out of a message: "<key>" in their place.
pub fn redact(msg: &str, keys: &[&str]) -> String {
    let mut out = msg.to_string();
    for k in keys {
        if !k.is_empty() {
            out = out.replace(k, "<key>");
        }
    }
    out
}

// ---- serving ----

pub async fn serve_library(State(app): State<crate::App>, req: Request) -> Response {
    let gzip = req
        .headers()
        .get(header::ACCEPT_ENCODING)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v.contains("gzip"));
    let body = {
        let l = app.music.listing.read().unwrap();
        if gzip { l.gz.clone() } else { l.json.clone() }
    };
    let mut r = Response::new(Body::from(body));
    let h = r.headers_mut();
    h.insert(header::CONTENT_TYPE, HeaderValue::from_static("application/json"));
    h.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    h.insert(header::VARY, HeaderValue::from_static("Accept-Encoding"));
    if gzip {
        h.insert(header::CONTENT_ENCODING, HeaderValue::from_static("gzip"));
    }
    r
}

const KEEP_A_DAY: HeaderValue = HeaderValue::from_static("private, max-age=86400");

pub async fn serve_track(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    let Some(t) = app.music.track(&id) else { return not_found() };
    let mobile = query_value(&req, "quality") == "mobile";
    let (path, kind) = if mobile && t.mobile_bytes > 0 {
        (mobile::path(&app.music.mobiles, &t.id), "audio/mp4")
    } else {
        (t.path.clone(), content_type(&t.format))
    };
    if !path.is_file() {
        return not_found();
    }
    let mut r = crate::apps::serve_file(&path, req.headers()).await;
    let h = r.headers_mut();
    h.insert(header::CONTENT_TYPE, HeaderValue::from_static(kind));
    h.insert(header::CACHE_CONTROL, KEEP_A_DAY);
    r
}

pub async fn serve_art(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    let Some(t) = app.music.track(&id) else { return not_found() };
    if !t.has_art {
        return not_found();
    }
    if t.art_length > 0 {
        // The picture inside the file: small, read whole.
        let (path, off, len) = (t.path.clone(), t.art_offset, t.art_length);
        let data = tokio::task::spawn_blocking(move || {
            let f = std::fs::File::open(&path).ok()?;
            let mut buf = vec![0u8; len as usize];
            let mut done = 0;
            while done < buf.len() {
                match tags::At::read_at(&f, &mut buf[done..], (off as u64) + done as u64) {
                    Ok(0) | Err(_) => break,
                    Ok(n) => done += n,
                }
            }
            buf.truncate(done);
            Some(buf)
        })
        .await
        .ok()
        .flatten();
        let Some(data) = data else { return not_found() };
        let mut r = Response::new(Body::from(data));
        let h = r.headers_mut();
        if let Ok(v) = HeaderValue::from_str(&t.art_mime) {
            h.insert(header::CONTENT_TYPE, v);
        }
        h.insert(header::CACHE_CONTROL, KEEP_A_DAY);
        if let Some(m) = t.modified {
            let when = chrono::DateTime::<chrono::Utc>::from(m);
            if let Ok(v) = HeaderValue::from_str(&when.format("%a, %d %b %Y %H:%M:%S GMT").to_string()) {
                h.insert(header::LAST_MODIFIED, v);
            }
        }
        return r;
    }
    let Some(file) = t.art_file.clone() else { return not_found() };
    let mut r = crate::apps::serve_file(&file, req.headers()).await;
    r.headers_mut().insert(header::CACHE_CONTROL, KEEP_A_DAY);
    r
}

pub async fn serve_wave(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    let Some(t) = app.music.track(&id) else { return not_found() };
    if !t.has_wave {
        return not_found();
    }
    let mut r = crate::apps::serve_file(&wave::path(&app.music.waves, &t.id), req.headers()).await;
    let h = r.headers_mut();
    h.insert(header::CONTENT_TYPE, HeaderValue::from_static("application/octet-stream"));
    h.insert(header::CACHE_CONTROL, KEEP_A_DAY);
    r
}

/// The first value of a query parameter ("" if none).
pub fn query_value(req: &Request, name: &str) -> String {
    crate::access::query_map(req.uri().query()).remove(name).unwrap_or_default()
}

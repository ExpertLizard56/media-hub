//! The file track record: what happened each time a stream FILE was played or tested, movies and episodes
//! alike, so the Sorter can rank proven files up and push failed ones down. Built from the catalog folder:
//!
//! - plays.jsonl: the PC's Playback report (one record per play: started, start time, rebuffers, the link's
//!   fingerprint, and since Nov 22 the Sorter link's hash and file).
//! - links.jsonl: the PC's link tests (one line per link tried).
//! - audio.jsonl: the PC's sound log (one row per minute of a play; silent plays are reported, not judged).
//! - sorter-plays.jsonl: the Sorter's own /play results (did TorBox hand over a link, and how fast).
//!
//! A file is "<hash>/<file name>" once a Sorter link names it, else "fp:<fingerprint>" (first 12 hex of the
//! SHA-256 of the play link; older records only have that). Written to files.json in the same folder (the
//! Sorter reads it there) whenever an input changes, checked once a minute; also GET /catalog/files and
//! /catalog/file/{hash or fp}, home network only. Fields are only ever added, never renamed.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::extract::{Path as UrlPath, Request, State};
use axum::response::Response;
use chrono::{DateTime, FixedOffset, Local, NaiveDateTime, NaiveTime, SecondsFormat, TimeZone, Timelike};
use serde::{Deserialize, Serialize};
use serde_json::Value;

use super::record::median;
use super::{is_zero_f, write_catalog_json};
use crate::hub::null_default;

pub const FILE_INPUTS: [&str; 4] = ["plays.jsonl", "links.jsonl", "audio.jsonl", "sorter-plays.jsonl"];

fn is_zero_u(v: &i64) -> bool {
    *v == 0
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct FileRecord {
    pub key: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub hash: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub file: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub fps: Vec<String>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub titles: Vec<String>, // content ids (tt..., tt...:s:e) it was played or tested for
    pub plays: i64,
    pub started: i64,
    pub failed: i64,
    pub stalled: i64,
    #[serde(rename = "start_s_median", skip_serializing_if = "is_zero_f")]
    pub start_median: f64,
    #[serde(skip_serializing_if = "is_zero_u")]
    pub sound_plays: i64,
    #[serde(skip_serializing_if = "is_zero_u")]
    pub silent_plays: i64,
    pub links_ok: i64,
    pub links_failed: i64,
    #[serde(rename = "link_s_median", skip_serializing_if = "is_zero_f")]
    pub link_median: f64,
    pub sorter_ok: i64,
    pub sorter_failed: i64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub last_ok: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub last_fail: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub last_error: String,
    pub verdict: String, // proven, failed, stalls, untested

    #[serde(skip)]
    pub(super) starts: Vec<f64>,
    #[serde(skip)]
    pub(super) links: Vec<f64>,
    #[serde(skip)]
    pub(super) outcomes: Vec<Outcome>,
    #[serde(skip)]
    pub(super) last: Option<DateTime<FixedOffset>>,
}

#[derive(Debug, Clone, Copy)]
pub(super) struct Outcome {
    pub(super) ok: bool,
    pub(super) play: bool, // a real play (not a link test or a Sorter link)
    pub(super) stalled: bool,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct FileRecords {
    pub updated: String,
    pub files: Vec<FileRecord>,
}

pub struct FileTrack {
    pub dir: PathBuf,
    pub now: fn() -> DateTime<Local>,
    built: Mutex<(String, Option<Arc<FileRecords>>)>,
}

/// A change detector for a set of input files: name, modified time and size of those that exist.
pub fn inputs_sig(dir: &Path, names: &[&str]) -> String {
    let mut sig = String::new();
    for n in names {
        if let Ok(st) = std::fs::metadata(dir.join(n)) {
            sig.push_str(&format!("{n}{:?}{};", st.modified().ok(), st.len()));
        }
    }
    sig
}

impl FileTrack {
    pub fn new(dir: &Path) -> FileTrack {
        FileTrack { dir: dir.to_path_buf(), now: Local::now, built: Mutex::new((String::new(), None)) }
    }

    /// Rebuilds files.json once a minute when an input changed.
    pub fn keep_written(self: Arc<Self>) {
        std::thread::spawn(move || {
            loop {
                self.get();
                std::thread::sleep(Duration::from_secs(60));
            }
        });
    }

    /// The records, rebuilt (and files.json rewritten) only when an input file changed.
    pub fn get(&self) -> Arc<FileRecords> {
        let sig = inputs_sig(&self.dir, &FILE_INPUTS);
        let mut b = self.built.lock().unwrap();
        if let Some(r) = &b.1
            && b.0 == sig
        {
            return r.clone();
        }
        let r = Arc::new(build_file_records(&self.dir, (self.now)()));
        *b = (sig.clone(), Some(r.clone()));
        if !sig.is_empty()
            && let Err(e) = write_catalog_json(&self.dir.join("files.json"), &*r)
        {
            crate::event!("files_write_failed", "error" => e);
        }
        r
    }
}

/// GET /catalog/files[?verdict=]
pub async fn serve_files(State(app): State<crate::App>, req: Request) -> Response {
    if !crate::access::conn_of(&req).from_home() {
        return crate::hub::not_found();
    }
    let all = app.files.get();
    let q = crate::access::query_map(req.uri().query());
    if let Some(v) = q.get("verdict").filter(|v| !v.is_empty()) {
        let out = FileRecords {
            updated: all.updated.clone(),
            files: all.files.iter().filter(|f| f.verdict == *v).cloned().collect(),
        };
        return crate::hub::json_no_store(&out);
    }
    crate::hub::json_no_store(&*all)
}

/// GET /catalog/file/{key}
pub async fn serve_file(State(app): State<crate::App>, UrlPath(key): UrlPath<String>, req: Request) -> Response {
    if !crate::access::conn_of(&req).from_home() {
        return crate::hub::not_found();
    }
    let key = key.to_lowercase();
    let all = app.files.get();
    let out: Vec<&FileRecord> =
        all.files.iter().filter(|f| f.hash == key || f.key == key || f.fps.contains(&key)).collect();
    if out.is_empty() {
        return crate::hub::not_found();
    }
    crate::hub::json_no_store(&out)
}

// --- building ---

/// The JSON lines of a file (BOM and bad lines skipped).
pub fn read_lines(path: &Path) -> Vec<Value> {
    let Ok(data) = std::fs::read(path) else { return vec![] };
    data.split(|b| *b == b'\n')
        .map(|l| {
            let l = l.trim_ascii();
            l.strip_prefix(b"\xef\xbb\xbf").unwrap_or(l)
        })
        .filter(|l| !l.is_empty())
        .filter_map(|l| serde_json::from_slice(l).ok())
        .collect()
}

/// Decodes a line strictly, as Go's json.Unmarshal into a struct does (None on a type error).
pub fn decode<T: for<'de> Deserialize<'de>>(v: &Value) -> Option<T> {
    T::deserialize(v).ok()
}

/// RFC 3339, or a local time without a zone (the PC's scripts); None for Go's zero time.
pub fn parse_time(s: &str) -> Option<DateTime<FixedOffset>> {
    if let Ok(t) = DateTime::parse_from_rfc3339(s)
        && s.as_bytes().get(10) == Some(&b'T')
    {
        return Some(t);
    }
    let n = NaiveDateTime::parse_from_str(s, "%Y-%m-%dT%H:%M:%S%.f").ok()?;
    Local.from_local_datetime(&n).earliest().map(|t| t.fixed_offset())
}

pub fn base_name(s: &str) -> String {
    let s = match s.rfind(['/', '\\']) {
        Some(i) => &s[i + 1..],
        None => s,
    };
    s.trim().to_string()
}

/// One play, link test or Sorter link, before it is put under its file.
#[derive(Default, Clone)]
struct Event {
    hash: String,
    file: String,
    fp: String,
    title: String,
    kind: &'static str, // play, link, sorter
    at: Option<DateTime<FixedOffset>>,
    ok: bool,
    stalled: bool,
    seconds: f64,
    silent: bool,
    sound: bool,
    err: String,
}

#[derive(Deserialize, Default)]
struct Offered {
    #[serde(default, deserialize_with = "null_default")]
    fp: String,
    #[serde(default, deserialize_with = "null_default")]
    filename: String,
    #[serde(default, deserialize_with = "null_default")]
    hash: String,
    #[serde(default, deserialize_with = "null_default")]
    file: String,
}

pub fn build_file_records(dir: &Path, now: DateTime<Local>) -> FileRecords {
    let mut events: Vec<Event> = Vec::new();

    // Sound per play: box + play start -> any minute with sound.
    #[derive(Deserialize)]
    struct AudioLine {
        #[serde(default, deserialize_with = "null_default", rename = "box")]
        box_: String,
        #[serde(default, deserialize_with = "null_default")]
        play_started: String,
        #[serde(default, deserialize_with = "null_default")]
        sound: bool,
    }
    struct AudioPlay {
        box_: String,
        start: Option<DateTime<FixedOffset>>,
        sound: bool,
    }
    let mut audio: Vec<AudioPlay> = Vec::new();
    for raw in read_lines(&dir.join("audio.jsonl")) {
        let Some(a) = decode::<AudioLine>(&raw) else { continue };
        if a.play_started.is_empty() {
            continue;
        }
        let st = parse_time(&a.play_started);
        let i = match audio.iter().rposition(|x| x.box_ == a.box_ && x.start == st) {
            Some(i) => i,
            None => {
                audio.push(AudioPlay { box_: a.box_.clone(), start: st, sound: false });
                audio.len() - 1
            }
        };
        audio[i].sound = audio[i].sound || a.sound;
    }

    #[derive(Deserialize)]
    struct PlayLine {
        #[serde(default, deserialize_with = "null_default")]
        time: String,
        #[serde(default, deserialize_with = "null_default", rename = "box")]
        box_: String,
        #[serde(default, deserialize_with = "null_default")]
        play_time: String,
        #[serde(default)]
        started: Option<bool>,
        #[serde(default)]
        start_s: Option<f64>,
        #[serde(default, deserialize_with = "null_default")]
        rebuffers: i64,
        #[serde(default, deserialize_with = "null_default")]
        stream_fp: String,
        #[serde(default, deserialize_with = "null_default")]
        stream_hash: String,
        #[serde(default, deserialize_with = "null_default")]
        stream_file: String,
        #[serde(default, deserialize_with = "null_default")]
        content_id: String,
        #[serde(default, deserialize_with = "null_default")]
        offered: Vec<Offered>,
    }
    for raw in read_lines(&dir.join("plays.jsonl")) {
        let Some(p) = decode::<PlayLine>(&raw) else { continue };
        let Some(started) = p.started else { continue };
        if p.stream_fp.is_empty() && p.stream_hash.is_empty() {
            continue;
        }
        let mut e = Event {
            hash: p.stream_hash.to_lowercase(),
            file: base_name(&p.stream_file),
            fp: p.stream_fp.clone(),
            title: p.content_id.clone(),
            kind: "play",
            ok: started,
            stalled: started && p.rebuffers >= 3,
            ..Default::default()
        };
        if e.file.is_empty() {
            for o in &p.offered {
                if !o.fp.is_empty() && o.fp == p.stream_fp {
                    e.file = base_name(&o.filename);
                    if e.hash.is_empty() && !o.hash.is_empty() {
                        e.hash = o.hash.to_lowercase();
                        e.file = base_name(&o.file);
                    }
                }
            }
        }
        let recorded = parse_time(&p.time);
        e.at = recorded;
        if let (Ok(c), Some(rec)) = (NaiveTime::parse_from_str(&p.play_time, "%H:%M:%S%.f"), recorded) {
            let c = c.with_nanosecond(0).unwrap_or(c);
            let day = rec.date_naive();
            let mut at = Local.from_local_datetime(&day.and_time(c)).earliest();
            if let Some(a) = at
                && a.fixed_offset() > rec
            {
                at = Local.from_local_datetime(&(day.pred_opt().unwrap_or(day)).and_time(c)).earliest();
            }
            if let Some(a) = at {
                e.at = Some(a.fixed_offset());
            }
        }
        if let Some(s) = p.start_s
            && e.ok
        {
            e.seconds = s;
        }
        for a in &audio {
            if a.box_ == p.box_
                && let (Some(s), Some(at)) = (a.start, e.at)
                && (s - at).abs() <= chrono::Duration::minutes(3)
            {
                e.sound = a.sound;
                e.silent = !a.sound;
            }
        }
        if e.at.is_none() {
            continue;
        }
        events.push(e);
    }

    #[derive(Deserialize)]
    struct LinkLine {
        #[serde(default, deserialize_with = "null_default")]
        time: String,
        #[serde(default, deserialize_with = "null_default")]
        content_id: String,
        #[serde(default, deserialize_with = "null_default")]
        fp: String,
        #[serde(default, deserialize_with = "null_default")]
        filename: String,
        #[serde(default, deserialize_with = "null_default")]
        file: String,
        #[serde(default, deserialize_with = "null_default")]
        stream_hash: String,
        #[serde(default, deserialize_with = "null_default")]
        stream_file: String,
        #[serde(default, deserialize_with = "null_default")]
        ok: bool,
        #[serde(default)]
        resolve_s: Option<f64>,
        #[serde(default)]
        ttfb_s: Option<f64>,
        #[serde(default, deserialize_with = "null_default")]
        error: String,
    }
    for raw in read_lines(&dir.join("links.jsonl")) {
        let Some(l) = decode::<LinkLine>(&raw) else { continue };
        if l.fp.is_empty() && l.stream_hash.is_empty() {
            continue;
        }
        let mut e = Event {
            hash: l.stream_hash.to_lowercase(),
            file: base_name(&l.stream_file),
            fp: l.fp.clone(),
            title: l.content_id.clone(),
            kind: "link",
            at: parse_time(&l.time),
            ok: l.ok,
            err: l.error.clone(),
            ..Default::default()
        };
        if e.file.is_empty() {
            e.file = base_name(&l.filename);
        }
        if e.file.is_empty() {
            e.file = base_name(&l.file);
        }
        if let Some(s) = l.resolve_s {
            e.seconds = s;
        } else if let Some(s) = l.ttfb_s {
            e.seconds = s;
        }
        if e.at.is_some() {
            events.push(e);
        }
    }

    #[derive(Deserialize)]
    struct SorterLine {
        #[serde(default, deserialize_with = "null_default")]
        time: String,
        #[serde(default, deserialize_with = "null_default")]
        hash: String,
        #[serde(default, deserialize_with = "null_default")]
        file: String,
        #[serde(default, deserialize_with = "null_default")]
        ok: bool,
        #[serde(default, deserialize_with = "null_default")]
        link_s: f64,
        #[serde(default, deserialize_with = "null_default")]
        error: String,
    }
    for raw in read_lines(&dir.join("sorter-plays.jsonl")) {
        let Some(s) = decode::<SorterLine>(&raw) else { continue };
        if s.hash.len() != 40 {
            continue;
        }
        let e = Event {
            hash: s.hash.to_lowercase(),
            file: base_name(&s.file),
            kind: "sorter",
            at: parse_time(&s.time),
            ok: s.ok,
            seconds: s.link_s,
            err: s.error,
            ..Default::default()
        };
        if e.at.is_some() {
            events.push(e);
        }
    }

    // Keys: hash/file when known; a fingerprint seen next to a hash joins that file.
    let mut fp_key: HashMap<String, String> = HashMap::new();
    for e in &events {
        if !e.hash.is_empty() && !e.fp.is_empty() {
            fp_key.insert(e.fp.clone(), format!("{}/{}", e.hash, e.file));
        }
    }
    events.sort_by_key(|e| e.at); // stable
    let mut by_key: HashMap<String, FileRecord> = HashMap::new();
    for e in events {
        let key = if !e.hash.is_empty() {
            format!("{}/{}", e.hash, e.file)
        } else if let Some(k) = fp_key.get(&e.fp).filter(|k| !k.is_empty()) {
            k.clone()
        } else {
            format!("fp:{}", e.fp)
        };
        let f = by_key.entry(key.clone()).or_insert_with(|| FileRecord { key, ..Default::default() });
        if !e.hash.is_empty() {
            f.hash = e.hash.clone();
        }
        if !e.file.is_empty() && (f.file.is_empty() || !e.hash.is_empty()) {
            f.file = e.file.clone();
        }
        if !e.fp.is_empty() && !f.fps.contains(&e.fp) {
            f.fps.push(e.fp.clone());
        }
        if !e.title.is_empty() && !f.titles.contains(&e.title) {
            f.titles.push(e.title.clone());
        }
        match e.kind {
            "play" => {
                f.plays += 1;
                if e.ok {
                    f.started += 1;
                    if e.seconds > 0.0 {
                        f.starts.push(e.seconds);
                    }
                } else {
                    f.failed += 1;
                }
                if e.stalled {
                    f.stalled += 1;
                }
                if e.sound {
                    f.sound_plays += 1;
                }
                if e.silent {
                    f.silent_plays += 1;
                }
            }
            "link" => {
                if e.ok {
                    f.links_ok += 1;
                    if e.seconds > 0.0 {
                        f.links.push(e.seconds);
                    }
                } else {
                    f.links_failed += 1;
                }
            }
            _ => {
                if e.ok {
                    f.sorter_ok += 1;
                } else {
                    f.sorter_failed += 1;
                }
            }
        }
        let stamp = e.at.map(|t| t.to_rfc3339_opts(SecondsFormat::Secs, true)).unwrap_or_default();
        if e.ok {
            f.last_ok = stamp;
        } else {
            f.last_fail = stamp;
            if !e.err.is_empty() {
                f.last_error = e.err.clone();
            }
        }
        f.outcomes.push(Outcome { ok: e.ok, play: e.kind == "play", stalled: e.stalled });
        f.last = e.at;
    }

    let mut out = FileRecords {
        updated: now.fixed_offset().to_rfc3339_opts(SecondsFormat::Secs, true),
        files: Vec::with_capacity(by_key.len()),
    };
    for (_, mut f) in by_key {
        f.start_median = median(&f.starts);
        f.link_median = median(&f.links);
        f.verdict = verdict(&f).to_string();
        out.files.push(f);
    }
    out.files.sort_by(|a, b| b.last.cmp(&a.last).then_with(|| a.key.cmp(&b.key)));
    out
}

/// Failed when the latest outcome is a failure; stalls when the latest started play stalled (and nothing
/// failed after it); proven after a started play or two good link tests with the latest outcome good.
pub(super) fn verdict(f: &FileRecord) -> &'static str {
    let Some(last) = f.outcomes.last() else { return "untested" };
    if !last.ok {
        return "failed";
    }
    if let Some(o) = f.outcomes.iter().rev().find(|o| o.play && o.ok)
        && o.stalled
    {
        return "stalls";
    }
    if f.started > 0 || f.links_ok >= 2 { "proven" } else { "untested" }
}

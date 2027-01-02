//! One record per catalog movie with everything known about it, for other processes (AI tagging, a
//! stream sorter, scripts on the PC) rather than for people to read. Home network only:
//!
//! ```text
//! GET /catalog/movie/<tmdb id, tmdb:<id> or tt id>   one movie
//! GET /catalog/movies[?since=2026-11-15T10:00:00]    {"generated", "count", "movies": [...]}, by TMDB
//!                                                    id; since = only records updated at or after it
//! ```
//!
//! It puts together what the catalog folder (/share/media-hub/catalog/) holds, matched by the movie's
//! Stremio id (stream_id: the tt id, else tmdb:<id>):
//! - movies.json: TMDB, IMDb's rating and Wikidata's facts (mod.rs, sources.rs), plus today's tags, the
//!   rows the movie is in and whether corrections.json sets its tags.
//! - streams.json: the PC's stream check (what the Sorter offers; matched by "id").
//! - plays.jsonl: Playback report's records of plays (copied from the PC after each record).
//! - links.jsonl: Playback link tests' tries of single links (copied after each run).
//!
//! Each source appears once, in its own section, without what another section already says. Plays and
//! link tests are summed up (counts, medians), with each play newest first and the link tests grouped
//! by file, best first. Shows' episodes (tt...:season:episode) never match a movie. Times are local,
//! 2006-01-02T15:04:05, like the PC's; "updated" is the newest of them. A missing file leaves its
//! section out; each file is read again when it changes.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, LazyLock};
use std::time::SystemTime;

use axum::extract::{Path as UrlPath, State};
use axum::response::Response;
use chrono::{DateTime, Local};
use regex::Regex;
use serde::Serialize;
use serde_json::Value;

use super::{Catalog, is_false, is_zero_f, is_zero_i};
use crate::hub::GoTime;

pub const REC_TIME: &str = "%Y-%m-%dT%H:%M:%S";

#[derive(Serialize, Debug, Clone)]
pub struct MovieRecord {
    pub id: i64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub imdb: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub wikidata: String,
    pub title: String,
    #[serde(skip_serializing_if = "is_zero_i")]
    pub year: i64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub released: String,
    #[serde(skip_serializing_if = "is_zero_i")]
    pub runtime: i64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub overview: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub poster: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub backdrop: String,
    pub updated: String,
    pub ratings: RecRatings,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub facts: Option<RecFacts>,
    pub catalog: RecCatalog,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub streams: Option<RecStreams>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub plays: Option<RecPlays>,
    #[serde(rename = "linkTests", skip_serializing_if = "Option::is_none")]
    pub links: Option<RecLinks>,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct RecRating {
    pub rating: f64,
    pub votes: i64,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct RecRatings {
    pub tmdb: RecRating,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub imdb: Option<RecRating>,
    #[serde(rename = "sortBy")]
    pub sort_by: String,
    pub popularity: f64,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct RecFacts {
    #[serde(rename = "oscarWins")]
    pub oscar_wins: i64,
    #[serde(rename = "oscarNoms")]
    pub oscar_noms: i64,
    #[serde(rename = "basedOnBook")]
    pub based_on_book: bool,
    #[serde(rename = "trueStory")]
    pub true_story: bool,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub series: String,
    pub checked: String,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct RecCatalog {
    pub tags: Vec<String>,
    pub rows: Vec<String>,
    #[serde(skip_serializing_if = "is_false")]
    pub corrected: bool,
    #[serde(rename = "noStreams", skip_serializing_if = "is_false")]
    pub no_streams: bool,
    pub added: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub detailed: String,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct RecStreams {
    pub count: i64,
    pub count4k: i64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub top: String,
    #[serde(rename = "askSeconds", skip_serializing_if = "is_zero_f")]
    pub ask_s: f64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub error: String,
    pub checked: String,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct RecPlays {
    pub count: i64,
    pub started: i64,
    #[serde(rename = "avgStartSeconds", skip_serializing_if = "is_zero_f")]
    pub avg_start_s: f64,
    pub rebuffers: i64,
    pub last: String,
    pub list: Vec<RecPlay>, // newest first
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct RecPlay {
    pub time: String,
    #[serde(rename = "box", skip_serializing_if = "String::is_empty")]
    pub box_: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub engine: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub decoder: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub display: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub started: Option<bool>,
    #[serde(rename = "startSeconds", skip_serializing_if = "Option::is_none")]
    pub start_s: Option<f64>,
    #[serde(skip_serializing_if = "is_zero_i")]
    pub rebuffers: i64,
    #[serde(skip_serializing_if = "is_zero_i")]
    pub errors: i64,
    #[serde(rename = "failedTries", skip_serializing_if = "is_zero_i")]
    pub failed_tries: i64, // plays just before it that never started
    #[serde(skip_serializing_if = "is_zero_i")]
    pub rank: i64, // its place in the Sorter's list
    #[serde(skip_serializing_if = "String::is_empty")]
    pub file: String,
    #[serde(skip_serializing_if = "is_zero_f")]
    pub gb: f64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub host: String, // TorBox server
    #[serde(skip_serializing_if = "String::is_empty")]
    pub row: String, // Media Hub row it was on, if any
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct RecLinks {
    pub tries: i64,
    pub worked: i64,
    #[serde(rename = "medianMbps", skip_serializing_if = "is_zero_f")]
    pub median_mbps: f64,
    #[serde(rename = "medianResolveSeconds", skip_serializing_if = "is_zero_f")]
    pub median_resolve: f64,
    pub last: String,
    pub files: Vec<RecLinkFile>, // working and fastest first
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct RecLinkFile {
    pub file: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub resolution: String,
    #[serde(skip_serializing_if = "is_zero_f")]
    pub gb: f64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub addon: String, // Comet, MediaFusion, ...
    #[serde(skip_serializing_if = "String::is_empty")]
    pub indexer: String, // where the addon found it
    pub tries: i64,
    pub worked: i64,
    #[serde(rename = "bestRank", skip_serializing_if = "is_zero_i")]
    pub best_rank: i64,
    #[serde(rename = "bestMbps", skip_serializing_if = "is_zero_f")]
    pub best_mbps: f64,
    #[serde(rename = "medianResolveSeconds", skip_serializing_if = "is_zero_f")]
    pub median_resolve: f64,
    #[serde(rename = "lastError", skip_serializing_if = "String::is_empty")]
    pub last_error: String,
    pub last: String,
}

pub type ById = Arc<HashMap<String, Vec<Value>>>;

/// A JSON array or JSON-lines file of records, grouped by "content_id" (else "id"), read again only
/// when the file changes.
#[derive(Default)]
pub struct KeyedFile {
    path: PathBuf,
    modified: Option<SystemTime>,
    size: u64,
    by_id: Option<ById>,
}

impl KeyedFile {
    pub fn get(&mut self, path: &Path, lines: bool) -> Option<ById> {
        let Ok(st) = std::fs::metadata(path) else {
            self.by_id = None;
            return None;
        };
        let modified = st.modified().ok();
        if let Some(b) = &self.by_id
            && self.path == path
            && self.modified == modified
            && self.size == st.len()
        {
            return Some(b.clone());
        }
        let data = std::fs::read(path).ok()?;
        let data = data.strip_prefix(b"\xef\xbb\xbf").unwrap_or(&data); // PowerShell may write a BOM
        let items: Vec<Value> = if lines {
            data.split(|b| *b == b'\n')
                .map(|l| l.trim_ascii())
                .filter(|l| !l.is_empty())
                .filter_map(|l| serde_json::from_slice(l).ok())
                .collect()
        } else {
            match serde_json::from_slice(data) {
                Ok(v) => v,
                Err(e) => {
                    let file = path.file_name().map(|f| f.to_string_lossy().into_owned()).unwrap_or_default();
                    crate::event!("catalog_record_unreadable", "file" => file, "error" => e);
                    return None;
                }
            }
        };
        let mut by_id: HashMap<String, Vec<Value>> = HashMap::new();
        for it in items {
            if !(it.is_object() || it.is_null()) {
                continue; // Go's decode into a struct fails on these
            }
            let mut id = text(&it, "content_id").unwrap_or_default();
            if id.is_empty() {
                id = text(&it, "id").unwrap_or_default();
            }
            by_id.entry(id).or_default().push(it); // id-less records under "": title records match some by title
        }
        let b = Arc::new(by_id);
        self.path = path.to_path_buf();
        self.modified = modified;
        self.size = st.len();
        self.by_id = Some(b.clone());
        Some(b)
    }
}

/// The catalog's cached copies of the PC's files.
#[derive(Default)]
pub struct Files {
    pub streams: KeyedFile,
    pub plays: KeyedFile,
    pub links: KeyedFile,
}

// --- Partial decodes: a field of an unexpected type is left empty and the rest still read (as Go's
// json.Unmarshal keeps going after a type error), so the PC's records can grow without breaking this.
// Keys match as Go's do: exactly, else ignoring case.

pub fn field<'a>(v: &'a Value, key: &str) -> Option<&'a Value> {
    let o = v.as_object()?;
    o.get(key).or_else(|| o.iter().find(|(k, _)| k.eq_ignore_ascii_case(key)).map(|(_, v)| v))
}

pub fn text(v: &Value, key: &str) -> Option<String> {
    field(v, key)?.as_str().map(str::to_string)
}

pub fn num(v: &Value, key: &str) -> Option<f64> {
    field(v, key)?.as_f64()
}

pub fn flag(v: &Value, key: &str) -> Option<bool> {
    field(v, key)?.as_bool()
}

/// An object field (Go's pointer to a struct): None if missing, null or not an object.
pub fn object<'a>(v: &'a Value, key: &str) -> Option<&'a Value> {
    field(v, key).filter(|f| f.is_object())
}

fn s(v: &Value, key: &str) -> String {
    text(v, key).unwrap_or_default()
}

fn n(v: &Value, key: &str) -> f64 {
    num(v, key).unwrap_or(0.0)
}

/// Go's float64(int(x)): towards zero.
fn trunc(x: f64) -> f64 {
    (x as i64) as f64
}

pub fn rec_stamp(t: &GoTime) -> String {
    if t.is_zero() { String::new() } else { stamp(&t.0.with_timezone(&Local)) }
}

pub fn stamp(t: &DateTime<Local>) -> String {
    t.format(REC_TIME).to_string()
}

pub fn median(v: &[f64]) -> f64 {
    if v.is_empty() {
        return 0.0;
    }
    let mut s = v.to_vec();
    s.sort_by(|a, b| a.total_cmp(b));
    let mut m = s[s.len() / 2];
    if s.len() % 2 == 0 {
        m = (s[s.len() / 2 - 1] + m) / 2.0;
    }
    trunc(m * 100.0 + 0.5) / 100.0
}

pub fn rec_streams_from(raw: &Value) -> RecStreams {
    RecStreams {
        count: num(raw, "streams").map(|v| v as i64).unwrap_or(0),
        count4k: n(raw, "streams_4k") as i64,
        top: s(raw, "top"),
        ask_s: n(raw, "seconds"),
        error: s(raw, "error"),
        checked: s(raw, "checked"),
    }
}

pub fn rec_plays_from(raws: &[Value]) -> RecPlays {
    let mut out = RecPlays::default();
    let mut starts = Vec::new();
    for raw in raws {
        let mut p = RecPlay {
            time: s(raw, "time"),
            box_: s(raw, "box"),
            engine: s(raw, "engine"),
            decoder: s(raw, "decoder"),
            display: s(raw, "display"),
            started: flag(raw, "started"),
            start_s: num(raw, "start_s"),
            rebuffers: n(raw, "rebuffers") as i64,
            errors: n(raw, "playback_errors") as i64,
            rank: n(raw, "played_rank") as i64,
            ..Default::default()
        };
        if let Some(Value::Array(earlier)) = field(raw, "earlier_plays") {
            p.failed_tries = earlier.iter().filter_map(Value::as_str).filter(|e| e.contains("NEVER STARTED")).count() as i64;
        }
        if let Some(sv) = object(raw, "served") {
            p.file = s(sv, "file");
            p.host = s(sv, "host");
            p.gb = trunc(n(sv, "bytes") / 1e7 + 0.5) / 100.0;
        }
        if p.file.is_empty()
            && let Some(tb) = object(raw, "torbox")
        {
            p.file = s(tb, "file");
            p.gb = n(tb, "file_gb");
        }
        if let Some(mh) = object(raw, "media_hub") {
            p.row = s(mh, "row");
        }
        out.count += 1;
        if p.started == Some(true) {
            out.started += 1;
        }
        if let Some(st) = p.start_s {
            starts.push(st);
        }
        out.rebuffers += p.rebuffers;
        out.list.push(p);
    }
    out.list.sort_by(|a, b| b.time.cmp(&a.time));
    if let Some(p) = out.list.first() {
        out.last = p.time.clone();
    }
    if !starts.is_empty() {
        let sum: f64 = starts.iter().sum();
        out.avg_start_s = trunc(sum / starts.len() as f64 * 10.0 + 0.5) / 10.0;
    }
    out
}

static ADDON_NAME: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*\[[^\]]*\]\s*([^\s\[]+)").unwrap()); // "[TB⚡] Comet 2160p" -> Comet
static INDEXER_NAME: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"🔍\s*([^|🌎📁📝\n]+)").unwrap()); // "🔍 StremThru | ..." -> StremThru

pub fn rec_links_from(raws: &[Value]) -> RecLinks {
    let mut out = RecLinks::default();
    let mut by_file: HashMap<String, RecLinkFile> = HashMap::new();
    let mut order: Vec<String> = Vec::new();
    let (mut mbps, mut resolve) = (Vec::new(), Vec::new());
    let mut file_resolve: HashMap<String, Vec<f64>> = HashMap::new();
    for raw in raws {
        let time = s(raw, "time");
        let mut key = s(raw, "file");
        if key.is_empty() {
            key = s(raw, "filename");
        }
        if key.is_empty() {
            continue;
        }
        let f = by_file.entry(key.clone()).or_insert_with(|| {
            order.push(key.clone());
            let mut f = RecLinkFile { file: key.clone(), resolution: s(raw, "resolution"), ..Default::default() };
            if let Some(m) = ADDON_NAME.captures(&s(raw, "name")) {
                f.addon = m[1].to_string();
            }
            if let Some(m) = INDEXER_NAME.captures(&s(raw, "description")) {
                f.indexer = m[1].trim().to_string();
            }
            f
        });
        let b = n(raw, "bytes").max(n(raw, "offered_bytes"));
        if b > 0.0 {
            f.gb = trunc(b / 1e7 + 0.5) / 100.0;
        }
        f.tries += 1;
        out.tries += 1;
        let r = n(raw, "rank") as i64;
        if r > 0 && (f.best_rank == 0 || r < f.best_rank) {
            f.best_rank = r;
        }
        let err = s(raw, "error");
        if flag(raw, "ok").unwrap_or(false) {
            let m = n(raw, "mbps");
            f.worked += 1;
            out.worked += 1;
            f.best_mbps = f.best_mbps.max(m);
            if m > 0.0 {
                mbps.push(m);
            }
            if let Some(rs) = num(raw, "resolve_s") {
                resolve.push(rs);
                file_resolve.entry(key.clone()).or_default().push(rs);
            }
        } else if !err.is_empty() && time >= f.last {
            f.last_error = err;
        }
        if time > f.last {
            f.last = time.clone();
        }
        if time > out.last {
            out.last = time;
        }
    }
    for k in order {
        let mut f = by_file.remove(&k).unwrap();
        f.median_resolve = median(file_resolve.get(&k).map(Vec::as_slice).unwrap_or(&[]));
        out.files.push(f);
    }
    out.files.sort_by(|a, b| {
        (b.worked > 0)
            .cmp(&(a.worked > 0))
            .then_with(|| b.best_mbps.partial_cmp(&a.best_mbps).unwrap_or(std::cmp::Ordering::Equal))
    });
    out.median_mbps = median(&mbps);
    out.median_resolve = median(&resolve);
    out
}

impl Catalog {
    /// The PC's files, each read again only when it changed.
    pub fn record_files(&self) -> (Option<ById>, Option<ById>, Option<ById>) {
        let mut f = self.records.lock().unwrap();
        (
            f.streams.get(&self.dir.join("streams.json"), false),
            f.plays.get(&self.dir.join("plays.jsonl"), true),
            f.links.get(&self.dir.join("links.jsonl"), true),
        )
    }

    /// The records of these movies (all of them when ids is None), in TMDB id order.
    pub fn records(&self, ids: Option<Vec<i64>>) -> Vec<MovieRecord> {
        let (streams, plays, links) = self.record_files();
        let now = self.now();
        let mut st = self.state.lock().unwrap();
        st.load_no_streams(&self.dir, now, false);
        st.lineups(&self.dir, now);
        let mut rows: HashMap<i64, Vec<String>> = HashMap::new();
        for r in st.row_names() {
            if let Some(ids) = st.lineups.as_ref().and_then(|l| l.get(&r.id)) {
                for id in ids {
                    rows.entry(*id).or_default().push(r.id.clone());
                }
            }
        }
        let ids = ids.unwrap_or_else(|| {
            let mut all: Vec<i64> = st.movies.keys().copied().collect();
            all.sort();
            all
        });
        let lookup = |f: &Option<ById>, sid: &str| f.as_ref().and_then(|f| f.get(sid)).filter(|v| !v.is_empty()).cloned();
        let mut out = Vec::with_capacity(ids.len());
        for id in ids {
            let Some(m) = st.movies.get(&id) else { continue };
            let sid = m.stream_id();
            let mut rec = MovieRecord {
                id,
                imdb: m.imdb.clone(),
                wikidata: m.wikidata.clone(),
                title: m.title.clone(),
                year: m.year(),
                released: m.released.clone(),
                runtime: m.runtime,
                overview: m.overview.clone(),
                poster: String::new(),
                backdrop: String::new(),
                updated: String::new(),
                ratings: RecRatings {
                    tmdb: RecRating { rating: m.rating, votes: m.votes },
                    imdb: None,
                    sort_by: "tmdb".into(),
                    popularity: m.popularity,
                },
                facts: None,
                catalog: RecCatalog {
                    tags: st.tags_for(m),
                    rows: rows.remove(&id).unwrap_or_default(),
                    corrected: st.corrections.contains_key(&id),
                    no_streams: st.no_streams.contains(&sid),
                    added: rec_stamp(&m.added),
                    detailed: rec_stamp(&m.detailed),
                },
                streams: None,
                plays: None,
                links: None,
            };
            if !m.poster.is_empty() {
                rec.poster = format!("https://image.tmdb.org/t/p/w500{}", m.poster);
            }
            if !m.backdrop.is_empty() {
                rec.backdrop = format!("https://image.tmdb.org/t/p/w1280{}", m.backdrop);
            }
            if m.imdb_rating > 0.0 {
                rec.ratings.imdb = Some(RecRating { rating: m.imdb_rating, votes: m.imdb_votes });
                let (r, v) = m.best_rating();
                if r == m.imdb_rating && v == m.imdb_votes {
                    rec.ratings.sort_by = "imdb".into();
                }
            }
            if !m.wikidata_checked.is_zero() {
                rec.facts = Some(RecFacts {
                    oscar_wins: m.oscar_wins,
                    oscar_noms: m.oscar_noms,
                    based_on_book: m.based_on_book,
                    true_story: m.true_story,
                    series: m.series.clone(),
                    checked: rec_stamp(&m.wikidata_checked),
                });
            }
            if let Some(s) = lookup(&streams, &sid) {
                rec.streams = Some(rec_streams_from(s.last().unwrap()));
            }
            if let Some(p) = lookup(&plays, &sid) {
                rec.plays = Some(rec_plays_from(&p));
            }
            if let Some(l) = lookup(&links, &sid) {
                rec.links = Some(rec_links_from(&l));
            }
            let mut updated = rec.catalog.added.clone().max(rec.catalog.detailed.clone());
            for t in [
                rec.facts.as_ref().map(|f| &f.checked),
                rec.streams.as_ref().map(|s| &s.checked),
                rec.plays.as_ref().map(|p| &p.last),
                rec.links.as_ref().map(|l| &l.last),
            ]
            .into_iter()
            .flatten()
            {
                if *t > updated {
                    updated = t.clone();
                }
            }
            rec.updated = updated;
            out.push(rec);
        }
        out
    }

    /// The TMDB id for "603", "tmdb:603" or "tt0133093" (0 if unknown).
    pub fn movie_id(&self, key: &str) -> i64 {
        if let Ok(id) = key.strip_prefix("tmdb:").unwrap_or(key).parse::<i64>() {
            return id;
        }
        let st = self.state.lock().unwrap();
        st.movies.iter().filter(|(_, m)| m.imdb == key).map(|(id, _)| *id).min().unwrap_or(0)
    }
}

/// GET /catalog/movie/{id}
pub async fn serve_movie_record(
    State(app): State<crate::App>,
    UrlPath(id): UrlPath<String>,
    req: axum::extract::Request,
) -> Response {
    if !crate::access::conn_of(&req).from_home() {
        return crate::hub::not_found();
    }
    let c = &app.catalog;
    let recs = c.records(Some(vec![c.movie_id(&id)]));
    match recs.into_iter().next() {
        Some(r) => crate::hub::json_no_store(&r),
        None => crate::hub::not_found(),
    }
}

/// GET /catalog/movies[?since=]
pub async fn serve_movie_records(
    State(app): State<crate::App>,
    req: axum::extract::Request,
) -> Response {
    if !crate::access::conn_of(&req).from_home() {
        return crate::hub::not_found();
    }
    let q = crate::access::query_map(req.uri().query());
    let c = &app.catalog;
    let mut recs = c.records(None);
    if let Some(since) = q.get("since").filter(|s| !s.is_empty()) {
        recs.retain(|r| r.updated >= *since);
    }
    #[derive(Serialize)]
    struct Out {
        count: usize, // Go wrote a map: keys sorted
        generated: String,
        movies: Vec<MovieRecord>,
    }
    crate::hub::json_no_store(&Out { count: recs.len(), generated: stamp(&c.now()), movies: recs })
}

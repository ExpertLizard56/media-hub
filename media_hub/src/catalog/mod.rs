//! The movie catalog: rows of movies (tag rows, holiday rows, new releases) built from TMDB, for the TV
//! app's On Demand section (ondemand.rs) and a Stremio add-on (stremio.rs). Nothing in here knows about
//! Stremio: both read rows() and movie(). Shows are in shows.rs, title pages and searching in pages.rs.
//!
//! - Turned on by the option tmdb_api_key; empty = off and nothing else changes.
//! - Every day (and on the first start) it pulls movies from TMDB: popular English movies per genre,
//!   new releases and the best-rated; plus details (IMDb id, runtime) of any movie it hasn't seen.
//! - Each movie has several tags. The starting tags are the owner's own hand sorting
//!   (catalogdata/seed.json, one genre each, plus the holiday lists); other movies get theirs from
//!   TMDB's genres. catalog/corrections.json ({"<tmdb id>": ["Tag", ...]}) replaces a movie's tags and
//!   always wins; it's read again when it changes.
//! - The day's lineup of each row: better-rated and new movies first, a little shuffled each day,
//!   movies that were on a row's first screen in the last week pushed down; same order all day.
//! - Files in /share/media-hub/catalog/: movies.json (everything known), shown.json (what each row
//!   showed first, by day), state.json, corrections.json (the owner's), streams.json (the PC's stream
//!   check: a movie it checked that came back with no streams and no error is left out of every row).
//! - IMDb ratings and Wikidata facts come from sources.rs, once a day after the refresh.
//! - Everything known per movie comes together in record.rs; per watched title in titles.rs; per
//!   file in files.rs; per box in devices.rs.

pub mod devices;
pub mod files;
pub mod pages;
pub mod record;
pub mod shows;
pub mod sources;
pub mod titles;

use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

use axum::extract::{Request, State as Ax};
use axum::response::Response;
use chrono::{DateTime, Days, Local, NaiveDate, Timelike, Utc};
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};

use crate::access::conn_of;
use crate::hub::{GoTime, go_bytes, null_default, write_atomic};

/// A tag needs this many movies to become a row.
pub const MIN_ROW: usize = 8;
/// The part of a row seen without scrolling: what "shown" remembers.
pub const FIRST_SCREEN: usize = 20;
/// How long a movie that was on a row's first screen is pushed down.
pub const SHOWN_DAYS: i64 = 7;
/// New releases: out within this many days.
pub const NEW_DAYS: u64 = 120;
/// Details (IMDb id, runtime) are fetched again after this long.
pub const DETAILS_DAYS: i64 = 60;
/// The daily refresh runs once the local hour reaches this.
pub const REFRESH_HOUR: u32 = 4;

/// TMDB's movie genres, with the tag each gives a movie that isn't in the hand sorting.
pub const GENRES: [(i64, &str); 19] = [
    (28, "Action"),
    (12, "Adventure"),
    (16, "Animation"),
    (35, "Comedy"),
    (80, "Crime"),
    (99, "Documentary"),
    (18, "Drama"),
    (10751, "Family"),
    (14, "Fantasy"),
    (36, "History"),
    (27, "Horror"),
    (10402, "Music"),
    (9648, "Mystery"),
    (10749, "Romance"),
    (878, "Science Fiction"),
    (10770, "TV Movie"),
    (53, "Thriller"),
    (10752, "War"),
    (37, "Western"),
];

fn genre_tag(g: i64) -> &'static str {
    GENRES.iter().find(|(id, _)| *id == g).map(|(_, t)| *t).unwrap_or("")
}

/// Tags that never become a row of their own (the holidays have their own rows).
const NO_ROW: [&str; 1] = ["Seasonal"];

fn is_false(b: &bool) -> bool {
    !*b
}
fn is_zero_i(v: &i64) -> bool {
    *v == 0
}
fn is_zero_f(v: &f64) -> bool {
    *v == 0.0
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
pub struct Movie {
    pub id: i64,
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "null_default")]
    pub imdb: String,
    #[serde(default, deserialize_with = "null_default")]
    pub title: String,
    /// YYYY-MM-DD
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "null_default")]
    pub released: String,
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "null_default")]
    pub overview: String,
    /// TMDB image path
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "null_default")]
    pub poster: String,
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "null_default")]
    pub backdrop: String,
    #[serde(default, deserialize_with = "null_default")]
    pub rating: f64,
    #[serde(default, deserialize_with = "null_default")]
    pub votes: i64,
    #[serde(default, deserialize_with = "null_default")]
    pub popularity: f64,
    #[serde(default, skip_serializing_if = "is_zero_i", deserialize_with = "null_default")]
    pub runtime: i64,
    #[serde(default, rename = "genreIds", skip_serializing_if = "Vec::is_empty", deserialize_with = "null_default")]
    pub genre_ids: Vec<i64>,
    #[serde(default)]
    pub added: GoTime,
    #[serde(default)]
    pub detailed: GoTime,
    // From sources.rs.
    #[serde(default, rename = "imdbRating", skip_serializing_if = "is_zero_f", deserialize_with = "null_default")]
    pub imdb_rating: f64,
    #[serde(default, rename = "imdbVotes", skip_serializing_if = "is_zero_i", deserialize_with = "null_default")]
    pub imdb_votes: i64,
    /// Q id
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "null_default")]
    pub wikidata: String,
    #[serde(default, rename = "oscarWins", skip_serializing_if = "is_zero_i", deserialize_with = "null_default")]
    pub oscar_wins: i64,
    #[serde(default, rename = "oscarNoms", skip_serializing_if = "is_zero_i", deserialize_with = "null_default")]
    pub oscar_noms: i64,
    #[serde(default, rename = "basedOnBook", skip_serializing_if = "is_false", deserialize_with = "null_default")]
    pub based_on_book: bool,
    #[serde(default, rename = "trueStory", skip_serializing_if = "is_false", deserialize_with = "null_default")]
    pub true_story: bool,
    #[serde(default, skip_serializing_if = "String::is_empty", deserialize_with = "null_default")]
    pub series: String,
    #[serde(default, rename = "wikidataChecked")]
    pub wikidata_checked: GoTime,
    /// Tags as served (tags_for); not saved.
    #[serde(skip)]
    pub tags: Vec<String>,
}

impl Movie {
    pub fn new(id: i64, added: GoTime) -> Movie {
        Movie { id, added, ..Default::default() }
    }

    /// The id players look streams up by: the IMDb id if there is one, else tmdb:<id>.
    pub fn stream_id(&self) -> String {
        if self.imdb.is_empty() { format!("tmdb:{}", self.id) } else { self.imdb.clone() }
    }

    pub fn year(&self) -> i64 {
        self.released.get(..4).and_then(|y| y.parse().ok()).unwrap_or(0)
    }

    /// The rating to sort by: IMDb's when it has more votes than TMDB's.
    pub fn best_rating(&self) -> (f64, i64) {
        if self.imdb_rating > 0.0 && self.imdb_votes > self.votes {
            (self.imdb_rating, self.imdb_votes)
        } else {
            (self.rating, self.votes)
        }
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct Holiday {
    #[serde(default)]
    pub name: String,
    /// MM-DD
    #[serde(default)]
    pub start: String,
    /// MM-DD, may be earlier than start (wraps the new year)
    #[serde(default)]
    pub end: String,
    #[serde(default, deserialize_with = "null_default")]
    pub ids: Vec<i64>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct Seed {
    #[serde(default, deserialize_with = "null_default")]
    pub tags: HashMap<String, Vec<String>>,
    #[serde(default, deserialize_with = "null_default")]
    pub holidays: Vec<Holiday>,
}

/// One row as served: its id (stable, used in links), its name and the day's lineup.
#[derive(Debug, Clone, Default)]
pub struct Row {
    pub id: String,
    pub name: String,
    pub movies: Vec<Movie>,
}

/// What the catalog knows, behind one lock.
#[derive(Default)]
pub struct State {
    pub seed: Seed,
    pub movies: HashMap<i64, Movie>,
    pub corrections: HashMap<i64, Vec<String>>,
    corr_mod: Option<SystemTime>,
    corr_checked: Option<DateTime<Local>>,
    /// Stream ids (tt... or tmdb:<id>) the stream check found nothing for.
    no_streams: HashSet<String>,
    ns_mod: Option<SystemTime>,
    ns_checked: Option<DateTime<Local>>,
    /// Row id -> movie id -> last day on the row's first screen (string keys: Go's sorted map keys).
    shown: BTreeMap<String, BTreeMap<String, String>>,
    pub lineup_day: String,
    lineups: Option<HashMap<String, Vec<i64>>>,
    pub last_refresh: GoTime,
    pub last_sources: GoTime,
}

pub struct Catalog {
    pub dir: PathBuf,
    pub key: String,
    /// TMDB's API address; a test points it at its own server.
    pub tmdb: String,
    /// sources.rs's addresses and the pause between Wikidata queries.
    pub imdb_ratings: String,
    pub wikidata: String,
    pub wikidata_pause: Duration,
    /// Between TMDB requests.
    pub pause: Duration,
    pub version: String,
    http: reqwest::Client,
    /// A test's clock; None = the real one.
    at: Mutex<Option<DateTime<Local>>>,
    /// One refresh at a time.
    refresh: tokio::sync::Mutex<()>,
    pub state: Mutex<State>,
    shows: Mutex<shows::Shows>,
    pages: pages::Pages,
    pub(crate) records: Mutex<record::Files>,
}

const SEED_JSON: &str = include_str!("../../catalogdata/seed.json");

impl Catalog {
    pub fn new(key: &str, dir: &Path, version: &str) -> Catalog {
        let seed: Seed = serde_json::from_str(SEED_JSON).expect("catalogdata/seed.json"); // a test catches it
        let c = Catalog {
            dir: dir.to_path_buf(),
            key: key.trim().to_string(),
            tmdb: "https://api.themoviedb.org/3".into(),
            imdb_ratings: "https://datasets.imdbws.com/title.ratings.tsv.gz".into(),
            wikidata: "https://query.wikidata.org/sparql".into(),
            wikidata_pause: sources::WIKIDATA_PAUSE,
            pause: Duration::from_millis(30),
            version: version.to_string(),
            http: reqwest::Client::builder().timeout(Duration::from_secs(30)).build().expect("http client"),
            at: Mutex::new(None),
            refresh: tokio::sync::Mutex::new(()),
            state: Mutex::new(State { seed, ..Default::default() }),
            shows: Mutex::default(),
            pages: Mutex::default(),
            records: Mutex::new(record::Files::default()),
        };
        c.load();
        c.load_shows();
        c
    }

    pub fn on(&self) -> bool {
        !self.key.is_empty()
    }

    pub fn now(&self) -> DateTime<Local> {
        self.at.lock().unwrap().unwrap_or_else(Local::now)
    }

    /// Sets the clock (tests).
    pub fn set_now(&self, t: DateTime<Local>) {
        *self.at.lock().unwrap() = Some(t);
    }

    fn load(&self) {
        let mut st = self.state.lock().unwrap();
        if let Some(list) = read_catalog_json::<Vec<Movie>>(&self.dir.join("movies.json")) {
            for m in list {
                st.movies.insert(m.id, m);
            }
        }
        if let Some(shown) = read_catalog_json(&self.dir.join("shown.json")) {
            st.shown = shown;
        }
        #[derive(Deserialize)]
        struct Meta {
            #[serde(default, rename = "LastRefresh")]
            last_refresh: GoTime,
            #[serde(default, rename = "LastSources")]
            last_sources: GoTime,
        }
        if let Some(m) = read_catalog_json::<Meta>(&self.dir.join("state.json")) {
            st.last_refresh = m.last_refresh;
            st.last_sources = m.last_sources;
        }
        st.load_corrections(&self.dir, self.now(), true);
    }

    /// Every row there can be, in the order they're shown (holiday rows empty outside their dates).
    pub fn row_names(&self) -> Vec<Row> {
        self.state.lock().unwrap().row_names()
    }

    /// Today's rows with movies, in order (empty ones left out).
    pub fn rows(&self) -> Vec<Row> {
        let now = self.now();
        let mut st = self.state.lock().unwrap();
        st.lineups(&self.dir, now);
        let mut out = Vec::new();
        for mut r in st.row_names() {
            let ids = st.lineups.as_ref().and_then(|l| l.get(&r.id)).cloned().unwrap_or_default();
            if ids.is_empty() {
                continue;
            }
            r.movies = st.movies_of(&ids);
            out.push(r);
        }
        out
    }

    /// One row's lineup by its id; None if there's no such row.
    pub fn row(&self, id: &str) -> Option<Row> {
        let now = self.now();
        let mut st = self.state.lock().unwrap();
        st.lineups(&self.dir, now);
        let mut r = st.row_names().into_iter().find(|r| r.id == id)?;
        let ids = st.lineups.as_ref().and_then(|l| l.get(id)).cloned().unwrap_or_default();
        r.movies = st.movies_of(&ids);
        Some(r)
    }

    pub fn movie(&self, id: i64) -> Option<Movie> {
        let st = self.state.lock().unwrap();
        let mut m = st.movies.get(&id)?.clone();
        m.tags = st.tags_for(&m);
        Some(m)
    }

    // --- Refreshing from TMDB ---

    /// Refreshes on the first start and then every day after REFRESH_HOUR (local time).
    pub async fn keep_fresh(self: Arc<Self>) {
        loop {
            let now = self.now();
            let (last, sources) = {
                let st = self.state.lock().unwrap();
                (st.last_refresh, st.last_sources)
            };
            let today = now.format("%Y-%m-%d").to_string();
            let due = |t: GoTime| {
                t.is_zero() || (today != t.0.format("%Y-%m-%d").to_string() && now.hour() >= REFRESH_HOUR)
            };
            if due(last) {
                self.refresh_now().await;
            }
            if due(sources) {
                self.refresh_sources().await;
            }
            tokio::time::sleep(Duration::from_secs(15 * 60)).await;
        }
    }

    /// Pulls the lists, adds and updates movies, fetches missing details and saves.
    pub async fn refresh_now(&self) {
        let _one = self.refresh.lock().await;
        let start = self.now();
        let stamp = GoTime(start.fixed_offset());
        let today = start.format("%Y-%m-%d").to_string();
        let since = (start.date_naive() - Days::new(NEW_DAYS)).format("%Y-%m-%d").to_string();
        let mut lists: Vec<Vec<(&str, String)>> = Vec::new();
        for (g, _) in GENRES {
            let min_votes = if g == 99 || g == 10770 { "40" } else { "200" };
            for page in 1..=3 {
                lists.push(vec![
                    ("with_genres", g.to_string()),
                    ("vote_count.gte", min_votes.into()),
                    ("sort_by", "popularity.desc".into()),
                    ("page", page.to_string()),
                ]);
            }
        }
        for page in 1..=3 {
            lists.push(vec![
                ("primary_release_date.gte", since.clone()),
                ("primary_release_date.lte", today.clone()),
                ("vote_count.gte", "20".into()),
                ("sort_by", "popularity.desc".into()),
                ("page", page.to_string()),
            ]);
            lists.push(vec![
                ("vote_count.gte", "3000".into()),
                ("sort_by", "vote_average.desc".into()),
                ("page", page.to_string()),
            ]);
        }
        #[derive(Deserialize)]
        struct Page {
            #[serde(default, deserialize_with = "null_default")]
            results: Vec<ListMovie>,
        }
        let mut found: HashMap<i64, ListMovie> = HashMap::new();
        let mut failed = 0;
        for mut q in lists {
            q.push(("include_adult", "false".into()));
            q.push(("with_original_language", "en".into()));
            q.push(("language", "en-US".into()));
            match self.get::<Page>("/discover/movie", q).await {
                Err(e) => {
                    failed += 1;
                    if failed == 1 {
                        crate::event!("catalog_tmdb_failed", "error" => e);
                    }
                    if failed >= 5 && found.is_empty() {
                        crate::event!("catalog_refresh_stopped", "reason" => "TMDB isn't answering; tried again tomorrow (or on a restart)");
                        self.mark_refreshed(stamp);
                        return;
                    }
                }
                Ok(p) => {
                    for m in p.results {
                        found.insert(m.id, m);
                    }
                }
            }
        }
        let mut added = 0;
        let mut need = Vec::new();
        {
            let mut st = self.state.lock().unwrap();
            let st = &mut *st;
            for (id, lm) in &found {
                let m = st.movies.entry(*id).or_insert_with(|| {
                    added += 1;
                    Movie::new(*id, stamp)
                });
                lm.apply_to(m);
            }
            // The hand-sorted, holiday and corrected movies are always in the catalog.
            let mut always: Vec<i64> = st.seed.tags.keys().filter_map(|k| k.parse().ok()).collect();
            for h in &st.seed.holidays {
                always.extend(&h.ids);
            }
            always.extend(st.corrections.keys());
            for id in always {
                st.movies.entry(id).or_insert_with(|| {
                    added += 1;
                    Movie::new(id, stamp)
                });
            }
            for (id, m) in &st.movies {
                if m.detailed.is_zero() || stamp.0 - m.detailed.0 > chrono::Duration::days(DETAILS_DAYS) {
                    need.push(*id);
                }
            }
        }
        need.sort();
        let (mut detailed, mut missing) = (0, 0);
        for (i, id) in need.iter().enumerate() {
            let q = vec![("append_to_response", "external_ids".to_string()), ("language", "en-US".to_string())];
            let r = self.get::<Details>(&format!("/movie/{id}"), q).await;
            {
                let mut st = self.state.lock().unwrap();
                match r {
                    Err(e) => {
                        if e.contains("404") {
                            st.movies.remove(id); // gone from TMDB
                            missing += 1;
                        }
                    }
                    Ok(d) => {
                        if let Some(m) = st.movies.get_mut(id) {
                            d.apply_to(m);
                            m.detailed = stamp;
                            detailed += 1;
                        }
                    }
                }
            }
            if i > 0 && i % 500 == 0 {
                self.save(); // a long first run keeps what it has so far
            }
        }
        let total = {
            let mut st = self.state.lock().unwrap();
            st.lineup_day.clear(); // new movies: the lineups are worked out again
            st.movies.len()
        };
        self.mark_refreshed(stamp);
        self.save();
        crate::event!("catalog_refreshed", "movies" => total, "new" => added, "details" => detailed,
            "gone" => missing, "list_errors" => failed, "took" => round_secs(self.now() - start));
    }

    fn mark_refreshed(&self, t: GoTime) {
        self.state.lock().unwrap().last_refresh = t;
        self.write_state();
    }

    pub(crate) fn write_state(&self) {
        let state = {
            let st = self.state.lock().unwrap();
            BTreeMap::from([("LastRefresh", st.last_refresh), ("LastSources", st.last_sources)])
        };
        if let Err(e) = write_catalog_json(&self.dir.join("state.json"), &state) {
            crate::event!("catalog_save_failed", "file" => "state.json", "error" => e.to_string());
        }
    }

    pub(crate) fn save(&self) {
        let mut list: Vec<Movie> = self.state.lock().unwrap().movies.values().cloned().collect();
        list.sort_by_key(|m| m.id);
        if let Err(e) = write_catalog_json(&self.dir.join("movies.json"), &list) {
            crate::event!("catalog_save_failed", "file" => "movies.json", "error" => e.to_string());
        }
    }

    /// Calls TMDB with the key: a long one (a read access token) as a bearer token, a short one as api_key.
    async fn get<T: DeserializeOwned>(&self, path: &str, mut q: Vec<(&str, String)>) -> Result<T, String> {
        tokio::time::sleep(self.pause).await;
        let bearer = self.key.len() > 40;
        if !bearer {
            q.push(("api_key", self.key.clone()));
        }
        let url = format!("{}{path}", self.tmdb);
        let mut attempt = 0;
        loop {
            let mut req = self.http.get(&url).query(&q).header("Accept", "application/json");
            if bearer {
                req = req.bearer_auth(&self.key);
            }
            let resp = req.send().await.map_err(|e| format!("TMDB {path}: {}", self.redact(&e.to_string())))?;
            let status = resp.status();
            if status == reqwest::StatusCode::TOO_MANY_REQUESTS && attempt < 3 {
                attempt += 1;
                tokio::time::sleep(Duration::from_secs(2 * attempt)).await;
                continue;
            }
            if status != reqwest::StatusCode::OK {
                let body = resp.bytes().await.unwrap_or_default();
                let body = String::from_utf8_lossy(&body[..body.len().min(300)]).trim().to_string();
                return Err(format!("TMDB {path}: {} {}", status.as_u16(), self.redact(&body)));
            }
            let body = resp.bytes().await.map_err(|e| format!("TMDB {path}: {}", self.redact(&e.to_string())))?;
            return serde_json::from_slice(&body).map_err(|e| e.to_string());
        }
    }

    fn redact(&self, s: &str) -> String {
        if self.key.is_empty() { s.to_string() } else { s.replace(&self.key, "[key]") }
    }
}

/// A duration rounded to whole seconds (Go's Round(time.Second)).
pub(crate) fn round_secs(d: chrono::TimeDelta) -> Duration {
    Duration::from_secs(((d.num_milliseconds().max(0) + 500) / 1000) as u64)
}

impl State {
    /// Reads corrections.json again if it changed (looked at once a minute at most).
    pub fn load_corrections(&mut self, dir: &Path, now: DateTime<Local>, force: bool) {
        if !force && self.corr_checked.is_some_and(|t| now - t < chrono::Duration::minutes(1)) {
            return;
        }
        self.corr_checked = Some(now);
        let path = dir.join("corrections.json");
        let Ok(meta) = std::fs::metadata(&path) else {
            if !self.corrections.is_empty() {
                self.corrections.clear();
                self.lineup_day.clear();
            }
            return;
        };
        let modified = meta.modified().ok();
        if !force && modified == self.corr_mod {
            return;
        }
        self.corr_mod = modified;
        let Some(raw) = read_catalog_json::<HashMap<String, Vec<String>>>(&path) else { return };
        let corr: HashMap<i64, Vec<String>> =
            raw.into_iter().filter_map(|(k, tags)| k.trim().parse().ok().map(|id| (id, tags))).collect();
        crate::event!("catalog_corrections", "movies" => corr.len());
        self.corrections = corr;
        self.lineup_day.clear(); // the lineups are worked out again with them
    }

    /// Reads streams.json again if it changed (looked at once a minute at most).
    pub fn load_no_streams(&mut self, dir: &Path, now: DateTime<Local>, force: bool) {
        if !force && self.ns_checked.is_some_and(|t| now - t < chrono::Duration::minutes(1)) {
            return;
        }
        self.ns_checked = Some(now);
        let path = dir.join("streams.json");
        let Ok(meta) = std::fs::metadata(&path) else {
            if !self.no_streams.is_empty() {
                self.no_streams.clear();
                self.lineup_day.clear();
            }
            return;
        };
        let modified = meta.modified().ok();
        if !force && modified == self.ns_mod {
            return;
        }
        self.ns_mod = modified;
        #[derive(Deserialize)]
        struct Entry {
            #[serde(default, deserialize_with = "null_default")]
            id: String,
            #[serde(default)]
            streams: Option<i64>,
            #[serde(default)]
            error: Option<String>,
            #[serde(default, deserialize_with = "null_default")]
            checked: String,
        }
        let Some(raw) = read_catalog_json::<Vec<Entry>>(&path) else { return };
        let none: HashSet<String> = raw
            .iter()
            .filter(|e| !e.checked.is_empty() && e.streams == Some(0) && e.error.as_deref().unwrap_or("").is_empty())
            .map(|e| e.id.clone())
            .collect();
        crate::event!("catalog_no_streams", "movies" => none.len(), "checked" => raw.len());
        self.no_streams = none;
        self.lineup_day.clear();
    }

    /// The corrections if the movie has any; otherwise the hand sorting's tags plus the tags of TMDB's
    /// genres, the sources' tags, and the holidays whose list holds it.
    pub fn tags_for(&self, m: &Movie) -> Vec<String> {
        if let Some(t) = self.corrections.get(&m.id) {
            return t.clone();
        }
        let mut tags: Vec<String> = Vec::new();
        let mut add = |t: &str| {
            if !t.is_empty() && !tags.iter().any(|x| x == t) {
                tags.push(t.to_string());
            }
        };
        let mut animation_seeded = false;
        if let Some(seeded) = self.seed.tags.get(&m.id.to_string()) {
            for t in seeded {
                add(t);
                animation_seeded |= t.starts_with("Animation");
            }
        }
        let family = m.genre_ids.contains(&10751);
        for &g in &m.genre_ids {
            let mut t = genre_tag(g);
            if g == 16 {
                if animation_seeded {
                    continue;
                }
                if family {
                    t = "Animation (Kids)";
                }
            }
            add(t);
        }
        for t in sources::source_tags(m) {
            add(t);
        }
        for h in &self.seed.holidays {
            for id in &h.ids {
                if *id == m.id {
                    add(&h.name);
                }
            }
        }
        tags
    }

    /// The holiday whose dates hold today; when two do (Summer holds July 4th), the shorter.
    pub fn holiday_today(&self, now: DateTime<Local>) -> Option<&Holiday> {
        let day = now.format("%m-%d").to_string();
        let mut best = None;
        let mut best_len = 400;
        for h in &self.seed.holidays {
            if let Some(n) = holiday_span(&h.start, &h.end, &day)
                && n < best_len
            {
                best = Some(h);
                best_len = n;
            }
        }
        best
    }

    fn row_names(&self) -> Vec<Row> {
        let mut rows: Vec<Row> = self
            .seed
            .holidays
            .iter()
            .map(|h| Row { id: format!("holiday-{}", slug(&h.name)), name: h.name.clone(), movies: vec![] })
            .collect();
        rows.push(Row { id: "new".into(), name: "New Releases".into(), movies: vec![] });
        let holidays: HashSet<&str> = self.seed.holidays.iter().map(|h| h.name.as_str()).collect();
        let mut count: HashMap<String, usize> = HashMap::new();
        for m in self.movies.values() {
            for t in self.tags_for(m) {
                *count.entry(t).or_default() += 1;
            }
        }
        let mut tags: Vec<(&String, &usize)> = count
            .iter()
            .filter(|(t, n)| **n >= MIN_ROW && !holidays.contains(t.as_str()) && !NO_ROW.contains(&t.as_str()))
            .collect();
        tags.sort_by(|a, b| b.1.cmp(a.1).then_with(|| a.0.cmp(b.0)));
        for (t, _) in tags {
            rows.push(Row { id: format!("tag-{}", slug(t)), name: t.clone(), movies: vec![] });
        }
        rows
    }

    fn movies_of(&self, ids: &[i64]) -> Vec<Movie> {
        ids.iter()
            .filter_map(|id| self.movies.get(id))
            .map(|m| {
                let mut m = m.clone();
                m.tags = self.tags_for(&m);
                m
            })
            .collect()
    }

    /// Works out the day's order of every row once a day (or after corrections or a refresh).
    fn lineups(&mut self, dir: &Path, now: DateTime<Local>) {
        self.load_corrections(dir, now, false);
        self.load_no_streams(dir, now, false);
        let day = now.format("%Y-%m-%d").to_string();
        if self.lineup_day == day && self.lineups.is_some() {
            return;
        }
        let now_utc = now.with_timezone(&Utc);
        let holiday = self.holiday_today(now).map(|h| h.name.clone());
        let new_since = (now.date_naive() - Days::new(NEW_DAYS)).format("%Y-%m-%d").to_string();
        let mut members: HashMap<String, Vec<i64>> = HashMap::new();
        for m in self.movies.values() {
            if m.released.is_empty() || m.released > day {
                continue; // not out yet
            }
            if self.no_streams.contains(&m.stream_id()) {
                continue; // nothing to play
            }
            for t in self.tags_for(m) {
                let s = slug(&t);
                members.entry(format!("tag-{s}")).or_default().push(m.id);
                if holiday.as_deref() == Some(t.as_str()) {
                    members.entry(format!("holiday-{s}")).or_default().push(m.id);
                }
            }
            if m.released >= new_since {
                members.entry("new".into()).or_default().push(m.id);
            }
        }
        let push_down = chrono::Duration::days(SHOWN_DAYS);
        let mut lineups = HashMap::new();
        for (id, mut list) in members {
            let shown = self.shown.entry(id.clone()).or_default();
            let mut score: HashMap<i64, f64> = HashMap::new();
            for mid in &list {
                let m = &self.movies[mid];
                let (r, v) = m.best_rating();
                let mut s = r / 10.0 * (v as f64 + 10.0).log10();
                if id == "new" {
                    s = (m.popularity + 1.0).log10();
                } else if m.released >= new_since {
                    s += 0.3;
                }
                if let Some(last) = shown.get(&m.id.to_string())
                    && *last != day
                    && let Some(t) = parse_day(last)
                    && now_utc - t < push_down
                {
                    s *= 0.5;
                }
                s += 0.8 * daily_jitter(&day, &id, m.id);
                score.insert(m.id, s);
            }
            list.sort_by(|a, b| score[b].partial_cmp(&score[a]).unwrap_or(std::cmp::Ordering::Equal).then(a.cmp(b)));
            for mid in list.iter().take(FIRST_SCREEN) {
                let key = mid.to_string();
                let prev = shown.get(&key).cloned().unwrap_or_default();
                if (prev.is_empty() || prev < day) && (prev.is_empty() || now_utc - must_day(&prev) >= push_down) {
                    shown.insert(key, day.clone());
                }
            }
            lineups.insert(id, list);
        }
        // Forget first-screen days older than the push-down window.
        for shown in self.shown.values_mut() {
            shown.retain(|_, d| now_utc - must_day(d) <= push_down * 2);
        }
        self.lineups = Some(lineups);
        self.lineup_day = day;
        if let Err(e) = write_catalog_json(&dir.join("shown.json"), &self.shown) {
            crate::event!("catalog_save_failed", "file" => "shown.json", "error" => e.to_string());
        }
    }
}

fn parse_day(d: &str) -> Option<DateTime<Utc>> {
    NaiveDate::parse_from_str(d, "%Y-%m-%d").ok().map(|d| d.and_hms_opt(0, 0, 0).unwrap().and_utc())
}

/// A day as a time (a bad one is the zero time, as Go's time.Parse leaves it).
fn must_day(d: &str) -> DateTime<Utc> {
    parse_day(d).unwrap_or_else(|| GoTime::zero().utc())
}

/// Whether day (MM-DD) is within start..end (which may wrap the new year), and how many days the
/// range is; None when it isn't.
pub fn holiday_span(start: &str, end: &str, day: &str) -> Option<i64> {
    let (n, inside) = holiday_span_len(start, end, day)?;
    inside.then_some(n)
}

pub fn holiday_span_len(start: &str, end: &str, day: &str) -> Option<(i64, bool)> {
    // In a year that isn't a leap year.
    let s = NaiveDate::parse_from_str(&format!("2001-{start}"), "%Y-%m-%d").ok()?;
    let e = NaiveDate::parse_from_str(&format!("2001-{end}"), "%Y-%m-%d").ok()?;
    let mut n = (e - s).num_days() + 1;
    if end < start {
        n += 365;
        return Some((n, day >= start || day <= end));
    }
    Some((n, day >= start && day <= end))
}

pub fn slug(s: &str) -> String {
    let mut b = String::new();
    let mut dash = false;
    for r in s.to_lowercase().chars() {
        if r.is_ascii_lowercase() || r.is_ascii_digit() {
            b.push(r);
            dash = false;
        } else if !dash && !b.is_empty() {
            b.push('-');
            dash = true;
        }
    }
    b.strip_suffix('-').map(str::to_string).unwrap_or(b)
}

/// A number in [0,1) that's the same all day for a movie in a row, different tomorrow (FNV-1a 64).
pub fn daily_jitter(day: &str, row: &str, id: i64) -> f64 {
    let mut h: u64 = 0xcbf29ce484222325;
    for b in format!("{day}|{row}|{id}").bytes() {
        h ^= b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    (h % 1_000_000) as f64 / 1_000_000.0
}

/// Reads one of the catalog's JSON files (Windows PowerShell writes a BOM first).
pub fn read_catalog_json<T: DeserializeOwned>(path: &Path) -> Option<T> {
    let data = std::fs::read(path).ok()?;
    let data = data.strip_prefix(b"\xef\xbb\xbf").unwrap_or(&data);
    match serde_json::from_slice(data) {
        Ok(v) => Some(v),
        Err(e) => {
            let name = path.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
            crate::event!("catalog_file_bad", "file" => name, "error" => e.to_string());
            None
        }
    }
}

/// Writes one of the catalog's files whole, indented with one space as the Go hub wrote them.
pub fn write_catalog_json<T: Serialize + ?Sized>(path: &Path, v: &T) -> std::io::Result<()> {
    let data = go_bytes(v, b" ").map_err(std::io::Error::other)?;
    write_atomic(path, &data, 0o644)
}

#[derive(Debug, Clone, Default, Deserialize)]
struct ListMovie {
    #[serde(default, deserialize_with = "null_default")]
    id: i64,
    #[serde(default, deserialize_with = "null_default")]
    title: String,
    #[serde(default, rename = "release_date", deserialize_with = "null_default")]
    released: String,
    #[serde(default, deserialize_with = "null_default")]
    overview: String,
    #[serde(default, rename = "poster_path", deserialize_with = "null_default")]
    poster: String,
    #[serde(default, rename = "backdrop_path", deserialize_with = "null_default")]
    backdrop: String,
    #[serde(default, rename = "vote_average", deserialize_with = "null_default")]
    rating: f64,
    #[serde(default, rename = "vote_count", deserialize_with = "null_default")]
    votes: i64,
    #[serde(default, deserialize_with = "null_default")]
    popularity: f64,
    #[serde(default, rename = "genre_ids", deserialize_with = "null_default")]
    genre_ids: Vec<i64>,
}

impl ListMovie {
    fn apply_to(&self, m: &mut Movie) {
        m.title = self.title.clone();
        m.released = self.released.clone();
        m.overview = self.overview.clone();
        m.poster = self.poster.clone();
        m.backdrop = self.backdrop.clone();
        m.rating = self.rating;
        m.votes = self.votes;
        m.popularity = self.popularity;
        if !self.genre_ids.is_empty() {
            m.genre_ids = self.genre_ids.clone();
        }
    }
}

#[derive(Debug, Default, Deserialize)]
struct GenreRef {
    #[serde(default, deserialize_with = "null_default")]
    id: i64,
}

#[derive(Debug, Default, Deserialize)]
struct ExternalIds {
    #[serde(default, rename = "imdb_id", deserialize_with = "null_default")]
    imdb: String,
}

#[derive(Debug, Default, Deserialize)]
struct Details {
    #[serde(default, deserialize_with = "null_default")]
    title: String,
    #[serde(default, rename = "release_date", deserialize_with = "null_default")]
    released: String,
    #[serde(default, deserialize_with = "null_default")]
    overview: String,
    #[serde(default, rename = "poster_path", deserialize_with = "null_default")]
    poster: String,
    #[serde(default, rename = "backdrop_path", deserialize_with = "null_default")]
    backdrop: String,
    #[serde(default, rename = "vote_average", deserialize_with = "null_default")]
    rating: f64,
    #[serde(default, rename = "vote_count", deserialize_with = "null_default")]
    votes: i64,
    #[serde(default, deserialize_with = "null_default")]
    popularity: f64,
    #[serde(default, deserialize_with = "null_default")]
    runtime: i64,
    #[serde(default, deserialize_with = "null_default")]
    genres: Vec<GenreRef>,
    #[serde(default, rename = "imdb_id", deserialize_with = "null_default")]
    imdb: String,
    #[serde(default, deserialize_with = "null_default")]
    external_ids: ExternalIds,
}

impl Details {
    fn apply_to(&self, m: &mut Movie) {
        ListMovie {
            id: m.id,
            title: self.title.clone(),
            released: self.released.clone(),
            overview: self.overview.clone(),
            poster: self.poster.clone(),
            backdrop: self.backdrop.clone(),
            rating: self.rating,
            votes: self.votes,
            popularity: self.popularity,
            genre_ids: self.genres.iter().map(|g| g.id).collect(),
        }
        .apply_to(m);
        m.runtime = self.runtime;
        if !self.external_ids.imdb.is_empty() {
            m.imdb = self.external_ids.imdb.clone();
        } else if !self.imdb.is_empty() {
            m.imdb = self.imdb.clone();
        }
    }
}

// --- Checking it at home ---

/// GET /catalog/rows: today's rows with their first 20 movies, for checking the catalog at home.
pub async fn serve_rows(Ax(app): Ax<crate::App>, req: Request) -> Response {
    if !conn_of(&req).from_home() {
        return crate::hub::not_found();
    }
    #[derive(Serialize)]
    struct MovieOut {
        id: i64,
        title: String,
        year: i64,
        #[serde(serialize_with = "crate::hub::null_if_empty")]
        tags: Vec<String>,
        #[serde(rename = "imdbRating", skip_serializing_if = "is_zero_f")]
        imdb_rating: f64,
        #[serde(rename = "oscarWins", skip_serializing_if = "is_zero_i")]
        oscar_wins: i64,
        #[serde(skip_serializing_if = "String::is_empty")]
        series: String,
    }
    #[derive(Serialize)]
    struct RowOut {
        id: String,
        name: String,
        count: usize,
        movies: Option<Vec<MovieOut>>,
    }
    #[derive(Serialize)]
    struct Out {
        on: bool,
        movies: usize,
        #[serde(rename = "lastRefresh")]
        last_refresh: GoTime,
        #[serde(rename = "lastSources")]
        last_sources: GoTime,
        rows: Option<Vec<RowOut>>,
    }
    let c = &app.catalog;
    let (total, last_refresh, last_sources) = {
        let st = c.state.lock().unwrap();
        (st.movies.len(), st.last_refresh, st.last_sources)
    };
    let mut rows = Vec::new();
    for row in c.rows() {
        let movies: Vec<MovieOut> = row
            .movies
            .iter()
            .take(FIRST_SCREEN)
            .map(|m| MovieOut {
                id: m.id,
                title: m.title.clone(),
                year: m.year(),
                tags: m.tags.clone(),
                imdb_rating: m.imdb_rating,
                oscar_wins: m.oscar_wins,
                series: m.series.clone(),
            })
            .collect();
        rows.push(RowOut {
            id: row.id,
            name: row.name,
            count: row.movies.len(),
            movies: (!movies.is_empty()).then_some(movies),
        });
    }
    let out = Out {
        on: c.on(),
        movies: total,
        last_refresh,
        last_sources,
        rows: (!rows.is_empty()).then_some(rows),
    };
    let mut r = crate::hub::json_indented(&out, b" ");
    r.headers_mut().insert(axum::http::header::CACHE_CONTROL, axum::http::HeaderValue::from_static("no-store"));
    r
}

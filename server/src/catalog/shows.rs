//! The catalog's shows: rows of TV shows from TMDB, for the TV app's On Demand section (ondemand.rs).
//! Fetched once a day into catalog/shows.json. Simpler than the movies: no tags, corrections or outside
//! ratings, just TMDB's own lists; a row that couldn't be fetched keeps yesterday's.

use std::collections::HashMap;
use std::sync::Arc;
use std::time::Duration;

use chrono::{Days, Timelike};
use serde::{Deserialize, Serialize};

use super::{Catalog, REFRESH_HOUR, daily_jitter, read_catalog_json, write_catalog_json};
use crate::hub::{GoTime, null_default};

/// Pages of 20 per row.
const PAGES: u32 = 3;
/// "On now": a new episode within this many days.
const ON_NOW_DAYS: u64 = 30;
/// How far a show in a genre row moves from its popularity place, from day to day.
const SHUFFLE: f64 = 20.0;
/// News, soaps and talk shows: nothing anyone looks for here, and they'd fill "On Now" and Comedy.
const LEFT_OUT: &str = "10763|10766|10767";

/// TMDB's TV genres that get a row.
const GENRES: [(i64, &str); 13] = [
    (35, "Comedy"),
    (18, "Drama"),
    (80, "Crime"),
    (10759, "Action & Adventure"),
    (10765, "Sci-Fi & Fantasy"),
    (9648, "Mystery"),
    (16, "Animation"),
    (99, "Documentary"),
    (10764, "Reality"),
    (10751, "Family"),
    (10762, "Kids"),
    (10768, "War & Politics"),
    (37, "Western"),
];

pub fn genre_name(id: i64) -> &'static str {
    GENRES.iter().find(|(g, _)| *g == id).map(|(_, n)| *n).unwrap_or("")
}

/// A show as TMDB's lists give it.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Show {
    pub id: i64,
    #[serde(default, deserialize_with = "null_default")]
    pub name: String,
    /// YYYY-MM-DD
    #[serde(default, rename = "first_air_date", deserialize_with = "null_default")]
    pub first_aired: String,
    #[serde(default, deserialize_with = "null_default")]
    pub overview: String,
    /// TMDB image paths
    #[serde(default, rename = "poster_path", deserialize_with = "null_default")]
    pub poster: String,
    #[serde(default, rename = "backdrop_path", deserialize_with = "null_default")]
    pub backdrop: String,
    #[serde(default, rename = "vote_average", deserialize_with = "null_default")]
    pub rating: f64,
    #[serde(default, rename = "genre_ids", deserialize_with = "null_default")]
    pub genre_ids: Vec<i64>,
}

/// One row: its id (stable, used in links), its name and its shows' ids in TMDB's order.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct Row {
    id: String,
    name: String,
    shows: Vec<i64>,
}

/// shows.json.
#[derive(Debug, Default, Serialize, Deserialize)]
struct Known {
    refreshed: GoTime,
    rows: Vec<Row>,
    shows: Vec<Show>,
}

/// The shows' part of the catalog.
#[derive(Default)]
pub struct Shows {
    refreshed: GoTime,
    rows: Vec<Row>,
    shows: HashMap<i64, Show>,
}

impl Catalog {
    fn shows_file(&self) -> std::path::PathBuf {
        self.dir.join("shows.json")
    }

    pub(super) fn load_shows(&self) {
        if let Some(k) = read_catalog_json::<Known>(&self.shows_file()) {
            let mut s = self.shows.lock().unwrap();
            s.refreshed = k.refreshed;
            s.rows = k.rows;
            s.shows = k.shows.into_iter().map(|x| (x.id, x)).collect();
        }
    }

    /// The show rows in the order they're shown: (id, name).
    pub fn show_rows(&self) -> Vec<(String, String)> {
        self.shows.lock().unwrap().rows.iter().map(|r| (r.id.clone(), r.name.clone())).collect()
    }

    /// One row's shows; None if there's no such row. Genre rows are a little shuffled each day.
    pub fn show_row(&self, id: &str) -> Option<Vec<Show>> {
        let day = self.now().format("%Y-%m-%d").to_string();
        let s = self.shows.lock().unwrap();
        let row = s.rows.iter().find(|r| r.id == id)?;
        let mut ids: Vec<(f64, i64)> = row.shows.iter().enumerate().map(|(i, id)| (i as f64, *id)).collect();
        if id.starts_with("shows-genre-") {
            for (at, show) in &mut ids {
                *at += SHUFFLE * daily_jitter(&day, id, *show);
            }
            ids.sort_by(|a, b| a.0.total_cmp(&b.0));
        }
        Some(ids.iter().filter_map(|(_, id)| s.shows.get(id).cloned()).collect())
    }

    /// Fetches the shows on the first start and then every day after REFRESH_HOUR (local time).
    pub async fn keep_shows_fresh(self: Arc<Self>) {
        loop {
            let now = self.now();
            let last = self.shows.lock().unwrap().refreshed;
            let today = now.format("%Y-%m-%d").to_string();
            let new_day = last.0.format("%Y-%m-%d").to_string() != today && now.hour() >= REFRESH_HOUR;
            // Not marked as done when TMDB doesn't answer, so it's tried again in an hour.
            let done = !(last.is_zero() || new_day) || self.refresh_shows().await;
            tokio::time::sleep(Duration::from_secs(if done { 15 * 60 } else { 60 * 60 })).await;
        }
    }

    /// Fetches every row and saves. False if TMDB answered none of it.
    async fn refresh_shows(&self) -> bool {
        #[derive(Deserialize)]
        struct Page {
            #[serde(default, deserialize_with = "null_default")]
            results: Vec<Show>,
        }
        let start = self.now();
        let since = (start.date_naive() - Days::new(ON_NOW_DAYS)).format("%Y-%m-%d").to_string();
        let today = start.format("%Y-%m-%d").to_string();
        let by_popularity = ("sort_by", "popularity.desc".to_string());
        let mut wanted: Vec<(String, String, Vec<(&str, String)>)> = vec![
            (
                "shows-popular".into(),
                "Popular Shows".into(),
                vec![by_popularity.clone(), ("vote_count.gte", "200".into()), ("without_genres", LEFT_OUT.into())],
            ),
            (
                "shows-on-now".into(),
                "On Now".into(),
                vec![
                    by_popularity.clone(),
                    ("vote_count.gte", "20".into()),
                    ("air_date.gte", since),
                    ("air_date.lte", today),
                    ("without_genres", LEFT_OUT.into()),
                ],
            ),
            (
                "shows-top-rated".into(),
                "Top Rated Shows".into(),
                vec![("sort_by", "vote_average.desc".into()), ("vote_count.gte", "1000".into())],
            ),
        ];
        for (genre, name) in GENRES {
            wanted.push((
                format!("shows-genre-{genre}"),
                name.to_string(),
                vec![
                    by_popularity.clone(),
                    ("vote_count.gte", "50".into()),
                    ("with_genres", genre.to_string()),
                    ("without_genres", LEFT_OUT.into()),
                ],
            ));
        }

        let mut rows = Vec::new();
        let mut found: HashMap<i64, Show> = HashMap::new();
        let mut failed = 0;
        for (id, name, query) in wanted {
            let mut shows: Vec<i64> = Vec::new();
            for page in 1..=PAGES {
                let mut q = query.clone();
                q.push(("page", page.to_string()));
                q.push(("include_adult", "false".into()));
                q.push(("with_original_language", "en".into()));
                q.push(("language", "en-US".into()));
                match self.get::<Page>("/discover/tv", q).await {
                    Ok(p) => {
                        for s in p.results {
                            if !shows.contains(&s.id) {
                                shows.push(s.id);
                            }
                            found.insert(s.id, s);
                        }
                    }
                    Err(e) => {
                        failed += 1;
                        if failed == 1 {
                            crate::event!("catalog_tmdb_failed", "error" => e);
                        }
                        if failed >= 5 && found.is_empty() {
                            crate::event!("catalog_shows_stopped", "reason" => "TMDB isn't answering; tried again in an hour");
                            return false;
                        }
                    }
                }
            }
            rows.push(Row { id, name, shows });
        }

        let (known, total) = {
            let mut s = self.shows.lock().unwrap();
            for r in rows.iter_mut().filter(|r| r.shows.is_empty()) {
                if let Some(old) = s.rows.iter().find(|o| o.id == r.id) {
                    r.shows = old.shows.clone();
                    for id in &r.shows {
                        if let Some(show) = s.shows.get(id) {
                            found.entry(*id).or_insert_with(|| show.clone());
                        }
                    }
                }
            }
            rows.retain(|r| !r.shows.is_empty());
            s.refreshed = GoTime(start.fixed_offset());
            s.rows = rows;
            s.shows = found;
            let mut shows: Vec<Show> = s.shows.values().cloned().collect();
            shows.sort_by_key(|x| x.id);
            (Known { refreshed: s.refreshed, rows: s.rows.clone(), shows }, s.shows.len())
        };
        if let Err(e) = write_catalog_json(&self.shows_file(), &known) {
            crate::event!("catalog_save_failed", "file" => "shows.json", "error" => e.to_string());
        }
        crate::event!("catalog_shows_refreshed", "shows" => total, "rows" => known.rows.len(), "list_errors" => failed);
        true
    }
}

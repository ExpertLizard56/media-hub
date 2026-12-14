//! Facts about the catalog's movies from outside TMDB, looked up by IMDb id once a day, after TMDB's
//! refresh (or on its own on a day the refresh already ran, e.g. after an update):
//!
//! - IMDb ratings and vote counts: IMDb's daily data file title.ratings.tsv.gz (about 9 MB, free for
//!   personal, non-commercial use), read whole each day and kept only for the catalog's movies.
//! - Wikidata (its SPARQL endpoint, WIKIDATA_BATCH movies a query, WIKIDATA_PAUSE apart): Academy Award
//!   wins and nominations, based on a book, based on actual events (genre biographical film, film based
//!   on actual events or docudrama) and the film series. Asked again after WIKIDATA_DAYS.
//!
//! They add tags (so rows) "Oscar Winners", "Based on a Book" and "Based on a True Story"; IMDb's rating
//! sorts the rows when it has more votes than TMDB's, and is the rating Stremio shows.
//! No keys are needed; a source that doesn't answer is tried again the next day and the rest carries on.

use std::collections::{HashMap, HashSet};
use std::io::{BufRead, BufReader};
use std::sync::LazyLock;
use std::time::Duration;

use regex::Regex;
use serde::Deserialize;

use super::{Catalog, Movie, round_secs};
use crate::hub::GoTime;

pub const WIKIDATA_BATCH: usize = 150;
pub const WIKIDATA_PAUSE: Duration = Duration::from_secs(2);
pub const WIKIDATA_DAYS: i64 = 30;

pub const TAG_OSCAR_WINNERS: &str = "Oscar Winners";
pub const TAG_BASED_ON_BOOK: &str = "Based on a Book";
pub const TAG_TRUE_STORY: &str = "Based on a True Story";

pub static IMDB_ID: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^tt\d{5,10}$").unwrap());

/// The tags a movie gets from the sources.
pub fn source_tags(m: &Movie) -> Vec<&'static str> {
    let mut t = Vec::new();
    if m.oscar_wins > 0 {
        t.push(TAG_OSCAR_WINNERS);
    }
    if m.based_on_book {
        t.push(TAG_BASED_ON_BOOK);
    }
    if m.true_story {
        t.push(TAG_TRUE_STORY);
    }
    t
}

/// Wikidata asks every client to name itself.
fn user_agent(version: &str) -> String {
    format!("MediaHub/{version} (home media server)")
}

#[derive(Default, Debug, Clone)]
pub struct Facts {
    pub item: String,
    pub wins: HashSet<String>,
    pub noms: HashSet<String>,
    pub book: bool,
    pub true_story: bool,
    pub series: String,
}

impl Catalog {
    /// Runs both sources and saves.
    pub async fn refresh_sources(&self) {
        let start = self.now();
        let rated = self.refresh_imdb_ratings().await;
        let (checked, found, wd_err) = self.refresh_wikidata(GoTime(start.fixed_offset())).await;
        {
            let mut st = self.state.lock().unwrap();
            st.last_sources = GoTime(start.fixed_offset());
            st.lineup_day.clear(); // ratings and tags changed: the lineups are worked out again
        }
        self.write_state();
        self.save();
        let (rated, rated_err) = match rated {
            Ok(n) => (n, None),
            Err(e) => (0, Some(e)),
        };
        crate::event!("catalog_sources", "imdb_rated" => rated, "wikidata_checked" => checked,
            "wikidata_found" => found, "took" => round_secs(self.now() - start),
            "imdb_error" => rated_err, "wikidata_error" => wd_err);
    }

    /// Reads IMDb's ratings file and sets the rating of every catalog movie in it.
    pub async fn refresh_imdb_ratings(&self) -> Result<usize, String> {
        let want: HashSet<String> = {
            let st = self.state.lock().unwrap();
            st.movies.values().filter(|m| !m.imdb.is_empty()).map(|m| m.imdb.clone()).collect()
        };
        if want.is_empty() {
            return Ok(0);
        }
        let resp = self
            .http
            .get(&self.imdb_ratings)
            .header("User-Agent", user_agent(&self.version))
            .timeout(Duration::from_secs(300))
            .send()
            .await
            .map_err(|e| e.to_string())?;
        if resp.status() != reqwest::StatusCode::OK {
            return Err(format!("IMDb ratings file: {}", resp.status().as_u16()));
        }
        let body = resp.bytes().await.map_err(|e| e.to_string())?;
        let got = tokio::task::spawn_blocking(move || -> Result<HashMap<String, (f64, i64)>, String> {
            let mut got = HashMap::new();
            let gz = flate2::read::GzDecoder::new(&body[..]);
            for line in BufReader::new(gz).lines() {
                let line = line.map_err(|e| format!("IMDb ratings file: {e}"))?;
                let f: Vec<&str> = line.split('\t').collect();
                if f.len() != 3 || !want.contains(f[0]) {
                    continue;
                }
                if let (Ok(r), Ok(v)) = (f[1].parse::<f64>(), f[2].parse::<i64>()) {
                    got.insert(f[0].to_string(), (r, v));
                }
            }
            Ok(got)
        })
        .await
        .map_err(|e| e.to_string())??;
        let mut st = self.state.lock().unwrap();
        for m in st.movies.values_mut() {
            if let Some((r, v)) = got.get(&m.imdb) {
                m.imdb_rating = *r;
                m.imdb_votes = *v;
            }
        }
        Ok(got.len())
    }

    /// Asks Wikidata about movies not asked in WIKIDATA_DAYS, a batch at a time. Returns how many were
    /// asked and how many Wikidata knew; it stops at the first failure.
    pub async fn refresh_wikidata(&self, start: GoTime) -> (usize, usize, Option<String>) {
        let mut due: Vec<String> = {
            let st = self.state.lock().unwrap();
            st.movies
                .values()
                .filter(|m| {
                    IMDB_ID.is_match(&m.imdb)
                        && (m.wikidata_checked.is_zero()
                            || start.0 - m.wikidata_checked.0 > chrono::Duration::days(WIKIDATA_DAYS))
                })
                .map(|m| m.imdb.clone())
                .collect()
        };
        due.sort();
        let (mut checked, mut found) = (0, 0);
        for (n, batch) in due.chunks(WIKIDATA_BATCH).enumerate() {
            if n > 0 {
                tokio::time::sleep(self.wikidata_pause).await;
            }
            let facts = match self.ask_wikidata(batch).await {
                Ok(f) => f,
                Err(e) => return (checked, found, Some(e)),
            };
            let mut st = self.state.lock().unwrap();
            let want: HashSet<&String> = batch.iter().collect();
            for m in st.movies.values_mut() {
                if !want.contains(&m.imdb) {
                    continue;
                }
                // Wikidata doesn't know it: nothing to add, asked again later.
                let f = facts.get(&m.imdb).cloned().unwrap_or_default();
                m.wikidata = f.item;
                m.oscar_wins = f.wins.len() as i64;
                m.oscar_noms = f.noms.len() as i64;
                m.based_on_book = f.book;
                m.true_story = f.true_story;
                m.series = f.series;
                m.wikidata_checked = start;
            }
            found += batch.iter().filter(|id| facts.contains_key(*id)).count();
            checked += batch.len();
        }
        (checked, found, None)
    }

    /// One SPARQL query for a batch of IMDb ids.
    pub async fn ask_wikidata(&self, ids: &[String]) -> Result<HashMap<String, Facts>, String> {
        let values: String = ids.iter().filter(|id| IMDB_ID.is_match(id)).map(|id| format!(" \"{id}\"")).collect();
        // Academy Award categories are instances of Q19020; film series Q24856; based on: novel, literary
        // work, book, short story, novella, written work, comic book, play; genres biographical film, film
        // based on actual events, docudrama.
        let query = format!(
            r#"SELECT ?imdb ?item ?kind ?v WHERE {{
  VALUES ?imdb {{{values} }}
  ?item wdt:P345 ?imdb .
  OPTIONAL {{
    {{ ?item wdt:P166 ?v . ?v wdt:P31 wd:Q19020 . BIND("win" AS ?kind) }}
    UNION {{ ?item wdt:P1411 ?v . ?v wdt:P31 wd:Q19020 . BIND("nom" AS ?kind) }}
    UNION {{ ?item wdt:P179 ?s . ?s wdt:P31 wd:Q24856 . ?s rdfs:label ?v . FILTER(LANG(?v) = "en") BIND("series" AS ?kind) }}
    UNION {{ ?item wdt:P144 ?v . ?v wdt:P31 ?bt .
            VALUES ?bt {{ wd:Q8261 wd:Q7725634 wd:Q571 wd:Q49084 wd:Q149537 wd:Q47461344 wd:Q1004 wd:Q25379 }}
            BIND("book" AS ?kind) }}
    UNION {{ ?item wdt:P136 ?v . VALUES ?v {{ wd:Q645928 wd:Q28146524 wd:Q622370 }} BIND("true" AS ?kind) }}
  }}
}}"#
        );
        let resp = self
            .http
            .post(&self.wikidata)
            .form(&[("query", query)])
            .header("Accept", "application/sparql-results+json")
            .header("User-Agent", user_agent(&self.version))
            .send()
            .await
            .map_err(|e| e.to_string())?;
        if resp.status() != reqwest::StatusCode::OK {
            let status = resp.status().as_u16();
            let body = resp.bytes().await.unwrap_or_default();
            let body = String::from_utf8_lossy(&body[..body.len().min(200)]).trim().to_string();
            return Err(format!("Wikidata: {status} {body}"));
        }
        #[derive(Deserialize, Default)]
        struct Value {
            #[serde(default)]
            value: String,
        }
        #[derive(Deserialize, Default)]
        struct Results {
            #[serde(default, deserialize_with = "crate::hub::null_default")]
            bindings: Vec<HashMap<String, Value>>,
        }
        #[derive(Deserialize)]
        struct Out {
            #[serde(default)]
            results: Results,
        }
        let body = resp.bytes().await.map_err(|e| format!("Wikidata: {e}"))?;
        let out: Out = serde_json::from_slice(&body).map_err(|e| format!("Wikidata: {e}"))?;
        let mut facts: HashMap<String, Facts> = HashMap::new();
        let val = |b: &HashMap<String, Value>, k: &str| b.get(k).map(|v| v.value.clone()).unwrap_or_default();
        for b in &out.results.bindings {
            let f = facts.entry(val(b, "imdb")).or_default();
            let item = val(b, "item");
            let item = item.rsplit('/').next().unwrap_or("").to_string();
            if f.item.is_empty() || item < f.item {
                f.item = item;
            }
            let v = val(b, "v");
            match val(b, "kind").as_str() {
                "win" => {
                    f.wins.insert(v);
                }
                "nom" => {
                    f.noms.insert(v);
                }
                "book" => f.book = true,
                "true" => f.true_story = true,
                "series" => {
                    if f.series.is_empty() || v < f.series {
                        f.series = v;
                    }
                }
                _ => {}
            }
        }
        Ok(facts)
    }
}

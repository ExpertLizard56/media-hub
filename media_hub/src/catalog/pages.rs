//! Titles as the TV app's On Demand section shows them (ondemand.rs), movies and shows alike: posters
//! for a row or a search, and a title's own page with its cast and a show's episodes. Rows come from the
//! catalog; searching and pages ask TMDB, so any title can be found, not only the catalog's.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use chrono::NaiveDate;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use super::shows::{Show, genre_name};
use super::{Catalog, GenreRef, ListMovie, Movie, genre_tag};
use crate::hub::{GoTime, null_default};

/// How long a title's page is kept before TMDB is asked again, and how many are.
const KEPT: Duration = Duration::from_secs(6 * 60 * 60);
const MOST_KEPT: usize = 300;
/// TMDB answers this many extra parts (seasons, cast...) with one request.
const PARTS: usize = 20;
const CAST: usize = 12;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    Movie,
    Show,
}

/// A title's id in the app: "movie:603", "show:1396", or an IMDb id ("tt0903747", from before the app
/// asked the hub). An episode adds its season and number: "show:1396:1:2".
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub enum TitleId {
    Movie(i64),
    Show(i64),
    Imdb(String),
}

impl TitleId {
    /// Reads a title's or an episode's id.
    pub fn parse(text: &str) -> Option<(TitleId, Option<(u32, u32)>)> {
        let parts: Vec<&str> = text.split(':').collect();
        let (id, rest) = match parts.as_slice() {
            ["movie", n] => (TitleId::Movie(n.parse().ok()?), &[][..]),
            ["show", n, rest @ ..] => (TitleId::Show(n.parse().ok()?), rest),
            [tt, rest @ ..] if tt.len() > 2 && tt.starts_with("tt") && tt[2..].bytes().all(|b| b.is_ascii_digit()) => {
                (TitleId::Imdb(tt.to_string()), rest)
            }
            _ => return None,
        };
        match rest {
            [] => Some((id, None)),
            [season, episode] => Some((id, Some((season.parse().ok()?, episode.parse().ok()?)))),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct Title {
    pub id: String,
    pub kind: Kind,
    pub name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub poster: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub background: Option<String>,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub description: String,
    pub genres: Vec<String>,
    /// Out of ten: IMDb's where the catalog knows it, else TMDB's.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub rating: Option<String>,
    /// "1995", or on a show's page its years ("2008–2013", "2022–").
    #[serde(skip_serializing_if = "Option::is_none")]
    pub year: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct Episode {
    pub id: String,
    pub season: u32,
    pub number: u32,
    pub name: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub overview: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub still: Option<String>,
    /// When it came out, epoch ms.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub released: Option<i64>,
}

#[derive(Debug, Clone, Serialize)]
pub struct Page {
    pub title: Title,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub runtime: Option<String>,
    pub cast: Vec<String>,
    /// A show's, in order, specials last.
    pub episodes: Vec<Episode>,
    /// Its trailer's address on YouTube.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub trailer: Option<String>,
    /// What versions are looked up by; not every title has one.
    #[serde(skip)]
    pub imdb: String,
}

pub(super) type Pages = Mutex<HashMap<TitleId, (Instant, Arc<Page>)>>;

fn image(size: &str, path: &str) -> Option<String> {
    (!path.is_empty()).then(|| format!("https://image.tmdb.org/t/p/{size}{path}"))
}

fn rating(value: f64) -> Option<String> {
    (value > 0.0).then(|| format!("{value:.1}"))
}

fn year(date: &str) -> Option<String> {
    date.get(..4).map(str::to_string)
}

fn minutes(n: i64) -> Option<String> {
    (n > 0).then(|| format!("{n} min"))
}

pub fn movie_title(m: &Movie) -> Title {
    let genres = if m.tags.is_empty() {
        m.genre_ids.iter().map(|g| genre_tag(*g).to_string()).filter(|g| !g.is_empty()).collect()
    } else {
        m.tags.clone()
    };
    Title {
        id: format!("movie:{}", m.id),
        kind: Kind::Movie,
        name: m.title.clone(),
        poster: image("w500", &m.poster),
        background: image("w1280", &m.backdrop),
        description: m.overview.clone(),
        genres,
        rating: rating(if m.imdb_rating > 0.0 { m.imdb_rating } else { m.rating }),
        year: year(&m.released),
    }
}

pub fn show_title(s: &Show) -> Title {
    Title {
        id: format!("show:{}", s.id),
        kind: Kind::Show,
        name: s.name.clone(),
        poster: image("w500", &s.poster),
        background: image("w1280", &s.backdrop),
        description: s.overview.clone(),
        genres: s.genre_ids.iter().map(|g| genre_name(*g).to_string()).filter(|g| !g.is_empty()).collect(),
        rating: rating(s.rating),
        year: year(&s.first_aired),
    }
}

#[derive(Debug, Default, Deserialize)]
struct External {
    #[serde(default, rename = "imdb_id", deserialize_with = "null_default")]
    imdb: String,
}

#[derive(Debug, Default, Deserialize)]
struct Person {
    #[serde(default, deserialize_with = "null_default")]
    name: String,
}

#[derive(Debug, Default, Deserialize)]
struct Credits {
    #[serde(default, deserialize_with = "null_default")]
    cast: Vec<Person>,
}

impl Credits {
    fn names(self) -> Vec<String> {
        self.cast.into_iter().map(|p| p.name).filter(|n| !n.is_empty()).take(CAST).collect()
    }
}

#[derive(Debug, Default, Deserialize)]
struct Video {
    #[serde(default, deserialize_with = "null_default")]
    key: String,
    #[serde(default, deserialize_with = "null_default")]
    name: String,
    #[serde(default, deserialize_with = "null_default")]
    site: String,
    #[serde(default, rename = "type", deserialize_with = "null_default")]
    kind: String,
    #[serde(default, deserialize_with = "null_default")]
    official: bool,
    #[serde(default, deserialize_with = "null_default")]
    published_at: String,
}

#[derive(Debug, Default, Deserialize)]
struct Videos {
    #[serde(default, deserialize_with = "null_default")]
    results: Vec<Video>,
}

impl Videos {
    /// The YouTube trailer to show, or a teaser if there's no trailer: an official one if there is, and
    /// the earliest of those, so a show's gives away none of its later seasons.
    fn trailer(self, first_season: Videos) -> Option<String> {
        let plain = |c: char| c.is_ascii_alphanumeric() || c == '-' || c == '_';
        self.results
            .into_iter()
            .chain(first_season.results)
            .filter(|v| v.site == "YouTube" && !v.key.is_empty() && v.key.chars().all(plain))
            .filter(|v| v.kind == "Trailer" || v.kind == "Teaser")
            .min_by_key(|v| {
                let named = v.name.to_lowercase().contains("official trailer");
                (v.kind != "Trailer", !v.official, !named, v.published_at.clone())
            })
            .map(|v| format!("https://www.youtube.com/watch?v={}", v.key))
    }
}

/// What a movie's and a show's page have beyond what lists give.
#[derive(Debug, Default, Deserialize)]
struct Extra {
    #[serde(default, deserialize_with = "null_default")]
    genres: Vec<GenreRef>,
    #[serde(default, deserialize_with = "null_default")]
    credits: Credits,
    #[serde(default, deserialize_with = "null_default")]
    external_ids: External,
    #[serde(default, deserialize_with = "null_default")]
    videos: Videos,
    /// A show's first season has its own, often missing from the show's.
    #[serde(rename = "season/1/videos", default, deserialize_with = "null_default")]
    first_season: Videos,
    #[serde(default, deserialize_with = "null_default")]
    runtime: i64,
    #[serde(default, deserialize_with = "null_default")]
    episode_run_time: Vec<i64>,
    #[serde(default, deserialize_with = "null_default")]
    last_air_date: String,
    #[serde(default, deserialize_with = "null_default")]
    in_production: bool,
    #[serde(default, deserialize_with = "null_default")]
    seasons: Vec<SeasonRef>,
}

#[derive(Debug, Default, Deserialize)]
struct SeasonRef {
    #[serde(default, deserialize_with = "null_default")]
    season_number: u32,
}

#[derive(Debug, Default, Deserialize)]
struct Season {
    #[serde(default, deserialize_with = "null_default")]
    episodes: Vec<TmdbEpisode>,
}

#[derive(Debug, Default, Deserialize)]
struct TmdbEpisode {
    #[serde(default, deserialize_with = "null_default")]
    season_number: u32,
    #[serde(default, deserialize_with = "null_default")]
    episode_number: u32,
    #[serde(default, deserialize_with = "null_default")]
    name: String,
    #[serde(default, deserialize_with = "null_default")]
    overview: String,
    #[serde(default, deserialize_with = "null_default")]
    still_path: String,
    #[serde(default, deserialize_with = "null_default")]
    air_date: String,
}

fn read<T: for<'a> Deserialize<'a>>(v: &Value) -> Result<T, String> {
    T::deserialize(v).map_err(|e| format!("TMDB's answer couldn't be read: {e}"))
}

/// The seasons a request asked for along with a show ("season/3": {...}).
fn seasons_in(answer: &Value, show: &str, out: &mut Vec<Episode>) {
    let Some(parts) = answer.as_object() else { return };
    for (_, season) in parts.iter().filter(|(k, _)| k.starts_with("season/") && !k.ends_with("/videos")) {
        let season: Season = match read(season) {
            Ok(s) => s,
            Err(e) => {
                crate::event!("catalog_season_unreadable", "show" => show, "error" => e);
                continue;
            }
        };
        for e in season.episodes {
            out.push(Episode {
                id: format!("{show}:{}:{}", e.season_number, e.episode_number),
                season: e.season_number,
                number: e.episode_number,
                name: e.name,
                overview: e.overview,
                still: image("w300", &e.still_path),
                released: NaiveDate::parse_from_str(&e.air_date, "%Y-%m-%d")
                    .ok()
                    .and_then(|d| d.and_hms_opt(0, 0, 0))
                    .map(|t| t.and_utc().timestamp_millis()),
            });
        }
    }
}

impl Catalog {
    /// Movies and shows by name, best match first.
    pub async fn search(&self, words: &str) -> Result<Vec<Title>, String> {
        #[derive(Deserialize)]
        struct Found {
            #[serde(default, deserialize_with = "null_default")]
            results: Vec<Value>,
        }
        let page = |n: u32| {
            self.get::<Found>(
                "/search/multi",
                vec![
                    ("query", words.to_string()),
                    ("page", n.to_string()),
                    ("include_adult", "false".into()),
                    ("language", "en-US".into()),
                ],
            )
        };
        let (first, second) = tokio::try_join!(page(1), page(2))?;
        let mut out: Vec<Title> = Vec::new();
        for v in first.results.into_iter().chain(second.results) {
            let title = match v["media_type"].as_str() {
                Some("movie") => {
                    let found: ListMovie = read(&v)?;
                    let m = self.movie(found.id).unwrap_or_else(|| {
                        let mut m = Movie::new(found.id, GoTime::zero());
                        found.apply_to(&mut m);
                        m
                    });
                    movie_title(&m)
                }
                Some("tv") => show_title(&read(&v)?),
                _ => continue, // people
            };
            // Without so much as a poster it's an entry nobody has filled in.
            if title.poster.is_some() && !out.iter().any(|t| t.id == title.id) {
                out.push(title);
            }
        }
        Ok(out)
    }

    /// A title's page; Ok(None) if TMDB doesn't have it.
    pub async fn page(&self, id: &TitleId) -> Result<Option<Arc<Page>>, String> {
        if let Some((at, page)) = self.pages.lock().unwrap().get(id)
            && at.elapsed() < KEPT
        {
            return Ok(Some(page.clone()));
        }
        let made = match id {
            TitleId::Movie(n) => self.movie_page(*n, &format!("movie:{n}")).await,
            TitleId::Show(n) => self.show_page(*n, &format!("show:{n}")).await,
            TitleId::Imdb(tt) => self.imdb_page(tt).await,
        };
        let page = match made {
            Ok(Some(p)) => Arc::new(p),
            Ok(None) => return Ok(None),
            Err(e) if e.contains(": 404 ") => return Ok(None),
            Err(e) => return Err(e),
        };
        let mut pages = self.pages.lock().unwrap();
        pages.retain(|_, (at, _)| at.elapsed() < KEPT);
        if pages.len() >= MOST_KEPT
            && let Some(oldest) = pages.iter().min_by_key(|(_, (at, _))| *at).map(|(k, _)| k.clone())
        {
            pages.remove(&oldest);
        }
        pages.insert(id.clone(), (Instant::now(), page.clone()));
        Ok(Some(page))
    }

    /// The page keeps the IMDb id it was asked by, so what the app saved under it still matches.
    async fn imdb_page(&self, tt: &str) -> Result<Option<Page>, String> {
        #[derive(Deserialize)]
        struct Found {
            #[serde(default, deserialize_with = "null_default")]
            movie_results: Vec<GenreRef>,
            #[serde(default, deserialize_with = "null_default")]
            tv_results: Vec<GenreRef>,
        }
        let found: Found = self.get(&format!("/find/{tt}"), vec![("external_source", "imdb_id".into())]).await?;
        let page = match (found.movie_results.first(), found.tv_results.first()) {
            (Some(m), _) => self.movie_page(m.id, tt).await?,
            (None, Some(s)) => self.show_page(s.id, tt).await?,
            (None, None) => None,
        };
        Ok(page.map(|p| Page { imdb: tt.to_string(), ..p }))
    }

    async fn movie_page(&self, tmdb: i64, id: &str) -> Result<Option<Page>, String> {
        let q = vec![("append_to_response", "external_ids,credits,videos".to_string()), ("language", "en-US".into())];
        let answer: Value = self.get(&format!("/movie/{tmdb}"), q).await?;
        let extra: Extra = read(&answer)?;
        let mut m = self.movie(tmdb).unwrap_or_else(|| Movie::new(tmdb, GoTime::zero()));
        read::<ListMovie>(&answer)?.apply_to(&mut m);
        if m.genre_ids.is_empty() {
            m.genre_ids = extra.genres.iter().map(|g| g.id).collect();
        }
        let title = Title { id: id.to_string(), ..movie_title(&m) };
        Ok(Some(Page {
            title,
            runtime: minutes(extra.runtime),
            cast: extra.credits.names(),
            episodes: Vec::new(),
            trailer: extra.videos.trailer(extra.first_season),
            imdb: if extra.external_ids.imdb.is_empty() { m.imdb } else { extra.external_ids.imdb },
        }))
    }

    async fn show_page(&self, tmdb: i64, id: &str) -> Result<Option<Page>, String> {
        let path = format!("/tv/{tmdb}");
        // The first seasons come with the show; most shows need no second request.
        let with = PARTS - 4;
        let mut parts = vec!["external_ids".to_string(), "credits".into(), "videos".into(), "season/1/videos".into()];
        parts.extend((0..with).map(|n| format!("season/{n}")));
        let ask = |parts: &[String]| vec![("append_to_response", parts.join(",")), ("language", "en-US".to_string())];
        let answer: Value = self.get(&path, ask(&parts)).await?;
        let extra: Extra = read(&answer)?;
        let mut show: Show = read(&answer)?;
        show.genre_ids = extra.genres.iter().map(|g| g.id).collect();

        let mut episodes = Vec::new();
        seasons_in(&answer, id, &mut episodes);
        let rest: Vec<String> = extra
            .seasons
            .iter()
            .filter(|s| s.season_number as usize >= with)
            .map(|s| format!("season/{}", s.season_number))
            .collect();
        for more in rest.chunks(PARTS) {
            let answer: Value = self.get(&path, ask(more)).await?;
            seasons_in(&answer, id, &mut episodes);
        }
        episodes.sort_by_key(|e| (e.season == 0, e.season, e.number));
        episodes.dedup_by(|a, b| a.id == b.id);

        let first = year(&show.first_aired);
        let last = year(&extra.last_air_date);
        let mut title = Title { id: id.to_string(), ..show_title(&show) };
        title.year = match (first, last) {
            (Some(f), _) if extra.in_production => Some(format!("{f}–")),
            (Some(f), Some(l)) if l != f => Some(format!("{f}–{l}")),
            (f, _) => f,
        };
        Ok(Some(Page {
            title,
            runtime: minutes(extra.episode_run_time.first().copied().unwrap_or(0)),
            cast: extra.credits.names(),
            episodes,
            trailer: extra.videos.trailer(extra.first_season),
            imdb: extra.external_ids.imdb,
        }))
    }
}

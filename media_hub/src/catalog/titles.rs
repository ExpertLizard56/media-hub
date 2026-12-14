//! Title records (the record keeper cog): one record for every title he watched or the PC link-tested,
//! catalog or not: movies (tt id or tmdb:<id>) and shows, each show holding its episodes
//! (tt...:season:episode). Built from plays.jsonl and links.jsonl with the same play and link summaries a
//! catalog movie record has.
//!
//! ```text
//! GET /catalog/titles[?kind=movie|show][&since=2026-11-15T10:00:00]   {"count","generated","titles":[...]}
//! GET /catalog/title/<tt id, tt id:season:episode or tmdb:<id>>       one title (an episode id gives its show)
//! ```
//!
//! Home network only. Only Stremio's plays count: other apps (SmartTube, the Music app) get a made-up
//! content id from the PC's guess. A Stremio play with no content_id joins the episode or movie whose
//! title matches exactly. Catalog movies also keep their full /catalog/movie record; here they carry
//! its TMDB id. Fields are only ever added.

use std::collections::{BTreeMap, BTreeSet, HashMap};

use axum::extract::{Path as UrlPath, Request, State};
use axum::response::Response;
use serde::Serialize;
use serde_json::Value;

use super::Catalog;
use super::is_zero_i;
use super::record::{ById, RecLinks, RecPlays, rec_links_from, rec_plays_from, stamp, text};

#[derive(Serialize, Debug, Clone, Default)]
pub struct TitleRecord {
    pub id: String,   // tt id, or tmdb:<id>
    pub kind: String, // movie, show
    #[serde(skip_serializing_if = "String::is_empty")]
    pub name: String,
    #[serde(skip_serializing_if = "is_zero_i")]
    pub year: i64,
    #[serde(rename = "catalogId", skip_serializing_if = "is_zero_i")]
    pub catalog_id: i64, // TMDB id when it is a catalog movie (/catalog/movie/<id>)
    pub updated: String,

    // Movies: the plays and link tests themselves.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub plays: Option<RecPlays>,
    #[serde(rename = "linkTests", skip_serializing_if = "Option::is_none")]
    pub links: Option<RecLinks>,

    // Shows: totals over all episodes, then each episode (season, episode order).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub totals: Option<TitleTotals>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub episodes: Vec<EpisodeRecord>,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct TitleTotals {
    pub episodes: i64, // episodes with any play or link test
    pub played: i64,   // episodes with a started play
    pub plays: i64,
    pub started: i64,
    pub rebuffers: i64,
    #[serde(rename = "linkTries")]
    pub link_tries: i64,
    #[serde(rename = "linkWorked")]
    pub link_worked: i64,
    #[serde(rename = "lastSeason", skip_serializing_if = "is_zero_i")]
    pub last_season: i64, // the latest episode played (started)
    #[serde(rename = "lastEpisode", skip_serializing_if = "is_zero_i")]
    pub last_episode: i64,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct EpisodeRecord {
    pub id: String, // tt...:season:episode
    pub season: i64,
    pub episode: i64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub name: String,
    pub updated: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub plays: Option<RecPlays>,
    #[serde(rename = "linkTests", skip_serializing_if = "Option::is_none")]
    pub links: Option<RecLinks>,
}

/// "tt1520211:2:5" -> ("tt1520211", 2, 5); a movie id comes back alone with 0, 0.
pub fn split_episode_id(id: &str) -> (String, i64, i64) {
    let id = id.trim();
    let p: Vec<&str> = id.split(':').collect();
    if p.len() == 3
        && p[0].starts_with("tt")
        && let (Ok(s), Ok(e)) = (p[1].parse::<i64>(), p[2].parse::<i64>())
    {
        return (p[0].to_string(), s, e);
    }
    (id.to_string(), 0, 0)
}

fn last_of(p: &Option<RecPlays>, l: &Option<RecLinks>) -> String {
    let mut s = p.as_ref().map(|p| p.last.clone()).unwrap_or_default();
    if let Some(l) = l
        && l.last > s
    {
        s = l.last.clone();
    }
    s
}

impl Catalog {
    /// Every watched or link-tested title, newest first.
    pub fn title_records(&self) -> Vec<TitleRecord> {
        let (_, plays, links) = self.record_files();
        let mut cat: HashMap<String, (i64, String, i64)> = HashMap::new();
        {
            let st = self.state.lock().unwrap();
            for (id, m) in &st.movies {
                cat.insert(m.stream_id(), (*id, m.title.clone(), m.year()));
            }
        }
        build_title_records(plays, links, &cat)
    }
}

pub fn build_title_records(
    plays: Option<ById>,
    links: Option<ById>,
    cat: &HashMap<String, (i64, String, i64)>,
) -> Vec<TitleRecord> {
    let empty = HashMap::new();
    let plays = plays.as_deref().unwrap_or(&empty);
    let links = links.as_deref().unwrap_or(&empty);
    let is_stremio = |raw: &Value| {
        let app = text(raw, "app").unwrap_or_default();
        app.is_empty() || app == "com.stremio.one"
    };
    // Stremio plays by content id; the id-less ones wait to be matched by title.
    let mut by_id: HashMap<String, Vec<Value>> = HashMap::new();
    let mut title_of: BTreeMap<String, String> = BTreeMap::new(); // content id -> play title as Stremio shows it
    for (id, raws) in plays {
        if id.is_empty() {
            continue;
        }
        for raw in raws {
            if !is_stremio(raw) {
                continue;
            }
            by_id.entry(id.clone()).or_default().push(raw.clone());
            if let Some(t) = text(raw, "title").filter(|t| !t.is_empty()) {
                title_of.insert(id.clone(), t);
            }
        }
    }
    for raw in plays.get("").map(Vec::as_slice).unwrap_or(&[]) {
        let Some(t) = text(raw, "title").filter(|t| !t.is_empty()) else { continue };
        if !is_stremio(raw) {
            continue;
        }
        if let Some((id, _)) = title_of.iter().find(|(_, v)| **v == t) {
            by_id.entry(id.clone()).or_default().push(raw.clone());
        }
    }

    let mut ids: BTreeSet<String> = by_id.keys().cloned().collect();
    ids.extend(links.keys().filter(|k| !k.is_empty()).cloned());

    let mut titles: HashMap<String, TitleRecord> = HashMap::new();
    let new_title = |id: &str, kind: &str| {
        let (cid, name, year) = cat.get(id).cloned().unwrap_or_default();
        TitleRecord { id: id.to_string(), kind: kind.to_string(), catalog_id: cid, name, year, ..Default::default() }
    };
    // Episodes first: a show also played by its bare id (a special) is then a show with those plays as its
    // own, named from its episodes. Go walked a map here, so it got this right only by luck of the order.
    let mut ids: Vec<String> = ids.into_iter().collect();
    ids.sort_by_key(|id| split_episode_id(id).1 == 0 && split_episode_id(id).2 == 0);
    for id in &ids {
        let (show, s, e) = split_episode_id(id);
        let p = by_id.get(id).filter(|r| !r.is_empty()).map(|r| rec_plays_from(r));
        let l = links.get(id).filter(|r| !r.is_empty()).map(|r| rec_links_from(r));
        if (s == 0 && e == 0 && !id.contains(':')) || id.starts_with("tmdb:") {
            let t = titles.entry(id.clone()).or_insert_with(|| new_title(id, "movie"));
            t.plays = p;
            t.links = l;
            if t.name.is_empty() {
                t.name = title_of.get(id).cloned().unwrap_or_default();
            }
            continue;
        }
        if s == 0 && e == 0 {
            continue; // some other id shape
        }
        let t = titles.entry(show.clone()).or_insert_with(|| new_title(&show, "show"));
        let mut ep = EpisodeRecord { id: id.clone(), season: s, episode: e, plays: p, links: l, ..Default::default() };
        if let Some(name) = title_of.get(id)
            && let Some(i) = name.find(", ")
            && i > 0
        {
            if t.name.is_empty() {
                t.name = name[..i].to_string();
            }
            ep.name = name[i + 2..].to_string();
        }
        t.episodes.push(ep);
    }

    let mut out: Vec<TitleRecord> = Vec::with_capacity(titles.len());
    for (_, mut t) in titles {
        if t.kind == "movie" {
            t.updated = last_of(&t.plays, &t.links);
        } else {
            t.episodes.sort_by(|a, b| (a.season, a.episode).cmp(&(b.season, b.episode)));
            let mut tot = TitleTotals::default();
            let mut last_played = String::new();
            for ep in &mut t.episodes {
                ep.updated = last_of(&ep.plays, &ep.links);
                if ep.updated > t.updated {
                    t.updated = ep.updated.clone();
                }
                tot.episodes += 1;
                if let Some(p) = &ep.plays {
                    tot.plays += p.count;
                    tot.started += p.started;
                    tot.rebuffers += p.rebuffers;
                    if p.started > 0 {
                        tot.played += 1;
                        for pl in &p.list {
                            if pl.started == Some(true) && pl.time > last_played {
                                last_played = pl.time.clone();
                                tot.last_season = ep.season;
                                tot.last_episode = ep.episode;
                            }
                        }
                    }
                }
                if let Some(l) = &ep.links {
                    tot.link_tries += l.tries;
                    tot.link_worked += l.worked;
                }
            }
            t.totals = Some(tot);
        }
        out.push(t);
    }
    out.sort_by(|a, b| b.updated.cmp(&a.updated).then_with(|| a.id.cmp(&b.id)));
    out
}

/// GET /catalog/titles
pub async fn serve_titles(State(app): State<crate::App>, req: Request) -> Response {
    if !crate::access::conn_of(&req).from_home() {
        return crate::hub::not_found();
    }
    let q = crate::access::query_map(req.uri().query());
    let kind = q.get("kind").cloned().unwrap_or_default();
    let since = q.get("since").cloned().unwrap_or_default();
    let c = &app.catalog;
    let titles: Vec<TitleRecord> = c
        .title_records()
        .into_iter()
        .filter(|t| (kind.is_empty() || t.kind == kind) && (since.is_empty() || t.updated >= since))
        .collect();
    #[derive(Serialize)]
    struct Out {
        count: usize, // Go wrote a map: keys sorted
        generated: String,
        titles: Vec<TitleRecord>,
    }
    crate::hub::json_no_store(&Out { count: titles.len(), generated: stamp(&c.now()), titles })
}

/// GET /catalog/title/{id}
pub async fn serve_title(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    if !crate::access::conn_of(&req).from_home() {
        return crate::hub::not_found();
    }
    let (id, _, _) = split_episode_id(&id);
    match app.catalog.title_records().into_iter().find(|t| t.id == id) {
        Some(t) => crate::hub::json_no_store(&t),
        None => crate::hub::not_found(),
    }
}

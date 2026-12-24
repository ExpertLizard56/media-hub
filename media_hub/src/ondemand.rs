//! On Demand for the TV app: movies and shows to browse (the catalog), and what they can be played from.
//!
//! - On when both tmdb_api_key and stream_addon are set. stream_addon is the address of a Stremio stream
//!   add-on (http://<address>:<port>): asked at /stream/movie/<tt>.json or /stream/series/<tt:s:e>.json.
//! - Only for devices the owner allowed on the hub's page, off for every new one, at home too: the
//!   versions come from the owner's own accounts, which aren't his to share. So every request carries the
//!   device's own key (X-Hub-Key) over TLS, also from the home network, where nothing else needs one.
//! - The app never gets the add-on's links: a version's url is /ondemand/play/<id> here, which looks up
//!   where the add-on's link leads and sends the player there. So it works away from home, where the
//!   add-on can't be reached, and stops when the device is no longer allowed.
//! - What came of a play goes to plays_to, if set: the app says when a version really showed a picture
//!   (/ondemand/played/<id>), and a link that answers 404 is a file that's no longer there.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::extract::{Path as UrlPath, Request, State};
use axum::http::{HeaderValue, StatusCode, header};
use axum::response::{IntoResponse, Response};
use reqwest::Url;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::access::{conn_of, query_map};
use crate::catalog::pages::{Kind, Title, TitleId, movie_title, show_title};
use crate::hub::{error, json_no_store, null_default};

/// Titles in one answer of a row.
const PAGE: usize = 100;
/// Looking for versions can mean the add-on searching elsewhere first.
const VERSIONS_WAIT: Duration = Duration::from_secs(55);
/// How long a version can be played after it was listed.
const LINK_KEPT: Duration = Duration::from_secs(48 * 60 * 60);
/// Plays in one message to plays_to, and the most kept while it doesn't answer.
const MOST_PLAYS: usize = 200;

pub struct OnDemand {
    addon: Option<Url>,
    /// Asks where a link leads without going there.
    http: reqwest::Client,
    /// Play id -> the add-on's link, and when it was last listed.
    links: Mutex<HashMap<String, (Instant, String)>>,
    plays_to: Option<Url>,
    /// Plays not sent on yet, oldest first. Held while sending, so none is sent twice or lost.
    plays: tokio::sync::Mutex<Vec<Play>>,
}

/// What came of one play, as plays_to takes it.
#[derive(Clone, Serialize)]
struct Play {
    hash: String,
    worked: bool,
    at: String,
}

/// The file's hash in the add-on's link (…/play/<hash>?…): 40 hex digits for a torrent, 32 for Usenet.
fn hash_in(link: &str) -> Option<String> {
    let url = Url::parse(link).ok()?;
    let last = url.path_segments()?.next_back()?;
    let is_hash = matches!(last.len(), 32 | 40) && last.bytes().all(|b| b.is_ascii_hexdigit());
    is_hash.then(|| last.to_lowercase())
}

/// The setting [name]'s address, if it is one.
fn address(name: &str, text: &str, without: &str) -> Option<Url> {
    let text = text.trim();
    match Url::parse(text) {
        Ok(u) if u.has_host() => Some(u),
        _ if text.is_empty() => None,
        _ => {
            logf!("options: {name} isn't an address like http://192.168.1.50:7000; {without}");
            None
        }
    }
}

impl OnDemand {
    pub fn new(addon: &str, plays_to: &str) -> OnDemand {
        let addon = addon.trim().trim_end_matches("/manifest.json").trim_end_matches('/');
        OnDemand {
            addon: address("stream_addon", addon, "On Demand stays off"),
            plays_to: address("plays_to", plays_to.trim().trim_end_matches('/'), "plays aren't passed on"),
            plays: tokio::sync::Mutex::default(),
            http: reqwest::Client::builder()
                .user_agent(crate::hub::USER_AGENT)
                .redirect(reqwest::redirect::Policy::none())
                .timeout(VERSIONS_WAIT)
                .build()
                .expect("http client"),
            links: Mutex::new(HashMap::new()),
        }
    }

    /// Keeps the link and answers the id it's played by: the same link always gets the same one.
    fn keep(&self, link: &str) -> String {
        let id: String = Sha256::digest(link).iter().take(16).map(|b| format!("{b:02x}")).collect();
        self.links.lock().unwrap().insert(id.clone(), (Instant::now(), link.to_string()));
        id
    }

    /// The add-on's link behind a play id, while it's still good.
    fn link(&self, id: &str) -> Option<String> {
        let links = self.links.lock().unwrap();
        links.get(id).filter(|(at, _)| at.elapsed() < LINK_KEPT).map(|(_, link)| link.clone())
    }

    /// Tells plays_to whether the file behind [link] played, without holding anyone up. While it doesn't
    /// answer, plays are kept (until the hub restarts) and go with the next one.
    fn tell(self: &Arc<Self>, link: &str, worked: bool) {
        let (Some(to), Some(hash)) = (&self.plays_to, hash_in(link)) else { return };
        let to = format!("{}/played", to.as_str().trim_end_matches('/'));
        let play = Play { hash, worked, at: chrono::Utc::now().to_rfc3339_opts(chrono::SecondsFormat::Secs, true) };
        let me = self.clone();
        tokio::spawn(async move {
            let mut plays = me.plays.lock().await;
            plays.push(play);
            let over = plays.len().saturating_sub(MOST_PLAYS);
            plays.drain(..over);
            let ask = me.http.post(to).timeout(Duration::from_secs(10)).json(&serde_json::json!({ "plays": *plays }));
            let problem = match ask.send().await {
                Ok(a) if a.status().is_success() => None,
                Ok(a) => Some((format!("answered {}", a.status().as_u16()), a.status() == StatusCode::BAD_REQUEST)),
                Err(e) => Some((e.without_url().to_string(), false)),
            };
            match problem {
                None => {
                    crate::event!("ondemand_played", "worked" => worked, "sent" => plays.len());
                    plays.clear();
                }
                Some((error, refused)) => {
                    if refused {
                        plays.clear(); // it never will take these
                    }
                    crate::event!("ondemand_played_failed", "worked" => worked, "kept" => plays.len(), "error" => error);
                }
            }
        });
    }
}

/// The add-on's address, if this request may use On Demand; else what to answer.
fn allowed<'a>(app: &'a crate::App, req: &Request) -> Result<&'a Url, Box<Response>> {
    let addon = match &app.ondemand.addon {
        Some(a) if app.catalog.on() => a,
        _ => return Err(Box::new(error(StatusCode::NOT_FOUND, "On Demand isn't set up on this Media Hub"))),
    };
    let key = req.headers().get("x-hub-key").and_then(|v| v.to_str().ok()).unwrap_or("");
    if !conn_of(req).tls || !app.access.on_demand(key) {
        return Err(Box::new(error(StatusCode::FORBIDDEN, "On Demand isn't allowed for this device")));
    }
    Ok(addon)
}

fn failed(what: &str, id: &str, problem: String, say: &str) -> Response {
    crate::event!("ondemand_failed", "asked" => what, "id" => id, "error" => problem);
    error(StatusCode::BAD_GATEWAY, say)
}

/// GET /ondemand/rows: every row's id, name and kind, movies first.
pub async fn rows(State(app): State<crate::App>, req: Request) -> Response {
    if let Err(r) = allowed(&app, &req) {
        return *r;
    }
    #[derive(Serialize)]
    struct RowOut {
        id: String,
        name: String,
        kind: Kind,
    }
    let movies = app.catalog.rows().into_iter().map(|r| RowOut { id: r.id, name: r.name, kind: Kind::Movie });
    let shows = app.catalog.show_rows().into_iter().map(|(id, name)| RowOut { id, name, kind: Kind::Show });
    json_no_store(&serde_json::json!({ "rows": movies.chain(shows).collect::<Vec<_>>() }))
}

#[derive(Serialize)]
struct Titles {
    titles: Vec<Title>,
    /// Whether there are more after these.
    more: bool,
}

/// GET /ondemand/row/{id}?skip=<n>: the row's next titles.
pub async fn row(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    if let Err(r) = allowed(&app, &req) {
        return *r;
    }
    let skip: usize = query_map(req.uri().query()).get("skip").and_then(|s| s.parse().ok()).unwrap_or(0);
    fn part<T>(all: &[T], skip: usize, title: fn(&T) -> Title) -> Titles {
        Titles { titles: all.iter().skip(skip).take(PAGE).map(title).collect(), more: all.len() > skip.saturating_add(PAGE) }
    }
    let out = if let Some(shows) = app.catalog.show_row(&id) {
        part(&shows, skip, show_title)
    } else if let Some(row) = app.catalog.row(&id) {
        part(&row.movies, skip, movie_title)
    } else {
        return error(StatusCode::NOT_FOUND, "There's no such row");
    };
    json_no_store(&out)
}

/// GET /ondemand/search?q=<words>
pub async fn search(State(app): State<crate::App>, req: Request) -> Response {
    if let Err(r) = allowed(&app, &req) {
        return *r;
    }
    let words = query_map(req.uri().query()).get("q").map(|q| q.trim().to_string()).unwrap_or_default();
    if words.is_empty() {
        return json_no_store(&Titles { titles: vec![], more: false });
    }
    match app.catalog.search(&words).await {
        Ok(titles) => json_no_store(&Titles { titles, more: false }),
        Err(e) => failed("search", "", e, "Media Hub couldn't search TMDB"),
    }
}

/// GET /ondemand/title/{id}: the title's page, with a show's episodes.
pub async fn title(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    if let Err(r) = allowed(&app, &req) {
        return *r;
    }
    let Some((title, None)) = TitleId::parse(&id) else {
        return error(StatusCode::NOT_FOUND, "There's no such title");
    };
    match app.catalog.page(&title).await {
        Ok(Some(page)) => json_no_store(&*page),
        Ok(None) => error(StatusCode::NOT_FOUND, "TMDB doesn't have this title"),
        Err(e) => failed("title", &id, e, "Media Hub couldn't get this from TMDB"),
    }
}

/// The add-on's answer.
#[derive(Deserialize)]
struct Streams {
    #[serde(default, deserialize_with = "null_default")]
    streams: Vec<Stream>,
}

#[derive(Deserialize)]
struct Stream {
    #[serde(default, deserialize_with = "null_default")]
    name: String,
    #[serde(default, deserialize_with = "null_default")]
    description: String,
    #[serde(default, deserialize_with = "null_default")]
    title: String,
    #[serde(default, deserialize_with = "null_default")]
    url: String,
    #[serde(default, rename = "behaviorHints", deserialize_with = "null_default")]
    hints: Hints,
}

#[derive(Default, Deserialize)]
struct Hints {
    #[serde(default, rename = "bingeGroup", deserialize_with = "null_default")]
    group: String,
    #[serde(default, deserialize_with = "null_default")]
    filename: String,
}

/// GET /ondemand/versions/{id}: what a movie or an episode can be played from, the add-on's best first.
pub async fn versions(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    let addon = match allowed(&app, &req) {
        Ok(a) => a,
        Err(r) => return *r,
    };
    let Some((title, episode)) = TitleId::parse(&id) else {
        return error(StatusCode::NOT_FOUND, "There's no such title");
    };
    let imdb = match &title {
        TitleId::Imdb(tt) => tt.clone(),
        _ => match app.catalog.page(&title).await {
            Ok(Some(page)) => page.imdb.clone(),
            Ok(None) => String::new(),
            Err(e) => return failed("versions", &id, e, "Media Hub couldn't get this from TMDB"),
        },
    };
    if imdb.is_empty() {
        return error(StatusCode::NOT_FOUND, "This title has no IMDb number, so nothing can be found for it");
    }
    let path = match episode {
        Some((season, number)) => format!("stream/series/{imdb}:{season}:{number}.json"),
        None => format!("stream/movie/{imdb}.json"),
    };
    let start = Instant::now();
    let address = format!("{}/{path}", addon.as_str().trim_end_matches('/'));
    let found = async {
        let r = app.ondemand.http.get(address).send().await?.error_for_status()?;
        r.json::<Streams>().await
    }
    .await;
    let found = match found {
        Ok(f) => f.streams,
        Err(e) => {
            let say = "Media Hub couldn't look for versions: its stream add-on didn't answer";
            return failed("versions", &id, e.without_url().to_string(), say);
        }
    };

    #[derive(Serialize)]
    struct Version {
        name: String,
        details: String,
        url: String,
        #[serde(skip_serializing_if = "String::is_empty")]
        group: String,
    }
    app.ondemand.links.lock().unwrap().retain(|_, (at, _)| at.elapsed() < LINK_KEPT);
    let listed = found.len();
    let versions: Vec<Version> = found
        .into_iter()
        .filter(|s| s.url.starts_with("http://") || s.url.starts_with("https://")) // the rest need a torrent client
        .map(|s| Version {
            url: format!("/ondemand/play/{}", app.ondemand.keep(&s.url)),
            details: [s.description, s.title, s.hints.filename].into_iter().find(|t| !t.is_empty()).unwrap_or_default(),
            name: if s.name.is_empty() { "Version".into() } else { s.name },
            group: s.hints.group,
        })
        .collect();
    crate::event!("ondemand_versions", "id" => id, "imdb" => imdb, "versions" => versions.len(),
        "left_out" => listed - versions.len(), "ms" => start.elapsed().as_millis() as u64);
    json_no_store(&serde_json::json!({ "versions": versions }))
}

/// GET /ondemand/play/{id}: sends the player to the file.
pub async fn play(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    if let Err(r) = allowed(&app, &req) {
        return *r;
    }
    let Some(link) = app.ondemand.link(&id) else {
        return error(StatusCode::NOT_FOUND, "This version's link is too old: open the title again");
    };
    let answer = match app.ondemand.http.get(&link).send().await {
        Ok(a) => a,
        Err(e) => return failed("play", &id, e.without_url().to_string(), "Media Hub couldn't get this version"),
    };
    let status = answer.status();
    if status == StatusCode::NOT_FOUND {
        app.ondemand.tell(&link, false);
    }
    let to = if status.is_redirection() {
        let location = answer.headers().get(header::LOCATION).and_then(|v| v.to_str().ok());
        location.and_then(|l| answer.url().join(l).ok()).map(String::from)
    } else if status.is_success() {
        Some(link) // the file itself: the player goes straight there
    } else {
        None
    };
    match to.and_then(|t| HeaderValue::from_str(&t).ok()) {
        Some(to) => {
            let headers = [(header::LOCATION, to), (header::CACHE_CONTROL, HeaderValue::from_static("no-store"))];
            (StatusCode::FOUND, headers).into_response()
        }
        None => failed("play", &id, format!("answered {}", status.as_u16()), "This version can't be played right now"),
    }
}

/// POST /ondemand/played/{id}: the version is on the screen.
pub async fn played(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    if let Err(r) = allowed(&app, &req) {
        return *r;
    }
    let Some(link) = app.ondemand.link(&id) else {
        return error(StatusCode::NOT_FOUND, "There's no such version");
    };
    app.ondemand.tell(&link, true);
    StatusCode::NO_CONTENT.into_response()
}

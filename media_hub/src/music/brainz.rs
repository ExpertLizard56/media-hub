//! Finding albums on MusicBrainz (what's out there, and each album's songs) and their covers on the
//! Cover Art Archive.
//!
//! - GET /music/lookup?q=: albums for what was typed, grouped ("Top result", the artist's own
//!   albums, EPs, live albums..., then "More"), each marked inLibrary when its songs are here.
//! - GET /music/album/<id>: one album's songs (have: already here) and the copies to get it from.
//! - GET /music/cover/<id>: its cover (250 px), kept in covers/ for good; a missing one is asked again
//!   after a week.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant, SystemTime};

use axum::extract::{Path as UrlPath, Request, State};
use axum::http::{HeaderValue, StatusCode, header};
use axum::response::Response;
use regex::Regex;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Deserializer, Serialize};

use super::fetch::{Fetch, Release};
use super::{fold_words, json_error, query_value, redact, strip_edition, word_set};
use crate::hub::not_found;

const API: &str = "https://musicbrainz.org/ws/2";
const COVER_ARCHIVE: &str = "https://coverartarchive.org/release-group";
pub const USER_AGENT: &str = "MediaHub/1 (home music server)";

static MBID: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$").unwrap());

pub fn is_mbid(id: &str) -> bool {
    MBID.is_match(id)
}

/// null read as the zero value, as Go does.
fn nd<'de, D: Deserializer<'de>, T: Default + Deserialize<'de>>(d: D) -> Result<T, D::Error> {
    Ok(Option::<T>::deserialize(d)?.unwrap_or_default())
}

fn is_zero(n: &i64) -> bool {
    *n == 0
}
fn is_false(b: &bool) -> bool {
    !*b
}

/// An album: a MusicBrainz release group.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AlbumInfo {
    #[serde(default, deserialize_with = "nd")]
    pub id: String,
    #[serde(default, deserialize_with = "nd")]
    pub title: String,
    #[serde(default, deserialize_with = "nd")]
    pub artist: String,
    #[serde(default, deserialize_with = "nd", skip_serializing_if = "is_zero")]
    pub year: i64,
    /// Album, EP, Single.
    #[serde(rename = "type", default, deserialize_with = "nd", skip_serializing_if = "String::is_empty")]
    pub kind_type: String,
    /// How many editions: how well known it is.
    #[serde(skip)]
    pub releases: i64,
    /// How many rated it on MusicBrainz: the same, in a discography.
    #[serde(skip)]
    pub votes: i64,
    /// A live album, compilation, remix, demo...
    #[serde(skip)]
    pub secondary: bool,
    /// Which of those: Live, Compilation, Soundtrack...
    #[serde(default, deserialize_with = "nd", skip_serializing_if = "String::is_empty")]
    pub kind: String,
    /// The search answer's heading it goes under (lookup answers only).
    #[serde(default, deserialize_with = "nd", skip_serializing_if = "String::is_empty")]
    pub group: String,
    #[serde(default, deserialize_with = "nd", skip_serializing_if = "Vec::is_empty")]
    pub tracks: Vec<AlbumSong>,
    #[serde(default, deserialize_with = "nd", skip_serializing_if = "is_zero")]
    pub duration_ms: i64,
    /// Songs of it are in the library (lookup answers only).
    #[serde(default, deserialize_with = "nd", skip_serializing_if = "is_false")]
    pub in_library: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AlbumSong {
    #[serde(default, deserialize_with = "nd")]
    pub disc: i64,
    #[serde(default, deserialize_with = "nd")]
    pub number: i64,
    #[serde(default, deserialize_with = "nd")]
    pub title: String,
    #[serde(default, deserialize_with = "nd", skip_serializing_if = "is_zero")]
    pub duration_ms: i64,
    /// In the library already (the answer only).
    #[serde(default, deserialize_with = "nd", skip_serializing_if = "is_false")]
    pub have: bool,
}

pub struct MusicBrainz {
    http: reqwest::Client,
    covers_http: reqwest::Client,
    pub covers: PathBuf,
    /// One request at a time, a second apart (MusicBrainz's rule).
    last: tokio::sync::Mutex<Option<Instant>>,
    /// Answers kept a day: the same album opened twice asks once.
    cache: Mutex<HashMap<String, (Instant, Vec<u8>)>>,
}

impl MusicBrainz {
    pub fn new(root: &Path) -> MusicBrainz {
        let covers = root.join("covers");
        if let Err(e) = std::fs::create_dir_all(&covers) {
            logf!("musicbrainz: covers folder: {e}");
        }
        let client = |secs| reqwest::Client::builder().timeout(Duration::from_secs(secs)).user_agent(USER_AGENT).build().unwrap();
        MusicBrainz {
            http: client(20),
            covers_http: client(30),
            covers,
            last: tokio::sync::Mutex::new(None),
            cache: Mutex::new(HashMap::new()),
        }
    }

    async fn get<T: DeserializeOwned>(&self, path: &str, q: &[(&str, &str)]) -> Result<T, String> {
        let mut params: BTreeMap<&str, &str> = q.iter().cloned().collect();
        params.insert("fmt", "json");
        let u = reqwest::Url::parse_with_params(&format!("{API}{path}"), params.iter()).map_err(|e| e.to_string())?;
        let key = u.to_string();
        let hit = {
            let mut c = self.cache.lock().unwrap();
            let hit = c.get(&key).cloned();
            if c.len() > 2000 {
                c.clear();
            }
            hit
        };
        if let Some((at, body)) = hit
            && at.elapsed() < Duration::from_secs(24 * 3600)
        {
            return serde_json::from_slice(&body).map_err(|e| e.to_string());
        }
        let body = self.fetch(u).await?;
        self.cache.lock().unwrap().insert(key, (Instant::now(), body.clone()));
        serde_json::from_slice(&body).map_err(|e| e.to_string())
    }

    async fn fetch(&self, u: reqwest::Url) -> Result<Vec<u8>, String> {
        let mut last = self.last.lock().await;
        let mut attempt = 1;
        loop {
            if let Some(l) = *last {
                let since = l.elapsed();
                if since < Duration::from_secs(1) {
                    tokio::time::sleep(Duration::from_secs(1) - since).await;
                }
            }
            let resp = self.http.get(u.clone()).header(header::ACCEPT, "application/json").send().await;
            *last = Some(Instant::now());
            let resp = resp.map_err(|e| e.without_url().to_string())?;
            let status = resp.status().as_u16();
            let body = read_limited(resp, 16 << 20).await?;
            let busy = status == 503 || status == 429;
            if busy && attempt < 3 {
                crate::event!("musicbrainz_busy", "status" => status, "attempt" => attempt);
                tokio::time::sleep(Duration::from_millis(attempt * 1500)).await;
                attempt += 1;
                continue;
            }
            if status != 200 {
                return Err(format!("MusicBrainz said HTTP {status}"));
            }
            return Ok(body);
        }
    }

    pub async fn lookup(&self, q: &str) -> Result<Vec<AlbumInfo>, String> {
        #[derive(Deserialize)]
        struct Artist {
            #[serde(default, deserialize_with = "nd")]
            id: String,
            #[serde(default, deserialize_with = "nd")]
            name: String,
            #[serde(default, deserialize_with = "nd")]
            score: i64,
        }
        #[derive(Deserialize)]
        struct Artists {
            #[serde(default, deserialize_with = "nd")]
            artists: Vec<Artist>,
        }
        let artists: Artists = self.get("/artist", &[("query", q), ("limit", "5")]).await?;
        let mut theirs = Vec::new();
        for a in &artists.artists {
            if a.score >= 90 && fold_words(&a.name) == fold_words(q) {
                theirs = self.artist_albums(&a.id).await?;
                break;
            }
        }
        let groups: Groups = self.get("/release-group", &[("query", q), ("dismax", "true"), ("limit", "40")]).await?;
        let found: Vec<AlbumInfo> = groups.groups.iter().map(MbGroup::album).collect();
        Ok(rank_lookup(q, &theirs, &found))
    }

    /// An artist's albums and EPs (up to 300).
    async fn artist_albums(&self, artist_id: &str) -> Result<Vec<AlbumInfo>, String> {
        let mut out = Vec::new();
        let mut offset = 0;
        while offset < 300 {
            let off = offset.to_string();
            let q = [("artist", artist_id), ("type", "album|ep"), ("inc", "artist-credits+ratings"), ("limit", "100"), ("offset", off.as_str())];
            let groups: Groups = match self.get("/release-group", &q).await {
                Ok(g) => g,
                Err(e) => {
                    if !out.is_empty() {
                        // a later page failed: the pages already read still answer the search
                        logf!("musicbrainz: {artist_id}'s albums past {offset}: {e}");
                        break;
                    }
                    return Err(e);
                }
            };
            out.extend(groups.groups.iter().map(MbGroup::album));
            if offset + 100 >= groups.count {
                break;
            }
            offset += 100;
        }
        Ok(out)
    }

    /// One album and its songs, from its most usual edition (the track count most official
    /// releases have; digital, then the earliest, among those).
    pub async fn album(&self, id: &str) -> Result<AlbumInfo, String> {
        let group: MbGroup = self.get(&format!("/release-group/{id}"), &[("inc", "artist-credits")]).await?;
        let mut a = group.album();
        #[derive(Deserialize, Default)]
        struct MbTrack {
            #[serde(default, deserialize_with = "nd")]
            position: i64,
            #[serde(default, deserialize_with = "nd")]
            title: String,
            #[serde(default, deserialize_with = "nd")]
            length: i64,
        }
        #[derive(Deserialize, Default)]
        struct Medium {
            #[serde(default, deserialize_with = "nd")]
            format: String,
            #[serde(default, deserialize_with = "nd")]
            tracks: Vec<MbTrack>,
        }
        #[derive(Deserialize, Default)]
        struct MbRelease {
            #[serde(default, deserialize_with = "nd")]
            date: String,
            #[serde(default, deserialize_with = "nd")]
            status: String,
            #[serde(default, deserialize_with = "nd")]
            media: Vec<Medium>,
        }
        #[derive(Deserialize)]
        struct Releases {
            #[serde(default, deserialize_with = "nd")]
            releases: Vec<MbRelease>,
        }
        let rels: Releases = self.get("/release", &[("release-group", id), ("inc", "recordings media"), ("limit", "50")]).await?;
        let rs = &rels.releases;
        let count = |r: &MbRelease| r.media.iter().map(|m| m.tracks.len()).sum::<usize>();
        let official = |r: &MbRelease| r.status == "Official" || r.status.is_empty();
        let mut usual: HashMap<usize, usize> = HashMap::new();
        for r in rs.iter().filter(|r| official(r)) {
            *usual.entry(count(r)).or_default() += 1;
        }
        let (mut best, mut best_count) = (None::<usize>, 0);
        for (&n, &c) in &usual {
            if c > best_count || (c == best_count && best.is_some_and(|b| n < b)) {
                best = Some(n);
                best_count = c;
            }
        }
        let digital = |r: &MbRelease| r.media.first().is_some_and(|m| m.format == "Digital Media");
        let mut pick: Option<usize> = None;
        for (i, r) in rs.iter().enumerate() {
            if Some(count(r)) != best || !official(r) {
                continue;
            }
            let Some(p) = pick else {
                pick = Some(i);
                continue;
            };
            let p = &rs[p];
            if digital(r) && !digital(p) || digital(r) == digital(p) && !r.date.is_empty() && (p.date.is_empty() || r.date < p.date) {
                pick = Some(i);
            }
        }
        let Some(pick) = pick else { return Err("MusicBrainz has no track list for it".into()) };
        for (d, md) in rs[pick].media.iter().enumerate() {
            for t in &md.tracks {
                a.tracks.push(AlbumSong { disc: d as i64 + 1, number: t.position, title: t.title.clone(), duration_ms: t.length, have: false });
                a.duration_ms += t.length;
            }
        }
        Ok(a)
    }

    /// The album's front cover at a size, from the Cover Art Archive.
    pub async fn fetch_cover(&self, id: &str, size: u32) -> Result<Vec<u8>, String> {
        let resp = self
            .covers_http
            .get(format!("{COVER_ARCHIVE}/{id}/front-{size}"))
            .send()
            .await
            .map_err(|e| e.without_url().to_string())?;
        if resp.status() != reqwest::StatusCode::OK {
            return Err(format!("HTTP {}", resp.status().as_u16()));
        }
        let data = read_limited(resp, 8 << 20).await?;
        if data.len() < 1000 || !(data[0] == 0xFF && data[1] == 0xD8 || data[0] == 0x89 && data[1] == b'P') {
            return Err("not a picture".into());
        }
        Ok(data)
    }
}

/// A response's body, at most `limit` bytes (the rest is left unread, as Go's LimitReader).
pub async fn read_limited(mut resp: reqwest::Response, limit: usize) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    while let Some(chunk) = resp.chunk().await.map_err(|e| e.without_url().to_string())? {
        let room = limit - out.len();
        out.extend_from_slice(&chunk[..chunk.len().min(room)]);
        if out.len() >= limit {
            break;
        }
    }
    Ok(out)
}

#[derive(Deserialize, Default)]
struct Groups {
    #[serde(rename = "release-group-count", default, deserialize_with = "nd")]
    count: i64,
    #[serde(rename = "release-groups", default, deserialize_with = "nd")]
    groups: Vec<MbGroup>,
}

#[derive(Deserialize, Default)]
struct Credit {
    #[serde(default, deserialize_with = "nd")]
    name: String,
    #[serde(default, deserialize_with = "nd")]
    joinphrase: String,
}

#[derive(Deserialize, Default)]
struct Rating {
    #[serde(rename = "votes-count", default, deserialize_with = "nd")]
    votes: i64,
}

#[derive(Deserialize, Default)]
struct Id {
    #[serde(default, deserialize_with = "nd")]
    #[allow(dead_code)]
    id: String,
}

#[derive(Deserialize, Default)]
pub struct MbGroup {
    #[serde(default, deserialize_with = "nd")]
    id: String,
    #[serde(default, deserialize_with = "nd")]
    title: String,
    #[serde(rename = "primary-type", default, deserialize_with = "nd")]
    primary: String,
    #[serde(rename = "secondary-types", default, deserialize_with = "nd")]
    secondary: Vec<String>,
    #[serde(rename = "first-release-date", default, deserialize_with = "nd")]
    first_date: String,
    #[serde(default, deserialize_with = "nd")]
    count: i64,
    #[serde(default, deserialize_with = "nd")]
    rating: Rating,
    #[serde(rename = "artist-credit", default, deserialize_with = "nd")]
    credit: Vec<Credit>,
    #[serde(rename = "releases", default, deserialize_with = "nd")]
    release_list: Vec<Id>,
}

impl MbGroup {
    fn album(&self) -> AlbumInfo {
        let artist: String = self.credit.iter().map(|c| format!("{}{}", c.name, c.joinphrase)).collect();
        let mut a = AlbumInfo {
            id: self.id.clone(),
            title: self.title.clone(),
            artist: artist.trim().to_string(),
            kind_type: self.primary.clone(),
            releases: self.count.max(self.release_list.len() as i64),
            votes: self.rating.votes,
            secondary: !self.secondary.is_empty(),
            ..Default::default()
        };
        if let Some(y) = self.first_date.get(..4) {
            a.year = y.parse().unwrap_or(0);
        }
        for k in &self.secondary {
            if a.kind.is_empty() || k == "Live" || (k == "Compilation" && a.kind != "Live") {
                a.kind = k.clone();
            }
        }
        a
    }
}

/// The answer's headings, in order.
const LOOKUP_GROUPS: &[&str] = &["Top result", "Albums", "EPs", "Live albums", "Compilations", "Other releases", "More"];

fn group_of(a: &AlbumInfo) -> &'static str {
    if a.kind == "Live" {
        "Live albums"
    } else if a.kind == "Compilation" {
        "Compilations"
    } else if a.secondary {
        "Other releases"
    } else if a.kind_type == "EP" {
        "EPs"
    } else {
        "Albums"
    }
}

fn group_rank(g: &str) -> usize {
    LOOKUP_GROUPS.iter().position(|x| *x == g).unwrap_or(LOOKUP_GROUPS.len())
}

/// Words that mark someone else's version of an artist's songs.
const NOT_THEIRS: &[&str] = &[
    "karaoke", "tribute", "lullaby", "lullabies", "covers", "covered", "instrumental", "instrumentals",
    "performs", "pickin", "bluegrass", "quartet", "biography", "unauthorised", "unauthorized", "8bit",
];

/// Puts a search's albums in the order someone typing it means: the album of that name, the
/// artist's own albums by kind, then the rest by how much of what was typed they match.
pub fn rank_lookup(q: &str, theirs: &[AlbumInfo], found: &[AlbumInfo]) -> Vec<AlbumInfo> {
    let typed: Vec<String> = fold_words(q).split_whitespace().map(str::to_string).collect();
    let typed_set = word_set(q);
    let wants_tributes = NOT_THEIRS.iter().any(|w| typed_set.contains(*w));
    let mut exact: Vec<(&AlbumInfo, usize)> = Vec::new();
    let mut rest: Vec<(&AlbumInfo, usize)> = Vec::new();
    for a in found {
        if a.kind_type != "Album" && a.kind_type != "EP" {
            continue;
        }
        let have = word_set(&format!("{} {}", a.title, a.artist));
        let tribute = NOT_THEIRS.iter().any(|w| have.contains(*w));
        if tribute && !wants_tributes {
            continue;
        }
        let covered = typed.iter().filter(|w| have.contains(*w)).count();
        if covered == 0 {
            continue;
        }
        if fold_words(&strip_edition(&a.title)) == fold_words(q) && a.releases >= 3 && !a.secondary {
            exact.push((a, covered));
        } else {
            rest.push((a, covered));
        }
    }
    exact.sort_by_key(|a| std::cmp::Reverse(a.0.releases));
    rest.sort_by(|a, b| {
        b.1.cmp(&a.1)
            .then_with(|| a.0.secondary.cmp(&b.0.secondary))
            .then_with(|| b.0.releases.cmp(&a.0.releases))
    });
    let mut theirs: Vec<&AlbumInfo> = theirs.iter().collect();
    theirs.sort_by(|a, b| {
        let (ga, gb) = (group_rank(group_of(a)), group_rank(group_of(b)));
        if ga != gb {
            return ga.cmp(&gb);
        }
        if a.secondary && a.votes != b.votes {
            return b.votes.cmp(&a.votes);
        }
        b.year.cmp(&a.year)
    });
    let mut out: Vec<AlbumInfo> = Vec::new();
    let mut seen = HashSet::new();
    let mut add = |a: &AlbumInfo, group: &str, out: &mut Vec<AlbumInfo>| {
        if seen.insert(a.id.clone()) {
            let mut a = a.clone();
            a.group = group.to_string();
            out.push(a);
        }
    };
    for (a, _) in &exact {
        add(a, "Top result", &mut out);
    }
    for a in &theirs {
        add(a, group_of(a), &mut out);
    }
    let more = if out.is_empty() { "Albums" } else { "More" };
    for (a, _) in rest.iter().take(25) {
        add(a, more, &mut out);
    }
    out
}

// ---- serving ----

pub async fn serve_lookup(State(app): State<crate::App>, req: Request) -> Response {
    let q = query_value(&req, "q").trim().to_string();
    if q.len() < 2 {
        return json_error(StatusCode::BAD_REQUEST, "short_query", "Type a little more");
    }
    let start = Instant::now();
    let mut albums = match app.fetcher.mb.lookup(&q).await {
        Ok(a) => a,
        Err(e) => {
            crate::event!("music_lookup_failed", "error" => e.as_str());
            return json_error(StatusCode::BAD_GATEWAY, "lookup_failed", &format!("MusicBrainz didn't answer: {e}"));
        }
    };
    app.music.mark_in_library(&mut albums);
    crate::event!("music_lookup", "chars" => q.len(), "albums" => albums.len(), "ms" => start.elapsed().as_millis() as u64);
    crate::hub::json_no_store(&serde_json::json!({ "albums": albums }))
}

pub async fn serve_album(State(app): State<crate::App>, UrlPath(id): UrlPath<String>) -> Response {
    if !is_mbid(&id) {
        return json_error(StatusCode::BAD_REQUEST, "bad_id", "Not an album id");
    }
    let f = &app.fetcher;
    let start = Instant::now();
    let mut a = match f.mb.album(&id).await {
        Ok(a) => a,
        Err(e) => {
            crate::event!("music_album_failed", "id" => id.as_str(), "error" => e.as_str());
            return json_error(StatusCode::BAD_GATEWAY, "lookup_failed", &format!("Couldn't look the album up: {e}"));
        }
    };
    app.music.mark_have(&mut a);
    let mut copies: Vec<Release> = Vec::new();
    let mut search_err = String::new();
    if f.indexer_key.is_empty() {
        search_err = "Add the NZBgeek key in the Media Hub's settings".into();
    } else {
        match f.search(&format!("{} {}", a.artist, strip_edition(&a.title))).await {
            Err(e) => search_err = format!("NZBgeek didn't answer: {}", redact(&e, &[&f.indexer_key])),
            Ok(found) => {
                copies = super::matching::match_copies(&a, &found);
                f.remember(&copies);
                f.state.lock().unwrap().albums.insert(a.id.clone(), a.clone());
            }
        }
    }
    crate::event!("music_album", "id" => id.as_str(), "tracks" => a.tracks.len(), "copies" => copies.len(), "ms" => start.elapsed().as_millis() as u64);
    let fetching: Option<Fetch> = f.state.lock().unwrap().fetches.get(&a.id).map(|fe| fe.public());
    #[derive(Serialize)]
    #[serde(rename_all = "camelCase")]
    struct Answer<'a> {
        #[serde(flatten)]
        album: &'a AlbumInfo,
        copies: &'a [Release],
        #[serde(skip_serializing_if = "String::is_empty")]
        copies_error: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        fetch: Option<Fetch>,
    }
    crate::hub::json_no_store(&Answer { album: &a, copies: &copies, copies_error: search_err, fetch: fetching })
}

pub async fn serve_cover(State(app): State<crate::App>, UrlPath(id): UrlPath<String>, req: Request) -> Response {
    if !is_mbid(&id) {
        return not_found();
    }
    let mb = &app.fetcher.mb;
    let path = mb.covers.join(format!("{id}.jpg"));
    if let Ok(st) = std::fs::metadata(&path) {
        if st.len() == 0 {
            let age = st.modified().ok().and_then(|m| SystemTime::now().duration_since(m).ok()).unwrap_or_default();
            if age < Duration::from_secs(7 * 24 * 3600) {
                return not_found();
            }
        } else {
            let mut r = crate::apps::serve_file(&path, req.headers()).await;
            r.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("max-age=2592000"));
            return r;
        }
    }
    let data = match mb.fetch_cover(&id, 250).await {
        Ok(d) => d,
        Err(_) => {
            if let Err(e) = std::fs::write(&path, b"") {
                logf!("musicbrainz: remembering a missing cover: {e}");
            }
            return not_found();
        }
    };
    if let Err(e) = crate::hub::write_atomic(&path, &data, 0o644) {
        logf!("musicbrainz: keeping a cover: {e}");
    }
    let mut r = Response::new(axum::body::Body::from(data));
    r.headers_mut().insert(header::CONTENT_TYPE, HeaderValue::from_static("image/jpeg"));
    r.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static("max-age=2592000"));
    r
}

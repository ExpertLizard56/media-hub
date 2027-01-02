//! Getting new music: an album (brainz.rs) is searched for on Usenet through the indexer (NZBgeek, a
//! Newznab API), TorBox downloads the chosen copy (its Usenet downloader), and the songs and cover are
//! copied into the music folder, where the library finds them.
//!
//! - POST /music/fetch?id=…&album=…: get that copy of that album (ids from /music/album)
//! - GET  /music/fetches: what's being got, and what was got lately
//!
//! The keys (TorBox's and NZBgeek's) are the hub's options: they never leave the hub, and a search
//! result's NZB link carries the indexer key, so the phone only ever gets an id.
//!
//! Each fetch checks itself as it goes: TorBox must say the download is finished and list files; only
//! audio and cover pictures are copied; each copy must come out the size TorBox says, or it's thrown
//! away and tried again; a release with no audio at all is a failure, not an empty folder. Done, the
//! download is removed from TorBox (its slots are limited) and the library is scanned. Fetches
//! survive a restart (fetches.json).

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, LazyLock, Mutex};
use std::time::{Duration, Instant};

use axum::extract::{Request, State};
use axum::http::StatusCode;
use axum::response::Response;
use regex::Regex;
use serde::{Deserialize, Serialize, Serializer};
use tokio::io::AsyncWriteExt;

use super::brainz::{AlbumInfo, MusicBrainz, read_limited};
use super::{Library, cover_name, is_audio, json_error, query_value, redact};
use crate::hub::{GoTime, json_no_store};

const TORBOX_API: &str = "https://api.torbox.app/v1/api";
const NZBGEEK_API: &str = "https://api.nzbgeek.info/api";
const POLL: Duration = Duration::from_secs(15);
const GIVE_UP: Duration = Duration::from_secs(6 * 3600);
/// Newznab's audio categories: 3000 is all audio.
const AUDIO_CATEGORIES: &str = "3000";

fn is_zero(n: &i64) -> bool {
    *n == 0
}
fn is_zero_usize(n: &usize) -> bool {
    *n == 0
}

/// A whole number as Go writes a float64 ("1", not "1.0").
fn go_number<S: Serializer>(v: &f64, s: S) -> Result<S::Ok, S::Error> {
    if v.is_finite() && *v == v.trunc() && v.abs() < 1e15 {
        s.serialize_i64(*v as i64)
    } else {
        s.serialize_f64(*v)
    }
}

/// A search result: one copy of an album on Usenet.
#[derive(Debug, Clone, Default, Serialize, PartialEq)]
pub struct Release {
    pub id: String,
    pub title: String,
    pub bytes: i64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub posted: String,
    #[serde(skip_serializing_if = "is_zero")]
    pub grabs: i64,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub category: String,
    /// FLAC, MP3 320… (matching.rs)
    #[serde(skip_serializing_if = "String::is_empty")]
    pub quality: String,
    /// The NZB's address, with the indexer key in it: stays on the hub.
    #[serde(skip)]
    pub link: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct CopyRef {
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub link: String,
}

/// One album being got. State: sending, downloading, copying, done, failed.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Fetch {
    /// The album's MusicBrainz id.
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub album: Option<AlbumInfo>,
    #[serde(default)]
    pub state: String,
    /// 0-1: TorBox's download, then the copying.
    #[serde(default, serialize_with = "go_number")]
    pub progress: f64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub error: String,
    #[serde(default, skip_serializing_if = "is_zero")]
    pub songs: i64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub folder: String,
    #[serde(default)]
    pub started: GoTime,
    #[serde(default)]
    pub updated: GoTime,
    #[serde(default, skip_serializing_if = "is_zero")]
    pub usenet_id: i64,
    /// The copies to try, best first; `try` is the one being tried. Kept on the hub only: the links
    /// hold the key.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub copies: Vec<CopyRef>,
    #[serde(default)]
    pub r#try: usize,
    /// copies.len(), for the app.
    #[serde(default, skip_serializing_if = "is_zero_usize")]
    pub tries: usize,
}

impl Fetch {
    /// What the app sees: no links, and no track list (it has its own).
    pub fn public(&self) -> Fetch {
        let mut c = self.clone();
        c.copies = Vec::new();
        if let Some(a) = &mut c.album {
            a.tracks = Vec::new();
        }
        c
    }

    fn finished(&self) -> bool {
        self.state == "done" || self.state == "failed"
    }

    fn work_name(&self) -> String {
        format!("{}-{}", safe_name(&self.id), self.r#try)
    }
}

#[derive(Default)]
pub struct FetchState {
    /// Search results by id, for /music/fetch.
    pub found: HashMap<String, Release>,
    /// Albums looked at, for /music/fetch?album=.
    pub albums: HashMap<String, AlbumInfo>,
    pub fetches: HashMap<String, Fetch>,
}

pub struct Fetcher {
    pub torbox_key: String,
    pub indexer_key: String,
    library: Arc<Library>,
    pub mb: MusicBrainz,
    http: reqwest::Client,
    files_http: reqwest::Client,
    pub state: Mutex<FetchState>,
    fetches_file: PathBuf,
    incoming: PathBuf,
}

impl Fetcher {
    /// The fetcher, with any fetches left unfinished by the last run not yet restarted (`start`).
    pub fn new(root: &Path, torbox_key: &str, indexer_key: &str, library: Arc<Library>) -> Arc<Fetcher> {
        let incoming = library.dir.join(".incoming");
        let f = Fetcher {
            torbox_key: torbox_key.trim().to_string(),
            indexer_key: indexer_key.trim().to_string(),
            library,
            mb: MusicBrainz::new(root),
            http: reqwest::Client::builder().timeout(Duration::from_secs(60)).build().unwrap(),
            files_http: reqwest::Client::builder().timeout(Duration::from_secs(30 * 60)).build().unwrap(),
            state: Mutex::new(FetchState::default()),
            fetches_file: root.join("fetches.json"),
            incoming,
        };
        f.load();
        Arc::new(f)
    }

    /// Logs that it's ready and takes up the unfinished fetches again.
    pub fn start(self: &Arc<Fetcher>) {
        let unfinished: Vec<String> = {
            let s = self.state.lock().unwrap();
            s.fetches.values().filter(|fe| !fe.finished()).map(|fe| fe.id.clone()).collect()
        };
        crate::event!("music_fetch_ready", "torbox" => !self.torbox_key.is_empty(), "indexer" => !self.indexer_key.is_empty(), "unfinished" => unfinished.len());
        for id in unfinished {
            tokio::spawn(self.clone().run(id));
        }
    }

    /// Keeps search results for a later /music/fetch.
    pub fn remember(&self, found: &[Release]) {
        let mut s = self.state.lock().unwrap();
        if s.found.len() > 5000 {
            s.found.clear(); // old searches; a fetch from one is answered "search again"
        }
        for r in found {
            s.found.insert(r.id.clone(), r.clone());
        }
    }

    pub async fn search(&self, q: &str) -> Result<Vec<Release>, String> {
        let params: [(&str, &str); 6] =
            [("apikey", &self.indexer_key), ("cat", AUDIO_CATEGORIES), ("extended", "1"), ("limit", "60"), ("q", q), ("t", "search")];
        let u = reqwest::Url::parse_with_params(NZBGEEK_API, &params).map_err(|e| e.to_string())?;
        let resp = self.http.get(u).send().await.map_err(|e| e.without_url().to_string())?;
        let status = resp.status().as_u16();
        let body = read_limited(resp, 8 << 20).await?;
        if status != 200 {
            return Err(format!("HTTP {status}"));
        }
        parse_newznab(&body)
    }

    fn snapshot(&self, id: &str) -> Option<Fetch> {
        self.state.lock().unwrap().fetches.get(id).cloned()
    }

    /// Changes a fetch, stamps it and saves the list.
    fn update(&self, id: &str, change: impl FnOnce(&mut Fetch)) {
        {
            let mut s = self.state.lock().unwrap();
            if let Some(fe) = s.fetches.get_mut(id) {
                change(fe);
                fe.updated = GoTime::now();
            }
        }
        self.save();
    }

    /// Takes a fetch from wherever it is to done or failed, trying its copies in turn.
    async fn run(self: Arc<Fetcher>, id: String) {
        let keys = [self.indexer_key.as_str(), self.torbox_key.as_str()];
        let mut last: Option<String> = None;
        loop {
            let Some(fe) = self.snapshot(&id) else { return };
            if fe.r#try >= fe.copies.len() {
                break;
            }
            let err = match self.try_copy(&id).await {
                Ok(()) => return,
                Err(e) => e,
            };
            let msg = redact(&err, &keys);
            let fe = self.snapshot(&id).unwrap_or(fe);
            crate::event!("music_fetch_copy_failed", "title" => fe.title.as_str(), "copy" => fe.copies[fe.r#try].title.as_str(),
                "try" => fe.r#try + 1, "of" => fe.copies.len(), "error" => msg.as_str());
            if fe.usenet_id != 0 {
                self.torbox_delete(fe.usenet_id).await;
            }
            let _ = tokio::fs::remove_dir_all(self.incoming.join(fe.work_name())).await;
            self.update(&id, |x| {
                x.r#try += 1;
                x.usenet_id = 0;
                x.progress = 0.0;
                x.state = "sending".into();
                x.error = msg.clone(); // shown while the next copy is tried
            });
            last = Some(err);
        }
        let last = redact(&last.unwrap_or_else(|| "no copies to try".into()), &keys);
        let mut title = String::new();
        self.update(&id, |x| {
            x.state = "failed".into();
            x.error = last.clone();
            if x.copies.len() > 1 {
                x.error = format!("None of the {} copies worked. Last: {}", x.copies.len(), x.error);
            }
            title = x.title.clone();
        });
        crate::event!("music_fetch_failed", "title" => title, "error" => last);
    }

    /// Gets the fetch's current copy: TorBox downloads it, the songs are copied and checked, and moved
    /// into the library.
    async fn try_copy(&self, id: &str) -> Result<(), String> {
        let fe = self.snapshot(id).ok_or("gone")?;
        let c = fe.copies[fe.r#try].clone();
        let mut usenet_id = fe.usenet_id;
        if usenet_id == 0 {
            self.update(id, |x| x.state = "sending".into());
            usenet_id = self.torbox_create(&c.link, &c.title).await.map_err(|e| format!("TorBox wouldn't take it: {e}"))?;
            self.update(id, |x| {
                x.usenet_id = usenet_id;
                x.state = "downloading".into();
            });
        }
        // Wait for TorBox to finish downloading (and repairing, unpacking) it.
        let wait_start = Instant::now();
        let files = loop {
            if wait_start.elapsed() > GIVE_UP {
                return Err("TorBox didn't finish within 6 hours".into());
            }
            match self.torbox_item(usenet_id).await {
                Err(e) => {
                    crate::event!("music_fetch_poll_failed", "title" => fe.title.as_str(), "error" => redact(&e, &[&self.torbox_key]));
                }
                Ok(item) => {
                    if item.download_finished && !item.files.is_empty() {
                        break item.files;
                    }
                    let bad = item.download_state.to_lowercase();
                    if bad.contains("fail") || bad.contains("error") || bad.contains("missing") {
                        return Err(format!("TorBox says {:?}", item.download_state));
                    }
                    let mut p = item.progress;
                    if p > 1.0 {
                        p /= 100.0; // a percent, not a fraction
                    }
                    self.update(id, |x| {
                        x.state = "downloading".into();
                        x.progress = p.clamp(0.0, 1.0) * 0.8;
                    });
                }
            }
            tokio::time::sleep(POLL).await;
        };

        // Copy the songs and pictures into a hidden folder first (the library skips those), moved
        // into place only once they're all there and checked.
        self.update(id, |x| {
            x.state = "copying".into();
            x.progress = 0.8;
        });
        let work = self.incoming.join(fe.work_name());
        let wanted: Vec<&TorboxFile> = files
            .iter()
            .filter(|f| {
                let ext = super::ext_of(&f.name);
                is_audio(&f.name) || matches!(ext.as_str(), "jpg" | "jpeg" | "png")
            })
            .collect();
        let mut songs = 0;
        for (i, file) in wanted.iter().enumerate() {
            let target = work.join(inner_path(&file.name));
            if let Some(dir) = target.parent() {
                tokio::fs::create_dir_all(dir).await.map_err(|e| e.to_string())?;
            }
            self.copy_file(usenet_id, file, &target).await.map_err(|e| format!("copying {}: {e}", base_name(&file.name)))?;
            if is_audio(&file.name) {
                songs += 1;
            }
            let done = 0.8 + 0.18 * (i + 1) as f64 / wanted.len() as f64;
            self.update(id, |x| x.progress = done);
        }

        // Checks: songs there at all, and at least as many as the album's track list.
        let a = fe.album.clone().unwrap_or_default();
        if songs == 0 {
            return Err(format!("no songs in it ({} files, none of them audio)", files.len()));
        }
        if !a.tracks.is_empty() && songs < a.tracks.len() {
            return Err(format!("only {songs} of the album's {} songs were in it", a.tracks.len()));
        }
        let year = if a.year > 0 { format!(" ({})", a.year) } else { String::new() };
        let folder = self.library.dir.join(safe_name(&a.artist)).join(safe_name(&format!("{}{year}", a.title)));
        // Its details beside the songs, for the library, in every folder with songs. A folder these
        // can't be written to is logged and the fetch goes on: the songs are what matter.
        let data = serde_json::to_vec_pretty(&a).unwrap_or_default();
        for dir in dirs_under(&work) {
            if !has_audio(&dir) {
                continue;
            }
            if let Err(e) = std::fs::write(dir.join(super::ALBUM_FILE), &data) {
                logf!("fetch: {}: {e}", super::ALBUM_FILE);
            }
            if !has_picture(&dir)
                && let Ok(pic) = self.mb.fetch_cover(&a.id, 500).await
                && let Err(e) = std::fs::write(dir.join("cover.jpg"), pic)
            {
                logf!("fetch: cover.jpg: {e}");
            }
        }
        // Got again after some of its songs were removed: only the missing ones go in, beside the rest.
        if folder.is_dir() && album_of(&folder).as_deref() == Some(a.id.as_str()) {
            let (from, to) = (work.clone(), folder.clone());
            let added = tokio::task::spawn_blocking(move || fill_in(&from, &to))
                .await
                .map_err(|e| e.to_string())?
                .map_err(|e| format!("moving it into the library: {e}"))?;
            let _ = tokio::fs::remove_dir_all(&work).await;
            return self.finish(id, &fe, &c, usenet_id, &folder, added).await;
        }
        // Into place. Something already there by that name is kept: this one gets " (2)".
        if let Some(parent) = folder.parent() {
            std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let mut fin = folder.clone();
        let mut n = 2;
        while fin.exists() {
            fin = PathBuf::from(format!("{} ({n})", folder.display()));
            n += 1;
        }
        std::fs::rename(&work, &fin).map_err(|e| format!("moving it into the library: {e}"))?;
        self.finish(id, &fe, &c, usenet_id, &fin, songs).await
    }

    /// The songs are in the library's folder `fin`: TorBox's copy goes, the fetch is done, and the
    /// library is looked at again.
    async fn finish(&self, id: &str, fe: &Fetch, c: &CopyRef, usenet_id: i64, fin: &Path, songs: usize) -> Result<(), String> {
        self.torbox_delete(usenet_id).await; // its slot back; the songs are here now
        let rel = fin.strip_prefix(&self.library.dir).unwrap_or(fin).to_string_lossy().to_string();
        self.update(id, |x| {
            x.state = "done".into();
            x.progress = 1.0;
            x.songs = songs as i64;
            x.error = String::new();
            x.folder = rel;
        });
        let minutes = (chrono::Utc::now() - fe.started.utc()).num_minutes();
        crate::event!("music_fetch_done", "title" => fe.title.as_str(), "copy" => c.title.as_str(), "songs" => songs, "minutes" => minutes);
        let lib = self.library.clone();
        let _ = tokio::task::spawn_blocking(move || lib.scan()).await;
        Ok(())
    }

    /// Downloads one of a finished download's files to target, checking its size; tried three times
    /// before it counts as failed.
    async fn copy_file(&self, usenet_id: i64, file: &TorboxFile, target: &Path) -> Result<(), String> {
        if let Ok(st) = std::fs::metadata(target)
            && file.size > 0
            && st.len() as i64 == file.size
        {
            return Ok(()); // already here (a restart part-way)
        }
        let mut last = String::new();
        for attempt in 1..=3u64 {
            match self.copy_once(usenet_id, file, target).await {
                Ok(()) => return Ok(()),
                Err(e) => last = e,
            }
            tokio::time::sleep(Duration::from_secs(attempt * 10)).await;
        }
        Err(last)
    }

    async fn copy_once(&self, usenet_id: i64, file: &TorboxFile, target: &Path) -> Result<(), String> {
        let link = self.torbox_link(usenet_id, file.id).await?;
        let mut resp = self.files_http.get(&link).send().await.map_err(|e| e.without_url().to_string())?;
        if resp.status() != reqwest::StatusCode::OK {
            return Err(format!("HTTP {}", resp.status().as_u16()));
        }
        let part = PathBuf::from(format!("{}.part", target.display()));
        let result: Result<i64, String> = async {
            let mut out = tokio::fs::File::create(&part).await.map_err(|e| e.to_string())?;
            let mut n: i64 = 0;
            while let Some(chunk) = resp.chunk().await.map_err(|e| e.without_url().to_string())? {
                out.write_all(&chunk).await.map_err(|e| e.to_string())?;
                n += chunk.len() as i64;
            }
            // a flush can be the first to hear about a full disk
            out.flush().await.map_err(|e| e.to_string())?;
            out.sync_all().await.map_err(|e| e.to_string())?;
            Ok(n)
        }
        .await;
        let result = result.and_then(|n| {
            if file.size > 0 && n != file.size {
                Err(format!("got {n} of {} bytes", file.size))
            } else if n == 0 {
                Err("empty file".into())
            } else {
                Ok(())
            }
        });
        if let Err(e) = result {
            let _ = std::fs::remove_file(&part);
            return Err(e);
        }
        std::fs::rename(&part, target).map_err(|e| e.to_string())
    }

    // ---- TorBox ----

    async fn torbox_create(&self, link: &str, name: &str) -> Result<i64, String> {
        let form = reqwest::multipart::Form::new().text("link", link.to_string()).text("name", name.to_string());
        let req = self.http.post(format!("{TORBOX_API}/usenet/createusenetdownload")).multipart(form);
        #[derive(Deserialize, Default)]
        struct Data {
            #[serde(default, deserialize_with = "null_default")]
            usenetdownload_id: i64,
        }
        #[derive(Deserialize, Default)]
        struct Out {
            #[serde(default)]
            data: Option<Data>,
        }
        let out: Out = self.torbox(req).await?;
        match out.data.map(|d| d.usenetdownload_id).unwrap_or(0) {
            0 => Err("no download id in TorBox's answer".into()),
            id => Ok(id),
        }
    }

    async fn torbox_item(&self, id: i64) -> Result<TorboxItem, String> {
        let req = self.http.get(format!("{TORBOX_API}/usenet/mylist?id={id}&bypass_cache=true"));
        #[derive(Deserialize, Default)]
        struct Out {
            #[serde(default)]
            data: Option<TorboxItem>,
        }
        let out: Out = self.torbox(req).await?;
        Ok(out.data.unwrap_or_default())
    }

    async fn torbox_link(&self, usenet_id: i64, file_id: i64) -> Result<String, String> {
        let (u, f) = (usenet_id.to_string(), file_id.to_string());
        let req = self.http.get(format!("{TORBOX_API}/usenet/requestdl")).query(&[
            ("file_id", f.as_str()),
            ("token", self.torbox_key.as_str()),
            ("usenet_id", u.as_str()),
        ]);
        #[derive(Deserialize, Default)]
        struct Out {
            #[serde(default)]
            data: Option<String>,
        }
        let out: Out = self.torbox(req).await?;
        let data = out.data.unwrap_or_default();
        if !data.starts_with("http") {
            return Err("no file address in TorBox's answer".into());
        }
        Ok(data)
    }

    async fn torbox_delete(&self, id: i64) {
        let req = self
            .http
            .post(format!("{TORBOX_API}/usenet/controlusenetdownload"))
            .json(&serde_json::json!({"operation": "delete", "usenet_id": id}));
        if let Err(e) = self.torbox::<serde_json::Value>(req).await {
            crate::event!("music_fetch_cleanup_failed", "usenet_id" => id, "error" => redact(&e, &[&self.torbox_key]));
        }
    }

    /// Sends a request with the key and reads TorBox's {success, detail, data} answer.
    async fn torbox<T: for<'a> Deserialize<'a> + Default>(&self, req: reqwest::RequestBuilder) -> Result<T, String> {
        let resp = req.bearer_auth(&self.torbox_key).send().await.map_err(|e| e.without_url().to_string())?;
        let status = resp.status().as_u16();
        let body = read_limited(resp, 8 << 20).await?;
        #[derive(Deserialize, Default)]
        struct Head {
            #[serde(default)]
            success: Option<bool>,
            #[serde(default)]
            detail: Option<String>,
            #[serde(default)]
            error: Option<String>,
        }
        let head: Head = match serde_json::from_slice(&body) {
            Ok(h) => h,
            Err(e) => {
                logf!("fetch: TorBox's answer: {e}"); // nothing to read from it: the status decides
                Head::default()
            }
        };
        if status != 200 || !head.success.unwrap_or(false) {
            let msg = head.detail.filter(|d| !d.is_empty()).or(head.error).unwrap_or_default();
            return Err(format!("HTTP {status}: {msg}"));
        }
        serde_json::from_slice(&body).map_err(|e| e.to_string())
    }

    // ---- keeping track ----

    fn load(&self) {
        let Ok(data) = std::fs::read(&self.fetches_file) else { return };
        let list: Vec<Fetch> = match serde_json::from_slice::<Option<Vec<Fetch>>>(&data) {
            Ok(l) => l.unwrap_or_default(),
            Err(e) => {
                crate::event!("music_fetches_unreadable", "error" => e.to_string());
                return;
            }
        };
        let mut s = self.state.lock().unwrap();
        for fe in list {
            if fe.album.is_none() {
                continue; // from before every fetch was an album's
            }
            // Finished ones older than a month are dropped: the list is for what's going on now.
            if fe.finished() && chrono::Utc::now() - fe.updated.utc() > chrono::Duration::days(30) {
                continue;
            }
            s.fetches.insert(fe.id.clone(), fe);
        }
    }

    /// Songs were removed from the library (remove.rs): the finished fetches that brought them are
    /// forgotten, so their albums can be got again.
    pub fn forget_removed(&self, places: &[String]) {
        let before = self.state.lock().unwrap().fetches.len();
        self.state.lock().unwrap().fetches.retain(|_, fe| {
            let folder = format!("{}/", fe.folder.replace('\\', "/"));
            fe.state != "done" || fe.folder.is_empty() || !places.iter().any(|p| p.starts_with(&folder))
        });
        if self.state.lock().unwrap().fetches.len() != before {
            self.save();
        }
    }

    fn save(&self) {
        let list: Vec<Fetch> = self.state.lock().unwrap().fetches.values().cloned().collect();
        let data = serde_json::to_vec(&list).unwrap_or_default();
        let tmp = PathBuf::from(format!("{}.tmp", self.fetches_file.display()));
        if write_private(&tmp, &data).is_ok()
            && let Err(e) = std::fs::rename(&tmp, &self.fetches_file)
        {
            logf!("fetch: saving fetches: {e}");
        }
    }
}

fn write_private(path: &Path, data: &[u8]) -> std::io::Result<()> {
    std::fs::write(path, data)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600))?;
    }
    Ok(())
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct TorboxFile {
    #[serde(default, deserialize_with = "null_default")]
    pub id: i64,
    #[serde(default, deserialize_with = "null_default")]
    pub name: String,
    #[serde(default, deserialize_with = "null_default")]
    pub size: i64,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct TorboxItem {
    #[serde(default, deserialize_with = "null_default")]
    pub download_state: String,
    #[serde(default, deserialize_with = "null_default")]
    pub download_finished: bool,
    #[serde(default, deserialize_with = "null_default")]
    pub progress: f64,
    #[serde(default, deserialize_with = "null_default")]
    pub files: Vec<TorboxFile>,
}

fn null_default<'de, D: serde::Deserializer<'de>, T: Default + Deserialize<'de>>(d: D) -> Result<T, D::Error> {
    Ok(Option::<T>::deserialize(d)?.unwrap_or_default())
}

// ---- the indexer's answer ----

#[derive(Default)]
struct Item {
    title: String,
    link: String,
    pub_date: String,
    length: i64,
    category: String,
    attrs: Vec<(String, String)>,
}

fn attrs_of(e: &quick_xml::events::BytesStart) -> Vec<(String, String)> {
    e.attributes()
        .flatten()
        .map(|a| {
            let k = a.key.local_name().as_ref().to_string();
            let v = a.normalized_value(quick_xml::XmlVersion::Implicit1_0).map(|v| v.to_string()).unwrap_or_default();
            (k, v)
        })
        .collect()
}

fn attr(a: &[(String, String)], k: &str) -> String {
    a.iter().find(|(n, _)| n == k).map(|(_, v)| v.clone()).unwrap_or_default()
}

fn finish_item(it: Item, out: &mut Vec<Release>) {
    if it.link.is_empty() || it.title.is_empty() {
        return;
    }
    let mut rel = Release { title: it.title, bytes: it.length, category: it.category, ..Default::default() };
    for (name, value) in it.attrs {
        match name.as_str() {
            "size" => {
                if let Ok(n) = value.parse() {
                    rel.bytes = n;
                }
            }
            "grabs" => rel.grabs = value.parse().unwrap_or(0),
            _ => {}
        }
    }
    if let Ok(t) = chrono::DateTime::parse_from_rfc2822(&it.pub_date) {
        rel.posted = t.format("%Y-%m-%d").to_string();
    }
    rel.id = super::hex8(it.link.as_bytes());
    rel.link = it.link;
    out.push(rel);
}

fn push_text(path: &[String], item: Option<&mut Item>, text: &str) {
    let Some(it) = item else { return };
    if path.len() != 4 {
        return;
    }
    match path[3].as_str() {
        "title" => it.title.push_str(text),
        "link" => it.link.push_str(text),
        "pubDate" => it.pub_date.push_str(text),
        "category" => it.category.push_str(text),
        _ => {}
    }
}

/// Reads a Newznab search answer (RSS); an <error code=… description=…/> answer is an error.
pub fn parse_newznab(body: &[u8]) -> Result<Vec<Release>, String> {
    use quick_xml::events::Event;
    let body = String::from_utf8_lossy(body);
    let mut r = quick_xml::Reader::from_str(&body);
    r.config_mut().allow_dangling_amp = true; // a bare & in a title mustn't lose the whole answer
    let mut path: Vec<String> = Vec::new();
    let mut out = Vec::new();
    let mut item: Option<Item> = None;
    let mut saw_root = false;
    loop {
        let ev = r.read_event().map_err(|e| format!("unreadable answer: {e}"))?;
        match ev {
            Event::Start(ref e) | Event::Empty(ref e) => {
                let empty = matches!(ev, Event::Empty(_));
                let name = e.local_name().as_ref().to_string();
                if !saw_root {
                    saw_root = true;
                    if name == "error" {
                        let a = attrs_of(e);
                        return Err(format!("indexer error {}: {}", attr(&a, "code"), attr(&a, "description")));
                    }
                }
                let depth = path.len();
                if depth == 2 && name == "item" && path[1] == "channel" {
                    item = Some(Item::default());
                    if empty {
                        finish_item(item.take().unwrap(), &mut out);
                    }
                } else if depth == 3
                    && let Some(it) = item.as_mut()
                {
                    let a = attrs_of(e);
                    match name.as_str() {
                        "enclosure" => it.length = attr(&a, "length").trim().parse().unwrap_or(0),
                        "attr" => it.attrs.push((attr(&a, "name"), attr(&a, "value"))),
                        // a field met again starts over, as Go's decoder does
                        "title" => it.title.clear(),
                        "link" => it.link.clear(),
                        "pubDate" => it.pub_date.clear(),
                        "category" => it.category.clear(),
                        _ => {}
                    }
                }
                if !empty {
                    path.push(name);
                }
            }
            Event::End(_) => {
                if path.len() == 3
                    && path[2] == "item"
                    && let Some(it) = item.take()
                {
                    finish_item(it, &mut out);
                }
                path.pop();
            }
            Event::Text(ref t) => push_text(&path, item.as_mut(), t.as_ref()),
            Event::CData(ref t) => push_text(&path, item.as_mut(), t.as_ref()),
            // &amp; and the like come on their own, not in the text around them (every link has some)
            Event::GeneralRef(ref t) => {
                if let Ok(Some(c)) = t.resolve_char_ref() {
                    push_text(&path, item.as_mut(), c.encode_utf8(&mut [0; 4]));
                } else if let Some(text) = quick_xml::escape::resolve_predefined_entity(t.as_ref()) {
                    push_text(&path, item.as_mut(), text);
                }
            }
            Event::Eof => break,
            _ => {}
        }
    }
    if !saw_root {
        return Err("unreadable answer: EOF".into());
    }
    Ok(out)
}

// ---- serving ----

/// POST /music/fetch?id=<copy>[&album=<MusicBrainz id>]: the album's other matching copies are lined
/// up behind the chosen one, in case it fails.
pub async fn serve_fetch(State(app): State<crate::App>, req: Request) -> Response {
    let f = &app.fetcher;
    if f.torbox_key.is_empty() {
        return json_error(StatusCode::SERVICE_UNAVAILABLE, "no_torbox_key", "Add the TorBox key in the Media Hub's settings");
    }
    let (id, key) = (query_value(&req, "id"), query_value(&req, "album"));
    let (rel, album, existing) = {
        let s = f.state.lock().unwrap();
        (s.found.get(&id).cloned(), s.albums.get(&key).cloned(), s.fetches.get(&key).cloned())
    };
    if let Some(existing) = existing
        && existing.state != "failed"
    {
        return json_no_store(&existing.public()); // already being got (or got): not twice
    }
    let (Some(rel), Some(album)) = (rel, album) else {
        return json_error(StatusCode::NOT_FOUND, "unknown_release", "Open it again: that result has expired");
    };
    let mut fe = Fetch {
        id: key.clone(),
        title: format!("{} – {}", album.artist, album.title),
        album: Some(album.clone()),
        state: "sending".into(),
        started: GoTime::now(),
        updated: GoTime::now(),
        copies: vec![CopyRef { title: rel.title.clone(), link: rel.link.clone() }],
        ..Default::default()
    };
    let all: Vec<Release> = f.state.lock().unwrap().found.values().cloned().collect();
    for other in super::matching::match_copies(&album, &all) {
        if other.id != rel.id && fe.copies.len() < 4 {
            fe.copies.push(CopyRef { title: other.title, link: other.link });
        }
    }
    fe.tries = fe.copies.len();
    let answer = fe.public();
    let spares = fe.copies.len() - 1;
    f.state.lock().unwrap().fetches.insert(key.clone(), fe);
    f.save();
    crate::event!("music_fetch_started", "title" => answer.title.as_str(), "copy" => rel.title.as_str(), "bytes" => rel.bytes, "spares" => spares);
    tokio::spawn(app.fetcher.clone().run(key));
    json_no_store(&answer)
}

pub async fn serve_fetches(State(app): State<crate::App>) -> Response {
    let mut list: Vec<Fetch> = app.fetcher.state.lock().unwrap().fetches.values().map(Fetch::public).collect();
    list.sort_by_key(|a| std::cmp::Reverse(a.started));
    json_no_store(&serde_json::json!({ "fetches": list }))
}

// ---- helpers ----

/// A file's place inside its download, without the download's own top folder, each part made safe
/// ("Release/CD1/01 Song.flac" -> "CD1/01 Song.flac").
pub fn inner_path(name: &str) -> PathBuf {
    let name = name.replace('\\', "/");
    let mut parts: Vec<&str> = name.split('/').collect();
    if parts.len() > 1 {
        parts.remove(0);
    }
    parts.iter().map(|p| safe_name(p)).collect()
}

fn base_name(name: &str) -> String {
    name.replace('\\', "/").rsplit('/').next().unwrap_or("").to_string()
}

/// A folder and every folder under it.
fn dirs_under(dir: &Path) -> Vec<PathBuf> {
    let mut out = vec![dir.to_path_buf()];
    let mut i = 0;
    while i < out.len() {
        if let Ok(entries) = std::fs::read_dir(&out[i]) {
            let mut sub: Vec<PathBuf> = entries.flatten().filter(|e| e.file_type().is_ok_and(|t| t.is_dir())).map(|e| e.path()).collect();
            sub.sort();
            out.extend(sub);
        }
        i += 1;
    }
    out
}

fn has_audio(dir: &Path) -> bool {
    std::fs::read_dir(dir)
        .map(|es| es.flatten().any(|e| e.file_type().is_ok_and(|t| !t.is_dir()) && is_audio(&e.file_name().to_string_lossy())))
        .unwrap_or(false)
}

/// The MusicBrainz id of the album in a folder, from the album.json beside its songs.
fn album_of(folder: &Path) -> Option<String> {
    dirs_under(folder)
        .iter()
        .filter(|d| has_audio(d))
        .find_map(|d| crate::hub::read_json::<AlbumInfo>(&d.join(super::ALBUM_FILE)))
        .map(|a| a.id)
        .filter(|id| !id.is_empty())
}

/// Every song under a folder: its place inside it, its disc, number and title.
fn songs_in(folder: &Path) -> Vec<(PathBuf, i64, i64, String)> {
    let mut out = Vec::new();
    for dir in dirs_under(folder) {
        let Ok(entries) = std::fs::read_dir(&dir) else { continue };
        for e in entries.flatten() {
            let name = e.file_name().to_string_lossy().to_string();
            let (path, Ok(info)) = (e.path(), e.metadata()) else { continue };
            let Some(format) = super::format_of(&super::ext_of(&name)).filter(|_| info.is_file()) else { continue };
            let Ok(place) = path.strip_prefix(folder).map(PathBuf::from) else { continue };
            let rel = place.to_string_lossy().replace('\\', "/");
            let t = super::describe_track(&path, &rel, "", format, info.len() as i64, None);
            out.push((place, t.disc.max(1), t.track, super::fold_words(&t.title)));
        }
    }
    out.sort();
    out
}

/// Moves the songs `to` doesn't have from `from`, each to the same place inside it (with that
/// folder's album.json and cover if it has none). How many were moved.
fn fill_in(from: &Path, to: &Path) -> std::io::Result<usize> {
    let have = songs_in(to);
    let mut moved = 0;
    for (place, disc, number, title) in songs_in(from) {
        // Another copy of the album can spell a title its own way: the same number is the same song.
        let here = |(_, d, n, t): &(PathBuf, i64, i64, String)| *d == disc && (*t == title || (number > 0 && *n == number));
        if have.iter().any(here) || to.join(&place).exists() {
            continue;
        }
        let (source, target) = (from.join(&place), to.join(&place));
        if let (Some(source_dir), Some(target_dir)) = (source.parent(), target.parent()) {
            std::fs::create_dir_all(target_dir)?;
            for e in std::fs::read_dir(source_dir)?.flatten() {
                let beside = target_dir.join(e.file_name());
                let name = e.file_name().to_string_lossy().to_string();
                if (name == super::ALBUM_FILE || cover_name(&name)) && !beside.exists() {
                    std::fs::copy(e.path(), beside)?;
                }
            }
        }
        std::fs::rename(source, target)?;
        moved += 1;
    }
    Ok(moved)
}

fn has_picture(dir: &Path) -> bool {
    std::fs::read_dir(dir)
        .map(|es| es.flatten().any(|e| e.file_type().is_ok_and(|t| !t.is_dir()) && cover_name(&e.file_name().to_string_lossy())))
        .unwrap_or(false)
}

static UNSAFE_NAME: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[^\p{L}\p{N} ._\-()\[\]&',!]+").unwrap());

/// A release or file name made safe as one folder or file name.
pub fn safe_name(name: &str) -> String {
    let name = UNSAFE_NAME.replace_all(name, "_");
    let mut name = name.trim().trim_matches(['.', ' ']).to_string();
    if name.is_empty() {
        name = "download".into();
    }
    if name.len() > 150 {
        let mut cut = 150;
        while !name.is_char_boundary(cut) {
            cut -= 1;
        }
        name.truncate(cut);
    }
    name
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn newznab_links_keep_their_ampersands() {
        let body = br#"<rss><channel><item><title>A &amp; B &#233; & C</title><link>https://x.test/get?a=1&amp;b=2</link>
            <attr name="size" value="7"/></item></channel></rss>"#;
        let out = parse_newznab(body).unwrap();
        assert_eq!((out[0].title.as_str(), out[0].link.as_str(), out[0].bytes), ("A & B é & C", "https://x.test/get?a=1&b=2", 7));
    }

    fn write(path: PathBuf, text: &str) {
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(path, text).unwrap();
    }

    #[test]
    fn an_album_got_again_brings_only_its_missing_songs() {
        let tmp = std::env::temp_dir().join(format!("media-hub-fill-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&tmp);
        let (from, to) = (tmp.join("from"), tmp.join("to"));
        for name in ["01 - One.mp3", "02 - Two.mp3", "03 - Three (Remastered).mp3"] {
            write(from.join(name), "new");
        }
        write(from.join("cover.jpg"), "new");
        write(to.join("01 - One.mp3"), "old");
        write(to.join("03 - Three.mp3"), "old");
        write(to.join(super::super::ALBUM_FILE), r#"{"id":"mb-1","title":"T","artist":"A"}"#);
        assert_eq!(album_of(&to).as_deref(), Some("mb-1"));
        assert_eq!(album_of(&from), None);
        assert_eq!(fill_in(&from, &to).unwrap(), 1);
        let mut names: Vec<String> =
            std::fs::read_dir(&to).unwrap().flatten().map(|e| e.file_name().to_string_lossy().to_string()).collect();
        names.sort();
        assert_eq!(names, ["01 - One.mp3", "02 - Two.mp3", "03 - Three.mp3", "album.json", "cover.jpg"]);
        assert_eq!(std::fs::read_to_string(to.join("01 - One.mp3")).unwrap(), "old");
        std::fs::remove_dir_all(&tmp).unwrap();
    }
}

//! Taking songs out of the library for good: their files, small copies and waveforms, and a folder
//! once only pictures and album.json are left in it.
//!
//! - POST /music/remove, JSON {"ids":[…]} (track ids from /music/library.json). Answers
//!   {"removed":[…],"failed":n} once the library has been looked at again. An id the library doesn't
//!   have counts as removed, so asking twice is fine.
//!
//! A song taken off an album that still has others is remembered (music-removed.json) and listed in
//! /music/library.json under "removed", so every app can show where it was. It's forgotten once the
//! song is back, or when the album's last song is removed.
//!
//! It must be sent as application/json: a web page open on the home network can't send that here
//! without asking first, and the hub never says yes.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Instant;

use axum::extract::{Request, State};
use axum::http::{StatusCode, header};
use axum::response::Response;
use serde::{Deserialize, Serialize};

use super::{ALBUM_FILE, Library, Track, ext_of, fold_words, json_error, mobile, wave};
use crate::hub::{json_no_store, write_json};

pub const REMOVED_FILE: &str = "music-removed.json";

/// A song that was on an album: what an app needs to show its place, and nothing to play.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct RemovedSong {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub album_artist: String,
    pub album: String,
    pub track: i64,
    pub disc: i64,
}

impl RemovedSong {
    fn of(t: &Track) -> RemovedSong {
        RemovedSong {
            id: t.id.clone(),
            title: t.title.clone(),
            artist: t.artist.clone(),
            album_artist: t.album_artist.clone(),
            album: t.album.clone(),
            track: t.track,
            disc: t.disc,
        }
    }

    fn album_key(&self) -> String {
        album_key(&self.album_artist, &self.artist, &self.album)
    }

    /// Whether [t], on the same album, is this song: the same file, or the same place on the album (by
    /// title when a number is missing: an album can have two songs of one name).
    fn is_back_as(&self, t: &Track) -> bool {
        self.id == t.id
            || (self.disc.max(1) == t.disc.max(1)
                && if self.track > 0 && t.track > 0 {
                    self.track == t.track
                } else {
                    fold_words(&self.title) == fold_words(&t.title)
                })
    }
}

/// Which album a song is on, as the app groups them: the album's artist (else the song's) and its name.
fn album_key(album_artist: &str, artist: &str, album: &str) -> String {
    let artist = if album_artist.is_empty() { artist } else { album_artist };
    format!("{}|{}", fold_words(artist), fold_words(album))
}

fn album_of(t: &Track) -> String {
    album_key(&t.album_artist, &t.artist, &t.album)
}

pub struct Removed {
    pub ids: Vec<String>,
    pub failed: usize,
    /// Where the removed songs were, inside the music folder ("Artist/Album (Year)/01 Song.flac").
    pub places: Vec<String>,
}

impl Library {
    /// Deletes these songs' files. The listing is read again after.
    pub fn remove(&self, ids: &[String]) -> Removed {
        let mut out = Removed { ids: Vec::new(), failed: 0, places: Vec::new() };
        let mut deleted = Vec::new();
        {
            let _one = self.scanning.lock().unwrap(); // not while a scan is reading them
            for id in ids {
                let Some(t) = self.track(id) else {
                    out.ids.push(id.clone());
                    continue;
                };
                if let Err(e) = std::fs::remove_file(&t.path)
                    && e.kind() != std::io::ErrorKind::NotFound
                {
                    crate::event!("music_remove_failed", "track" => id.as_str(), "error" => e.to_string());
                    out.failed += 1;
                    continue;
                }
                // A song got again in the same place has the same id: nothing of this one may be left.
                let _ = std::fs::remove_file(wave::path(&self.waves, id));
                let _ = std::fs::remove_file(mobile::path(&self.mobiles, id));
                self.not_worth_it.lock().unwrap().remove(id);
                if let Ok(rel) = t.path.strip_prefix(&self.dir) {
                    out.places.push(rel.to_string_lossy().replace('\\', "/"));
                }
                out.ids.push(id.clone());
                self.tidy(t.path.parent());
                deleted.push(t);
            }
            self.remember(&deleted);
        }
        self.scan();
        out
    }

    /// Keeps the places of songs just deleted, on albums that still have songs; an album with none left is
    /// forgotten whole.
    fn remember(&self, deleted: &[Arc<Track>]) {
        if deleted.is_empty() {
            return;
        }
        let ids: HashSet<&str> = deleted.iter().map(|t| t.id.as_str()).collect();
        let left: HashSet<String> = self.tracks().iter().filter(|t| !ids.contains(t.id.as_str())).map(|t| album_of(t)).collect();
        let emptied: HashSet<String> = deleted.iter().map(|t| album_of(t)).filter(|a| !left.contains(a)).collect();
        let mut gone = self.gone.lock().unwrap();
        gone.retain(|s| !ids.contains(s.id.as_str()) && !emptied.contains(&s.album_key()));
        gone.extend(deleted.iter().filter(|t| !t.album.is_empty() && left.contains(&album_of(t))).map(|t| RemovedSong::of(t)));
        self.save_gone(&gone);
    }

    /// The removed songs to list beside these tracks. A song that's back is forgotten; one whose album
    /// isn't here (the music folder may just be unreadable) is only left out.
    pub(super) fn removed_from(&self, tracks: &[Track]) -> Vec<RemovedSong> {
        let mut gone = self.gone.lock().unwrap();
        if gone.is_empty() {
            return Vec::new();
        }
        let mut albums: HashMap<String, Vec<&Track>> = HashMap::new();
        for t in tracks {
            albums.entry(album_of(t)).or_default().push(t);
        }
        let before = gone.len();
        gone.retain(|s| !albums.get(&s.album_key()).is_some_and(|songs| songs.iter().any(|t| s.is_back_as(t))));
        if gone.len() != before {
            self.save_gone(&gone);
        }
        gone.iter().filter(|s| albums.contains_key(&s.album_key())).cloned().collect()
    }

    fn save_gone(&self, gone: &[RemovedSong]) {
        if let Err(e) = write_json(&self.gone_file, gone, 0o600) {
            logf!("music: saving the removed songs: {e}");
        }
    }

    /// Deletes a folder with nothing but leftovers in it, then the one it was in, up to the music folder.
    fn tidy(&self, folder: Option<&Path>) {
        let mut folder = folder.map(PathBuf::from);
        while let Some(dir) = folder {
            if dir == self.dir || !dir.starts_with(&self.dir) || !only_leftovers(&dir) {
                return;
            }
            if let Err(e) = std::fs::remove_dir_all(&dir) {
                logf!("music: {e}");
                return;
            }
            folder = dir.parent().map(PathBuf::from);
        }
    }
}

/// Only pictures and album.json in it, and in every folder under it. Anything else, or a folder that
/// can't be read, and it's kept.
fn only_leftovers(dir: &Path) -> bool {
    let Ok(entries) = std::fs::read_dir(dir) else { return false };
    for e in entries {
        let Ok(e) = e else { return false };
        let Ok(kind) = e.file_type() else { return false };
        let name = e.file_name().to_string_lossy().to_string();
        let fine = if kind.is_dir() {
            only_leftovers(&e.path())
        } else {
            name == ALBUM_FILE || matches!(ext_of(&name).as_str(), "jpg" | "jpeg" | "png")
        };
        if !fine {
            return false;
        }
    }
    true
}

pub async fn serve_remove(State(app): State<crate::App>, req: Request) -> Response {
    #[derive(Deserialize)]
    struct Ask {
        ids: Vec<String>,
    }
    let is_json = req
        .headers()
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v.split(';').next().unwrap_or("").trim().eq_ignore_ascii_case("application/json"));
    let bad = || json_error(StatusCode::BAD_REQUEST, "bad_request", "Say which songs to remove");
    if !is_json {
        return bad();
    }
    let Ok(body) = axum::body::to_bytes(req.into_body(), 1 << 20).await else { return bad() };
    let Ok(ask) = serde_json::from_slice::<Ask>(&body) else { return bad() };
    if ask.ids.is_empty() {
        return bad();
    }
    let mut seen = HashSet::new();
    let ids: Vec<String> = ask.ids.into_iter().filter(|id| seen.insert(id.clone())).collect();
    // All in one piece that runs to its end: a phone that loses its connection halfway asks again, and
    // by then the songs are gone, so nothing would be left to tell the fetcher.
    let work = move || {
        let start = Instant::now();
        let out = app.music.remove(&ids);
        app.fetcher.forget_removed(&out.places);
        crate::event!("music_removed", "songs" => out.places.len(), "failed" => out.failed, "ms" => start.elapsed().as_millis() as u64);
        out
    };
    let Ok(out) = tokio::task::spawn_blocking(work).await else {
        return json_error(StatusCode::INTERNAL_SERVER_ERROR, "remove_failed", "The hub couldn't remove it");
    };
    if out.ids.is_empty() {
        return json_error(StatusCode::INTERNAL_SERVER_ERROR, "remove_failed", "The hub couldn't delete the files");
    }
    json_no_store(&serde_json::json!({ "removed": out.ids, "failed": out.failed }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_removed_song_keeps_its_place_until_its_back_or_the_album_is_gone() {
        let root = std::env::temp_dir().join(format!("media-hub-removed-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let album = root.join("music/A/T (2000)");
        let put = |name: &str| {
            std::fs::create_dir_all(&album).unwrap();
            std::fs::write(album.join(name), "x").unwrap();
        };
        ["01 - Skit.mp3", "02 - Two.mp3", "03 - Skit.mp3"].map(put);
        let lib = Library::open(&root);
        let id = |title: &str, track: i64| lib.tracks().iter().find(|t| t.title == title && t.track == track).unwrap().id.clone();
        let listed = |lib: &Library| {
            let v: serde_json::Value = serde_json::from_slice(&lib.listing.read().unwrap().json).unwrap();
            let gone = v["removed"].as_array().cloned().unwrap_or_default();
            gone.iter().map(|s| s["track"].as_i64().unwrap()).collect::<Vec<_>>()
        };

        lib.remove(&[id("Skit", 1), id("Two", 2)]);
        assert_eq!((lib.tracks().len(), listed(&lib)), (1, vec![1, 2]));
        assert_eq!(listed(&Library::open(&root)), [1, 2]); // after a restart too

        put("02 - Two (Remastered).mp3"); // got again under another name
        lib.scan();
        assert_eq!(listed(&lib), [1]);

        let rest: Vec<String> = lib.tracks().iter().map(|t| t.id.clone()).collect();
        lib.remove(&rest);
        put("02 - Two.mp3"); // the album got again starts clean
        lib.scan();
        assert_eq!((lib.tracks().len(), listed(&lib)), (1, vec![]));
        std::fs::remove_dir_all(&root).unwrap();
    }
}

//! Taking songs out of the library for good: their files, small copies and waveforms, and a folder
//! once only pictures and album.json are left in it.
//!
//! - POST /music/remove, JSON {"ids":[…]} (track ids from /music/library.json). Answers
//!   {"removed":[…],"failed":n} once the library has been looked at again. An id the library doesn't
//!   have counts as removed, so asking twice is fine.
//!
//! It must be sent as application/json: a web page open on the home network can't send that here
//! without asking first, and the hub never says yes.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::time::Instant;

use axum::extract::{Request, State};
use axum::http::{StatusCode, header};
use axum::response::Response;
use serde::Deserialize;

use super::{ALBUM_FILE, Library, ext_of, json_error, mobile, wave};
use crate::hub::json_no_store;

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
            }
        }
        self.scan();
        out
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

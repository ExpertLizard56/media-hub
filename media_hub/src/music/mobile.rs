//! Small copies for phones away from home: a track over 320 kbps (FLAC, WAV, big MP3s) also gets a
//! 192 kbps AAC copy in music-mobile/<id>.m4a, made with ffmpeg; the app asks for it with
//! ?quality=mobile. A copy that isn't at least a quarter smaller is thrown away and not tried again.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};

use super::{Library, Track};

const OVER: i64 = 320_000 / 8;

pub fn needs(t: &Track, not_worth_it: &HashSet<String>) -> bool {
    if not_worth_it.contains(&t.id) {
        return false;
    }
    t.duration_ms > 0 && t.bytes * 1000 / t.duration_ms > OVER
}

pub fn path(dir: &Path, id: &str) -> PathBuf {
    dir.join(format!("{id}.m4a"))
}

pub fn size(dir: &Path, id: &str) -> i64 {
    std::fs::metadata(path(dir, id)).map(|m| m.len() as i64).unwrap_or(0)
}

impl Library {
    pub fn convert_mobile(&self) {
        if !super::wave::have_ffmpeg() {
            logf!("music: no ffmpeg, so no small copies");
            return;
        }
        if let Err(e) = std::fs::create_dir_all(&self.mobiles) {
            logf!("music: {e}");
            return;
        }
        let tracks = self.tracks();
        let skip = self.not_worth_it.lock().unwrap().clone();
        let mut wanted = HashSet::new();
        let mut todo = Vec::new();
        for t in &tracks {
            if !needs(t, &skip) {
                continue;
            }
            wanted.insert(format!("{}.m4a", t.id));
            let stale = match std::fs::metadata(path(&self.mobiles, &t.id)).and_then(|m| m.modified()) {
                Ok(made) => t.modified.is_some_and(|m| made < m),
                Err(_) => true,
            };
            if stale {
                todo.push(t.clone());
            }
        }
        if let Ok(entries) = std::fs::read_dir(&self.mobiles) {
            for e in entries.flatten() {
                if !wanted.contains(&*e.file_name().to_string_lossy()) {
                    let _ = std::fs::remove_file(e.path());
                }
            }
        }
        if todo.is_empty() {
            return;
        }
        let start = Instant::now();
        let (mut made, mut failed) = (0, 0);
        for t in &todo {
            match self.make_mobile(t) {
                Ok(()) => made += 1,
                Err(e) => {
                    failed += 1;
                    logf!("music: small copy of {}: {e}", t.path.display());
                }
            }
        }
        crate::event!("music_mobile_made", "made" => made, "failed" => failed, "s" => start.elapsed().as_secs());
        crate::memory::log("after_small_copies");
        self.scan(); // list the new copies
    }

    fn make_mobile(&self, t: &Track) -> Result<(), String> {
        let fin = path(&self.mobiles, &t.id);
        let temp = PathBuf::from(format!("{}.part.m4a", fin.display()));
        let result = run_with_timeout(
            Command::new("nice")
                .args(["-n", "19", "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i"])
                .arg(&t.path)
                .args(["-vn", "-map_metadata", "-1", "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart"])
                .arg(&temp),
            Duration::from_secs(600),
        );
        crate::memory::drop_cache(&t.path);
        crate::memory::drop_cache(&temp);
        if let Err(e) = result {
            let _ = std::fs::remove_file(&temp);
            return Err(e);
        }
        if let Ok(st) = std::fs::metadata(&temp)
            && st.len() as i64 > t.bytes * 3 / 4
        {
            let _ = std::fs::remove_file(&temp);
            self.not_worth_it.lock().unwrap().insert(t.id.clone());
            crate::event!("music_mobile_not_smaller", "track" => t.id.as_str(), "original" => t.bytes, "copy" => st.len());
            return Ok(());
        }
        std::fs::rename(&temp, &fin).map_err(|e| e.to_string())
    }
}

/// Runs a command, killing it after `limit`; an error carries its output, as Go's convertError did.
fn run_with_timeout(cmd: &mut Command, limit: Duration) -> Result<(), String> {
    let child = cmd.stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped()).spawn().map_err(|e| e.to_string())?;
    let pid = child.id();
    let (done_tx, done_rx) = std::sync::mpsc::channel::<()>();
    let killer = std::thread::spawn(move || {
        if done_rx.recv_timeout(limit).is_err() {
            let _ = Command::new("kill").arg("-9").arg(pid.to_string()).status();
        }
    });
    let out = child.wait_with_output();
    let _ = done_tx.send(());
    let _ = killer.join();
    let out = out.map_err(|e| e.to_string())?;
    if out.status.success() {
        return Ok(());
    }
    let mut text = String::from_utf8_lossy(&out.stdout).to_string();
    text.push_str(&String::from_utf8_lossy(&out.stderr));
    Err(format!("{}: {}", out.status, text.trim()))
}

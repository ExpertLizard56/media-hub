//! The waveform progress bar's shape: 160 bars, one byte each (0-255, loudness), in
//! music-waves/<id>.wave; made once per track with ffmpeg (8 kHz mono, RMS per bar).

use std::collections::HashSet;
use std::io::{BufReader, Read};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant, UNIX_EPOCH};

use super::{Library, Track};

pub const BARS: usize = 160;
const RATE: i64 = 8000;

pub fn path(dir: &Path, id: &str) -> PathBuf {
    dir.join(format!("{id}.wave"))
}

/// When the track's shape was made (unix seconds), 0 if it hasn't been.
pub fn made(dir: &Path, id: &str) -> i64 {
    match std::fs::metadata(path(dir, id)) {
        Ok(st) if st.len() == BARS as u64 => st
            .modified()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0),
        _ => 0,
    }
}

pub fn have_ffmpeg() -> bool {
    Command::new("ffmpeg").arg("-version").stdout(Stdio::null()).stderr(Stdio::null()).status().is_ok()
}

impl Library {
    pub fn make_waves(&self) {
        if !have_ffmpeg() || std::fs::create_dir_all(&self.waves).is_err() {
            return;
        }
        let tracks = self.tracks();
        let wanted: HashSet<String> = tracks.iter().map(|t| format!("{}.wave", t.id)).collect();
        let todo: Vec<_> = tracks.iter().filter(|t| !t.has_wave).cloned().collect();
        if let Ok(entries) = std::fs::read_dir(&self.waves) {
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
            let result = wave_of(t).and_then(|bars| std::fs::write(path(&self.waves, &t.id), bars).map_err(|e| e.to_string()));
            match result {
                Ok(()) => made += 1,
                Err(e) => {
                    failed += 1;
                    crate::event!("music_wave_failed", "track" => t.id.as_str(), "error" => e);
                }
            }
        }
        crate::event!("music_waves_made", "made" => made, "failed" => failed, "s" => start.elapsed().as_secs());
        crate::memory::log("after_waves");
        self.scan();
    }
}

fn wave_of(t: &Track) -> Result<Vec<u8>, String> {
    let mut child = Command::new("nice")
        .args(["-n", "19", "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-i"])
        .arg(&t.path)
        .args(["-vn", "-ac", "1", "-ar", "8000", "-f", "s16le", "-"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| e.to_string())?;
    let out = child.stdout.take().unwrap();
    // Five minutes at most: a stuck ffmpeg is killed.
    let pid = child.id();
    let (done_tx, done_rx) = std::sync::mpsc::channel::<()>();
    let killer = std::thread::spawn(move || {
        if done_rx.recv_timeout(Duration::from_secs(300)).is_err() {
            let _ = Command::new("kill").arg("-9").arg(pid.to_string()).status();
        }
    });
    let measured = measure(BufReader::with_capacity(64 << 10, out), t.duration_ms);
    let status = child.wait();
    let _ = done_tx.send(());
    let _ = killer.join();
    crate::memory::drop_cache(&t.path);
    let peaks = measured?;
    match status {
        Ok(s) if s.success() => Ok(scale_bars(&peaks)),
        Ok(s) => Err(s.to_string()),
        Err(e) => Err(e.to_string()),
    }
}

/// The loudness (RMS) of each of the 160 parts of a track, from 16-bit little-endian samples.
pub fn measure(mut r: impl Read, duration_ms: i64) -> Result<Vec<f64>, String> {
    let total = duration_ms * RATE / 1000;
    if total <= 0 {
        return Err("length unknown".into());
    }
    let per_bar = total as f64 / BARS as f64;
    let mut sums = [0f64; BARS];
    let mut counts = [0f64; BARS];
    let mut buf = vec![0u8; 64 << 10];
    let mut n: i64 = 0;
    let mut odd: Option<u8> = None;
    loop {
        let got = match r.read(&mut buf) {
            Ok(0) => break,
            Ok(g) => g,
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e.to_string()),
        };
        let mut i = 0;
        let mut sample = |lo: u8, hi: u8| {
            let v = i16::from_le_bytes([lo, hi]) as f64;
            let bar = ((n as f64 / per_bar) as usize).min(BARS - 1);
            sums[bar] += v * v;
            counts[bar] += 1.0;
            n += 1;
        };
        if let Some(lo) = odd.take() {
            sample(lo, buf[0]);
            i = 1;
        }
        while i + 1 < got {
            sample(buf[i], buf[i + 1]);
            i += 2;
        }
        if i < got {
            odd = Some(buf[i]);
        }
    }
    Ok((0..BARS).map(|i| if counts[i] > 0.0 { (sums[i] / counts[i]).sqrt() } else { 0.0 }).collect())
}

pub fn scale_bars(peaks: &[f64]) -> Vec<u8> {
    let top = peaks.iter().cloned().fold(0.0, f64::max);
    if top == 0.0 {
        return vec![0; peaks.len()];
    }
    peaks.iter().map(|p| (p / top * 255.0).round() as u8).collect()
}

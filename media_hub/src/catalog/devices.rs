//! Device finds (the record keeper cog): what each streaming box and the TV it feeds can play.
//! Two halves, joined per box:
//! - device-facts.json, written by the PC's "Device facts.ps1" over adb: hardware decoders, the TV's HDR
//!   support (EDID), the HDR/frame-rate settings, the box's IP, the sound path.
//! - what the plays showed: plays.jsonl (engine, decoder, started, start time, display mode) and
//!   audio.jsonl (the audio format each minute went out as).
//!
//! Served at GET /catalog/devices and /catalog/device/{box or ip} (home only), and written to devices.json
//! in the catalog folder for the Sorter (it can match a request's client IP to a box). Fields are only added.

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::extract::{Path as UrlPath, Request, State};
use axum::response::Response;
use chrono::{DateTime, Local};
use serde::{Deserialize, Serialize};
use serde_json::Value;

use super::files::{decode, inputs_sig, parse_time, read_lines};
use super::record::median;
use super::{is_zero_f, write_catalog_json};
use crate::hub::{GoTime, null_default};

pub const DEVICE_INPUTS: [&str; 3] = ["device-facts.json", "plays.jsonl", "audio.jsonl"];

#[derive(Serialize, Debug, Clone)]
pub struct DeviceRecords {
    pub updated: GoTime,
    #[serde(rename = "facts_time", skip_serializing_if = "String::is_empty")]
    pub facts: String, // when the PC last read the boxes
    pub devices: Vec<DeviceRecord>,
}

/// Plays of one kind (a decoder, an engine) and how they went.
#[derive(Serialize, Debug, Clone, Default)]
pub struct Tally {
    pub plays: i64,
    pub started: i64,
    pub failed: i64,
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct DeviceSeen {
    pub apps: BTreeMap<String, i64>, // every recorded play by app; the rest counts Stremio's only
    pub plays: i64,
    pub started: i64,
    pub failed: i64,
    pub stalled: i64,
    #[serde(rename = "start_s_median", skip_serializing_if = "is_zero_f")]
    pub start_median: f64,
    pub last_play: GoTime,
    pub decoders: BTreeMap<String, Tally>,
    pub engines: BTreeMap<String, Tally>,
    pub displays: BTreeMap<String, i64>,      // display mode during plays -> plays
    pub audio_formats: BTreeMap<String, i64>, // format the box sent -> minutes
    pub audio_to_tv: BTreeMap<String, i64>,   // what reached the TV -> minutes
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct DeviceCanPlay {
    pub video: Vec<String>, // hardware video decoders
    pub hdr: Vec<String>,   // what the TV shows (the Fire TV: its own panel)
    pub audio: Vec<String>, // decoded on the box (hardware, or Stremio's ffmpeg)
    #[serde(skip_serializing_if = "String::is_empty")]
    pub audio_out: String, // the box's surround setting (device facts): stereo PCM or bitstream
    pub audio_to_tv: Vec<String>, // formats seen going out undecoded (none when the box is set to stereo PCM)
    pub proven: Vec<String>,      // decoders with at least one started play here
    pub failed_only: Vec<String>, // decoders tried here that never started
}

#[derive(Serialize, Debug, Clone, Default)]
pub struct DeviceRecord {
    #[serde(rename = "box")]
    pub box_: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub name: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub ip: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub facts: Option<Value>, // device-facts.json entry as written
    pub seen: DeviceSeen,
    pub can_play: DeviceCanPlay,
    #[serde(skip)]
    starts: Vec<f64>,
}

pub struct DeviceTrack {
    pub dir: PathBuf,
    pub now: fn() -> DateTime<Local>,
    built: Mutex<(String, Option<Arc<DeviceRecords>>)>,
}

impl DeviceTrack {
    pub fn new(dir: &Path) -> DeviceTrack {
        DeviceTrack { dir: dir.to_path_buf(), now: Local::now, built: Mutex::new((String::new(), None)) }
    }

    pub fn keep_written(self: Arc<Self>) {
        std::thread::spawn(move || {
            loop {
                self.get();
                std::thread::sleep(Duration::from_secs(60));
            }
        });
    }

    pub fn get(&self) -> Arc<DeviceRecords> {
        let sig = inputs_sig(&self.dir, &DEVICE_INPUTS);
        let mut b = self.built.lock().unwrap();
        if let Some(r) = &b.1
            && b.0 == sig
        {
            return r.clone();
        }
        let r = Arc::new(build_device_records(&self.dir, (self.now)()));
        *b = (sig.clone(), Some(r.clone()));
        if !sig.is_empty()
            && let Err(e) = write_catalog_json(&self.dir.join("devices.json"), &*r)
        {
            crate::event!("devices_write_failed", "error" => e);
        }
        r
    }
}

/// GET /catalog/devices
pub async fn serve_devices(State(app): State<crate::App>, req: Request) -> Response {
    if !crate::access::conn_of(&req).from_home() {
        return crate::hub::not_found();
    }
    crate::hub::json_no_store(&*app.devices.get())
}

/// GET /catalog/device/{box}
pub async fn serve_device(State(app): State<crate::App>, UrlPath(k): UrlPath<String>, req: Request) -> Response {
    if !crate::access::conn_of(&req).from_home() {
        return crate::hub::not_found();
    }
    let k = k.to_lowercase();
    let all = app.devices.get();
    match all.devices.iter().find(|d| d.box_ == k || d.ip == k) {
        Some(d) => crate::hub::json_no_store(d),
        None => crate::hub::not_found(),
    }
}

#[derive(Deserialize, Default, Clone)]
struct DeviceFact {
    #[serde(default, deserialize_with = "null_default", rename = "box")]
    box_: String,
    #[serde(default, deserialize_with = "null_default")]
    name: String,
    #[serde(default, deserialize_with = "null_default")]
    ip: String,
    #[serde(default, deserialize_with = "null_default")]
    video_hw: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    audio_hw: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    audio_sw: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    tv_hdr: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    audio_out: String,
}

/// Android audio HAL format names -> the short codec names device-facts.json uses.
fn hal_codec(hal: &str) -> Option<&'static str> {
    Some(match hal {
        "DOLBY_DIGITAL" | "AC3" => "ac3",
        "DOLBY_DIGITAL_PLUS" | "E_AC3" | "EAC3" => "eac3",
        "DTS" => "dts",
        "DTS_HD" => "dts-hd",
        "DOLBY_TRUEHD" => "truehd",
        "AC4" => "ac4",
        _ => return None,
    })
}

pub fn build_device_records(dir: &Path, now: DateTime<Local>) -> DeviceRecords {
    let mut out = DeviceRecords { updated: GoTime(now.fixed_offset()), facts: String::new(), devices: vec![] };
    let mut by_box: HashMap<String, usize> = HashMap::new();
    let mut facts: HashMap<String, DeviceFact> = HashMap::new();
    let get = |out: &mut DeviceRecords, by_box: &mut HashMap<String, usize>, b: &str| -> usize {
        let b = b.trim().to_lowercase();
        if let Some(i) = by_box.get(&b) {
            return *i;
        }
        out.devices.push(DeviceRecord { box_: b.clone(), ..Default::default() });
        by_box.insert(b, out.devices.len() - 1);
        out.devices.len() - 1
    };

    if let Ok(data) = std::fs::read(dir.join("device-facts.json")) {
        #[derive(Deserialize)]
        struct F {
            #[serde(default, deserialize_with = "null_default")]
            time: String,
            #[serde(default, deserialize_with = "null_default")]
            devices: Vec<Value>,
        }
        let data = data.strip_prefix(b"\xef\xbb\xbf").unwrap_or(&data);
        if let Ok(f) = serde_json::from_slice::<F>(data) {
            out.facts = f.time;
            for raw in f.devices {
                let Some(df) = decode::<DeviceFact>(&raw) else { continue };
                if df.box_.is_empty() {
                    continue;
                }
                let i = get(&mut out, &mut by_box, &df.box_);
                let d = &mut out.devices[i];
                d.name = df.name.clone();
                d.ip = df.ip.clone();
                d.facts = Some(raw);
                facts.insert(d.box_.clone(), df);
            }
        }
    }

    #[derive(Deserialize)]
    struct PlayLine {
        #[serde(default, deserialize_with = "null_default")]
        time: String,
        #[serde(default, deserialize_with = "null_default")]
        app: String,
        #[serde(default, deserialize_with = "null_default", rename = "box")]
        box_: String,
        #[serde(default, deserialize_with = "null_default")]
        ip: String,
        #[serde(default, deserialize_with = "null_default")]
        engine: String,
        #[serde(default, deserialize_with = "null_default")]
        decoder: String,
        #[serde(default)]
        started: Option<bool>,
        #[serde(default)]
        start_s: Option<f64>,
        #[serde(default, deserialize_with = "null_default")]
        rebuffers: i64,
        #[serde(default, deserialize_with = "null_default")]
        display: String,
        #[serde(default, deserialize_with = "null_default")]
        play_time: String,
    }
    let mut seen_play: HashSet<String> = HashSet::new();
    for raw in read_lines(&dir.join("plays.jsonl")) {
        let Some(p) = decode::<PlayLine>(&raw) else { continue };
        let Some(started) = p.started else { continue };
        if p.box_.is_empty() {
            continue;
        }
        let i = get(&mut out, &mut by_box, &p.box_);
        let d = &mut out.devices[i];
        if d.ip.is_empty() {
            d.ip = p.ip.clone();
        }
        if !p.app.is_empty() {
            *d.seen.apps.entry(p.app.clone()).or_default() += 1;
        }
        // Other apps' snapshots are often no play at all (the TV asleep, the engine never opened).
        if !p.app.is_empty() && p.app != "com.stremio.one" {
            continue;
        }
        // A second snapshot of the same play (same box, day and play_time) counts once.
        if !p.play_time.is_empty() {
            let day = p.time.split('T').next().unwrap_or("");
            if !seen_play.insert(format!("{} {} {}", d.box_, day, p.play_time)) {
                continue;
            }
        }
        let s = &mut d.seen;
        s.plays += 1;
        let count = |m: &mut BTreeMap<String, Tally>, k: &str| {
            let k = k.trim();
            if k.is_empty() || k == "never" || k == "none" || k == "unknown" {
                return;
            }
            let t = m.entry(k.to_string()).or_default();
            t.plays += 1;
            if started {
                t.started += 1;
            } else {
                t.failed += 1;
            }
        };
        count(&mut s.engines, &p.engine);
        count(&mut s.decoders, &p.decoder.to_lowercase());
        if started {
            s.started += 1;
            if p.rebuffers >= 3 {
                s.stalled += 1;
            }
            if let Some(st) = p.start_s {
                d.starts.push(st);
            }
            if !p.display.is_empty() {
                *s.displays.entry(p.display.clone()).or_default() += 1;
            }
        } else {
            s.failed += 1;
        }
        if let Some(at) = parse_time(&p.time)
            && at > s.last_play.0
        {
            s.last_play = GoTime(at);
        }
    }

    #[derive(Deserialize)]
    struct AudioLine {
        #[serde(default, deserialize_with = "null_default", rename = "box")]
        box_: String,
        #[serde(default, deserialize_with = "null_default", rename = "hal_format")]
        hal: String,
        #[serde(default, deserialize_with = "null_default")]
        to_tv: String,
    }
    for raw in read_lines(&dir.join("audio.jsonl")) {
        let Some(a) = decode::<AudioLine>(&raw) else { continue };
        if a.box_.is_empty() {
            continue;
        }
        let i = get(&mut out, &mut by_box, &a.box_);
        let d = &mut out.devices[i];
        if !a.hal.is_empty() {
            *d.seen.audio_formats.entry(a.hal).or_default() += 1;
        }
        if !a.to_tv.is_empty() {
            *d.seen.audio_to_tv.entry(a.to_tv).or_default() += 1;
        }
    }

    for d in &mut out.devices {
        d.seen.start_median = median(&d.starts);
        let f = facts.get(&d.box_).cloned().unwrap_or_default();
        let audio: BTreeSet<String> = f.audio_hw.iter().chain(&f.audio_sw).cloned().collect();
        let mut c = DeviceCanPlay {
            video: f.video_hw.clone(),
            hdr: f.tv_hdr.clone(),
            audio: audio.into_iter().collect(),
            audio_out: f.audio_out.clone(),
            ..Default::default()
        };
        if f.audio_out != "stereo PCM" {
            let pass: BTreeSet<&str> = d.seen.audio_formats.keys().filter_map(|h| hal_codec(&h.to_uppercase())).collect();
            c.audio_to_tv = pass.into_iter().map(str::to_string).collect();
        }
        for (k, t) in &d.seen.decoders {
            if t.started > 0 {
                c.proven.push(k.clone());
            } else {
                c.failed_only.push(k.clone());
            }
        }
        d.can_play = c;
    }
    out.devices.sort_by(|a, b| a.box_.cmp(&b.box_));
    out
}

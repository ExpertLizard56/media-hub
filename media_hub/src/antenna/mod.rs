//! Antenna channels, from the HDHomeRun on the home network:
//!
//!   - GET /antenna/lineup.json: the channels the tuner receives, with their broadcast numbers, names
//!     and logos.
//!   - GET /antenna/guide.json: the next day of listings by channel number, from SiliconDust's guide
//!     service (free for HDHomeRun owners; it answers a few hours per request, so it's paged).
//!   - GET /antenna/stream/{number}: the channel as MPEG-TS. Every box on the same channel shares one
//!     tuner: the hub reads the tuner once and passes the stream to each of them.
//!   - GET /antenna/status.json: the HDHomeRun and every stream as they are now (monitor.rs).
//!
//! The HDHomeRun is found by broadcasting on the home network (discover.rs), or set with the hub's
//! hdhomerun option. Nothing here is transcoded.

pub mod discover;
pub mod monitor;
pub mod tsstats;

use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::body::{Body, Bytes};
use axum::extract::{Path, Request, State};
use axum::http::{HeaderValue, StatusCode, header};
use axum::response::{IntoResponse, Response};
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use tokio::sync::{Notify, mpsc};

use crate::eventlog::Field;
use crate::hub::{self, go_float};
use monitor::{SignalStats, TunerStatus};
use tsstats::{TsCounts, TsStats};

/// The guide covers this far ahead.
const GUIDE_HOURS: i64 = 24;
/// Lineup and guide answers are reused for this long.
const LINEUP_TTL: Duration = Duration::from_secs(10 * 60);
const GUIDE_TTL: Duration = Duration::from_secs(30 * 60);
/// A channel nobody's watching keeps its tuner this long, so flicking away and back doesn't tune
/// from scratch.
const LINGER_AFTER_LAST: Duration = Duration::from_secs(5);
/// What a box that joins a channel already playing gets first, so it starts at once.
const JOIN_BACKLOG: usize = 2 << 20;
/// A box that falls this far behind is dropped rather than slowing the others, so one slow device
/// never holds up the rest. Counted in bytes, as chunks vary in size; about 25 s of an HD channel.
const VIEWER_MAX_BEHIND: i64 = 24 << 20;
/// Room in a viewer's queue: chunks are shared, so it costs only their references.
const VIEWER_QUEUE: usize = 32 << 10;

/// Log fields with owned names, for lines whose fields are built up as they go.
pub type Fields = Vec<(String, Option<String>)>;

pub fn f(name: &str, value: impl Field) -> (String, Option<String>) {
    (name.to_string(), value.field())
}

pub fn log(name: &str, fields: &Fields) {
    let refs: Vec<(&str, Option<String>)> = fields.iter().map(|(k, v)| (k.as_str(), v.clone())).collect();
    crate::eventlog::write(name, &refs);
}

pub struct Antenna {
    /// The hdhomerun option: an address, or "" to discover.
    configured: String,
    http: reqwest::Client,
    stream_http: reqwest::Client,
    version: String,
    /// The tuner's streaming port, and SiliconDust's guide (other only in tests).
    stream_port: u16,
    guide_url: String,
    /// The tuner's address, "http://<address>"; held while it's being found, like the Go hub.
    base: tokio::sync::Mutex<String>,
    state: Mutex<AntennaState>,
}

#[derive(Default)]
struct AntennaState {
    lineup: Option<(Vec<LineupChannel>, Instant)>,
    guide: Option<(Arc<BTreeMap<String, Vec<Listing>>>, Instant)>,
    streams: HashMap<String, Arc<ChannelStream>>,
    /// What was last logged about the device and the lineup, to log changes (monitor.rs).
    last_device: Option<BTreeMap<String, serde_json::Value>>,
    last_lineup: Option<HashSet<String>>,
}

#[derive(Debug, Clone, Serialize, PartialEq)]
pub struct LineupChannel {
    pub number: String,
    pub name: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub logo: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub affiliate: String,
    pub hd: bool,
    pub stream: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct Listing {
    pub title: String,
    #[serde(rename = "episodeNumber", skip_serializing_if = "String::is_empty")]
    pub number: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub episode: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub synopsis: String,
    pub start: i64,
    pub end: i64,
}

#[allow(non_snake_case)]
#[derive(Debug, Default, Deserialize)]
#[serde(default)]
struct GuideChannel {
    GuideNumber: String,
    Affiliate: String,
    ImageURL: String,
    Guide: Vec<GuideProgram>,
}

#[allow(non_snake_case)]
#[derive(Debug, Default, Deserialize)]
#[serde(default)]
struct GuideProgram {
    StartTime: i64,
    EndTime: i64,
    Title: String,
    EpisodeTitle: String,
    EpisodeNumber: String,
    Synopsis: String,
}

#[derive(Debug)]
pub enum TuneError {
    /// All the tuners are in use.
    NoTuner,
    Other(String),
}

impl std::fmt::Display for TuneError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            TuneError::NoTuner => f.write_str("all the tuners are in use"),
            TuneError::Other(e) => f.write_str(e),
        }
    }
}

/// A JSON GET with the hub's client. Errors never carry the address's query (the guide's DeviceAuth
/// is a credential).
pub async fn get_json<T: DeserializeOwned>(client: &reqwest::Client, address: &str) -> Result<T, String> {
    let shown = address.split('?').next().unwrap_or(address);
    let resp = client.get(address).send().await.map_err(|e| e.without_url().to_string())?;
    if resp.status() != StatusCode::OK {
        return Err(format!("{shown} answered {}", resp.status()));
    }
    resp.json::<T>().await.map_err(|e| e.without_url().to_string())
}

/// A JSON answer that says null for an empty list, as the Go hub's nil slices did.
fn json_list<T: Serialize>(items: &[T]) -> Response {
    if items.is_empty() { hub::json_no_store(&serde_json::Value::Null) } else { hub::json_no_store(items) }
}

impl Antenna {
    pub fn new(configured: &str, hub: &crate::hub::Hub) -> Arc<Antenna> {
        Self::with(configured, hub, 5004, "https://api.hdhomerun.com/api/guide.php")
    }

    pub fn with(configured: &str, hub: &crate::hub::Hub, stream_port: u16, guide_url: &str) -> Arc<Antenna> {
        Arc::new(Antenna {
            stream_port,
            guide_url: guide_url.to_string(),
            configured: configured.trim().to_string(),
            http: hub.http.clone(),
            stream_http: hub.stream_http.clone(),
            version: hub.version.clone(),
            base: tokio::sync::Mutex::new(String::new()),
            state: Mutex::new(AntennaState::default()),
        })
    }

    /// The HDHomeRun's address: the configured one, or the one that answers discovery.
    pub async fn tuner(&self) -> Result<String, String> {
        let mut base = self.base.lock().await;
        if !base.is_empty() {
            return Ok(base.clone());
        }
        if !self.configured.is_empty() {
            *base = format!("http://{}", self.configured.trim_start_matches("http://"));
            crate::event!("hdhomerun_found", "address" => *base, "via" => "option");
            return Ok(base.clone());
        }
        let started = Instant::now();
        match discover::discover_tuner().await {
            Err(e) => {
                crate::event!("hdhomerun_not_found", "error" => e, "ms" => started.elapsed().as_millis() as u64);
                Err(format!("finding the HDHomeRun: {e}"))
            }
            Ok(found) => {
                let found = found.trim_end_matches('/');
                *base = found.strip_suffix(":80").unwrap_or(found).to_string();
                crate::event!("hdhomerun_found", "address" => *base, "via" => "discovery",
                    "ms" => started.elapsed().as_millis() as u64);
                Ok(base.clone())
            }
        }
    }

    /// The address may change (DHCP): after a failure, find it again next time.
    async fn forget_tuner(&self, cause: &str) {
        let mut base = self.base.lock().await;
        crate::event!("hdhomerun_lost", "address" => *base, "error" => cause);
        if self.configured.is_empty() {
            base.clear();
        }
    }

    pub async fn channels(&self) -> Result<Vec<LineupChannel>, String> {
        if let Some((lineup, at)) = &self.state.lock().unwrap().lineup
            && at.elapsed() < LINEUP_TTL
        {
            return Ok(lineup.clone());
        }
        let base = self.tuner().await?;
        let started = Instant::now();
        #[allow(non_snake_case)]
        #[derive(Deserialize, Default)]
        #[serde(default)]
        struct Raw {
            GuideNumber: String,
            GuideName: String,
            VideoCodec: String,
            AudioCodec: String,
            HD: i64,
            DRM: i64,
            SignalStrength: i64, // as of the last channel scan
            SignalQuality: i64,
        }
        let raw: Vec<Raw> = match get_json(&self.http, &format!("{base}/lineup.json")).await {
            Ok(raw) => raw,
            Err(e) => {
                self.forget_tuner(&e).await;
                crate::event!("lineup_failed", "error" => e);
                return Err(format!("reading the HDHomeRun's lineup: {e}"));
            }
        };
        // Logos and network affiliations come with SiliconDust's guide; a channel it doesn't cover
        // just has none.
        let mut logos: HashMap<String, (String, String)> = HashMap::new();
        if let Ok(guide) = self.fetch_guide_page(&base, 0).await {
            for c in guide {
                logos.insert(c.GuideNumber, (c.ImageURL, c.Affiliate));
            }
        }
        let last = self.state.lock().unwrap().last_lineup.clone();
        let none = (String::new(), String::new());
        let mut channels = Vec::new();
        let mut numbers = HashSet::new();
        let (mut added, mut removed, mut encrypted) = (Vec::new(), Vec::new(), Vec::new());
        for c in raw {
            if c.DRM != 0 {
                encrypted.push(c.GuideNumber);
                continue; // encrypted: an HDHomeRun can't play it
            }
            numbers.insert(c.GuideNumber.clone());
            let (logo, affiliate) = logos.get(&c.GuideNumber).unwrap_or(&none).clone();
            if !last.as_ref().is_some_and(|l| l.contains(&c.GuideNumber)) {
                added.push(c.GuideNumber.clone());
                crate::event!("lineup_channel", "channel" => c.GuideNumber, "name" => c.GuideName,
                    "video" => c.VideoCodec, "audio" => c.AudioCodec, "hd" => (c.HD == 1),
                    "scan_strength" => c.SignalStrength, "scan_quality" => c.SignalQuality,
                    "guide" => (!logo.is_empty() || !affiliate.is_empty()));
            }
            channels.push(LineupChannel {
                stream: format!("/antenna/stream/{}", c.GuideNumber),
                number: c.GuideNumber,
                name: c.GuideName,
                logo,
                affiliate,
                hd: c.HD == 1,
            });
        }
        for number in last.iter().flatten() {
            if !numbers.contains(number) {
                removed.push(number.clone());
            }
        }
        if !added.is_empty() || !removed.is_empty() {
            removed.sort();
            crate::event!("lineup_loaded", "channels" => channels.len(), "added" => added.join(","),
                "removed" => removed.join(","), "encrypted" => encrypted.join(","),
                "ms" => started.elapsed().as_millis() as u64);
        }
        let mut state = self.state.lock().unwrap();
        state.lineup = Some((channels.clone(), Instant::now()));
        state.last_lineup = Some(numbers);
        Ok(channels)
    }

    /// Asks SiliconDust for listings from start (0 = now). It needs the tuner's current DeviceAuth,
    /// which changes, so that's read from the tuner each time.
    async fn fetch_guide_page(&self, base: &str, start: i64) -> Result<Vec<GuideChannel>, String> {
        #[allow(non_snake_case)]
        #[derive(Deserialize, Default)]
        #[serde(default)]
        struct Device {
            DeviceAuth: String,
        }
        let device: Device = get_json(&self.http, &format!("{base}/discover.json")).await?;
        let mut url = reqwest::Url::parse(&self.guide_url).map_err(|e| e.to_string())?;
        url.query_pairs_mut().append_pair("DeviceAuth", &device.DeviceAuth);
        if start > 0 {
            url.query_pairs_mut().append_pair("Start", &start.to_string());
        }
        get_json(&self.http, url.as_str()).await
    }

    async fn guide(&self) -> Result<Arc<BTreeMap<String, Vec<Listing>>>, String> {
        if let Some((guide, at)) = &self.state.lock().unwrap().guide
            && at.elapsed() < GUIDE_TTL
        {
            return Ok(guide.clone());
        }
        let base = self.tuner().await?;
        // Page through until a day ahead is covered (each page is a few hours).
        let started = Instant::now();
        let mut pages = 0;
        let mut guide: BTreeMap<String, Vec<Listing>> = BTreeMap::new();
        let until = chrono::Utc::now().timestamp() + GUIDE_HOURS * 3600;
        let mut start = 0i64;
        for page in 0..12 {
            let channels = match self.fetch_guide_page(&base, start).await {
                Ok(c) => c,
                Err(e) => {
                    crate::event!("guide_failed", "page" => page, "error" => e);
                    if page == 0 {
                        return Err(format!("guide: {e}"));
                    }
                    break;
                }
            };
            pages += 1;
            let mut latest = 0i64;
            for c in channels {
                let listings = guide.entry(c.GuideNumber).or_default();
                let seen: HashSet<i64> = listings.iter().map(|l| l.start).collect();
                for p in c.Guide {
                    if seen.contains(&p.StartTime) {
                        continue;
                    }
                    latest = latest.max(p.EndTime);
                    listings.push(Listing {
                        title: p.Title,
                        number: p.EpisodeNumber,
                        episode: p.EpisodeTitle,
                        synopsis: p.Synopsis,
                        start: p.StartTime,
                        end: p.EndTime,
                    });
                }
            }
            if latest <= start || latest >= until {
                break;
            }
            start = latest;
        }
        let (mut listings, mut latest) = (0usize, 0i64);
        for list in guide.values_mut() {
            list.sort_by_key(|l| l.start);
            listings += list.len();
            if let Some(last) = list.last() {
                latest = latest.max(last.end);
            }
        }
        let hours = (latest - chrono::Utc::now().timestamp()) as f64 / 3600.0;
        crate::event!("guide_loaded", "pages" => pages, "channels" => guide.len(), "listings" => listings,
            "hours_ahead" => format!("{hours:.1}"), "ms" => started.elapsed().as_millis() as u64);
        let guide = Arc::new(guide);
        self.state.lock().unwrap().guide = Some((guide.clone(), Instant::now()));
        Ok(guide)
    }

    /// Adds a viewer to the channel, tuning it if nobody's watching yet.
    async fn join(self: &Arc<Self>, number: &str, who: &str) -> Result<(Arc<ChannelStream>, Viewing), TuneError> {
        let existing = self.state.lock().unwrap().streams.get(number).filter(|s| !s.is_ended()).cloned();
        let s = match existing {
            Some(s) => s,
            None => {
                let started = match self.tune(number).await {
                    Ok(s) => s,
                    Err(e) => {
                        crate::event!("tune_failed", "channel" => number, "box" => who,
                            "busy" => matches!(e, TuneError::NoTuner), "error" => e.to_string());
                        return Err(e);
                    }
                };
                let mut state = self.state.lock().unwrap();
                match state.streams.get(number).filter(|s| !s.is_ended()) {
                    Some(other) => {
                        started.stop(); // someone else tuned it meanwhile
                        other.clone()
                    }
                    None => {
                        state.streams.insert(number.to_string(), started.clone());
                        started
                    }
                }
            }
        };
        let viewing = s.add_viewer(who);
        Ok((s, viewing))
    }

    /// Opens the channel on the HDHomeRun and starts passing it on.
    async fn tune(&self, number: &str) -> Result<Arc<ChannelStream>, TuneError> {
        let base = self.tuner().await.map_err(TuneError::Other)?;
        let host = reqwest::Url::parse(&base)
            .ok()
            .and_then(|u| u.host_str().map(str::to_string))
            .ok_or_else(|| TuneError::Other(format!("tuner address {base:?}: no host")))?;
        // The tuner streams on port 5004; "auto" picks any free tuner.
        let started = Instant::now();
        let resp = match self.stream_http.get(format!("http://{host}:{}/auto/v{number}", self.stream_port)).send().await {
            Ok(r) => r,
            Err(e) => {
                let e = e.to_string();
                self.forget_tuner(&e).await;
                return Err(TuneError::Other(format!("tuning: {e}")));
            }
        };
        if resp.status() != StatusCode::OK {
            if resp.status() == StatusCode::SERVICE_UNAVAILABLE {
                return Err(TuneError::NoTuner);
            }
            return Err(TuneError::Other(format!("tuning: HDHomeRun answered {}", resp.status())));
        }
        let s = Arc::new(ChannelStream {
            number: number.to_string(),
            cancel: Notify::new(),
            started: Instant::now(),
            started_at: chrono::Local::now(),
            next_id: AtomicU64::new(0),
            state: Mutex::new(StreamState::default()),
        });
        crate::event!("tuned", "channel" => number, "ms" => started.elapsed().as_millis() as u64);
        tokio::spawn(s.clone().pump(resp));
        Ok(s)
    }

    pub fn active_streams(&self) -> Vec<Arc<ChannelStream>> {
        self.state.lock().unwrap().streams.values().filter(|s| !s.is_ended()).cloned().collect()
    }
}

/// One tuner's worth of one channel, passed to every box watching it.
pub struct ChannelStream {
    pub number: String,
    cancel: Notify,
    started: Instant,
    started_at: chrono::DateTime<chrono::Local>,
    next_id: AtomicU64,
    state: Mutex<StreamState>,
}

#[derive(Default)]
struct StreamState {
    viewers: HashMap<u64, Viewer>,
    /// The last JOIN_BACKLOG bytes, for boxes that join.
    backlog: VecDeque<Bytes>,
    size: usize,
    linger: Option<tokio::task::AbortHandle>,
    ended: bool,
    // For the log: how it's going, and how it went when it ends.
    bytes: i64,
    ts: TsStats,
    reported: TsCounts,
    signal: SignalStats,
    last_signal: Option<TunerStatus>,
    peak_viewers: usize,
    dropped: i64,
}

/// One box watching a channel.
struct Viewer {
    who: String,
    feed: mpsc::Sender<Bytes>,
    /// Bytes queued for it and not yet sent.
    behind: Arc<AtomicI64>,
}

/// What a box that joined gets: what's already been read, then its feed.
struct Viewing {
    id: u64,
    backlog: VecDeque<Bytes>,
    feed: mpsc::Receiver<Bytes>,
    behind: Arc<AtomicI64>,
}

impl ChannelStream {
    fn add_viewer(&self, who: &str) -> Viewing {
        let (tx, rx) = mpsc::channel(VIEWER_QUEUE);
        let behind = Arc::new(AtomicI64::new(0));
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let mut s = self.state.lock().unwrap();
        if let Some(linger) = s.linger.take() {
            linger.abort();
        }
        // A stream that ended meanwhile gets no feed: the box's answer just ends.
        if !s.ended {
            s.viewers.insert(id, Viewer { who: who.to_string(), feed: tx, behind: behind.clone() });
        }
        s.peak_viewers = s.peak_viewers.max(s.viewers.len());
        crate::event!("viewer_joined", "channel" => self.number, "box" => who, "viewers" => s.viewers.len(),
            "backlog_kb" => s.size / 1024, "tuned_s" => self.started.elapsed().as_secs());
        Viewing { id, backlog: s.backlog.clone(), feed: rx, behind }
    }

    fn leave(self: &Arc<Self>, id: u64, who: &str, since: Instant, sent: i64, reason: &str) {
        let mut s = self.state.lock().unwrap();
        s.viewers.remove(&id);
        crate::event!("viewer_left", "channel" => self.number, "box" => who,
            "watched_s" => since.elapsed().as_secs(), "mb" => format!("{:.1}", sent as f64 / 1e6),
            "viewers" => s.viewers.len(), "reason" => reason);
        if s.viewers.is_empty() && !s.ended && s.linger.is_none() {
            let Ok(runtime) = tokio::runtime::Handle::try_current() else {
                self.stop();
                return;
            };
            let stream = self.clone();
            s.linger = Some(
                runtime
                    .spawn(async move {
                        tokio::time::sleep(LINGER_AFTER_LAST).await;
                        let idle = stream.state.lock().unwrap().viewers.is_empty();
                        if idle {
                            stream.stop();
                        }
                    })
                    .abort_handle(),
            );
        }
    }

    /// Reads the tuner and hands each chunk to every viewer; a viewer too far behind is dropped.
    async fn pump(self: Arc<Self>, mut resp: reqwest::Response) {
        let reason = loop {
            tokio::select! {
                _ = self.cancel.notified() => break "nobody watching".to_string(),
                chunk = resp.chunk() => match chunk {
                    Ok(Some(chunk)) => self.pass_on(chunk),
                    Ok(None) => break "tuner stream ended: EOF".to_string(),
                    Err(e) => break format!("tuner stream ended: {}", e.without_url()),
                },
            }
        };
        drop(resp);
        {
            let mut s = self.state.lock().unwrap();
            s.ended = true;
            s.viewers.clear(); // closes every feed
        }
        self.log_end(&reason);
    }

    fn pass_on(&self, chunk: Bytes) {
        let n = chunk.len();
        let mut guard = self.state.lock().unwrap();
        let s = &mut *guard;
        s.bytes += n as i64;
        s.ts.add(&chunk);
        s.backlog.push_back(chunk.clone());
        s.size += n;
        while s.size > JOIN_BACKLOG && s.backlog.len() > 1 {
            s.size -= s.backlog.pop_front().map_or(0, |c| c.len());
        }
        let number = &self.number;
        let dropped = &mut s.dropped;
        s.viewers.retain(|_, v| {
            let queued = v.behind.load(Ordering::Relaxed) < VIEWER_MAX_BEHIND && v.feed.try_send(chunk.clone()).is_ok();
            if queued {
                v.behind.fetch_add(n as i64, Ordering::Relaxed);
            } else {
                *dropped += 1;
                crate::event!("viewer_dropped", "channel" => number, "box" => v.who, "reason" => "fell behind",
                    "behind_kb" => v.behind.load(Ordering::Relaxed) / 1024);
            }
            queued
        });
    }

    /// Sums up the channel's time on the tuner.
    fn log_end(&self, reason: &str) {
        let s = self.state.lock().unwrap();
        let seconds = self.started.elapsed().as_secs_f64().max(1.0);
        let mut by_pid: Vec<String> = s.ts.lost_by_pid.iter().map(|(pid, n)| format!("{pid}:{n}")).collect();
        by_pid.sort();
        let mut fields: Fields = vec![
            f("channel", &self.number),
            f("reason", reason),
            f("seconds", seconds as i64),
            f("mb", format!("{:.1}", s.bytes as f64 / 1e6)),
            f("kbps", ((s.bytes * 8 / 1000) as f64 / seconds) as i64),
            f("packets", s.ts.packets),
            f("lost", s.ts.lost),
            f("corrupt", s.ts.corrupt),
            f("sync_losses", s.ts.sync_losses),
            f("lost_by_pid", by_pid.join(",")),
            f("peak_viewers", s.peak_viewers),
            f("dropped_viewers", s.dropped),
        ];
        if let Some(t) = &s.last_signal {
            fields.push(f("tuner", &t.Resource));
            fields.push(f("frequency_mhz", t.Frequency / 1_000_000));
        }
        fields.extend(s.signal.fields());
        log("tuner_released", &fields);
    }

    /// Records a reading of this channel's tuner (monitor.rs).
    pub fn note_signal(&self, t: &TunerStatus) {
        let mut s = self.state.lock().unwrap();
        s.signal.add(t);
        s.last_signal = Some(t.clone());
    }

    /// Logs packets lost since the last report, with the signal as it was then.
    pub fn report_errors(&self) {
        let mut s = self.state.lock().unwrap();
        let now = s.ts.counts();
        let delta = now.minus(s.reported);
        s.reported = now;
        if !delta.troubled() {
            return;
        }
        let mut fields: Fields = vec![
            f("channel", &self.number),
            f("packets", delta.packets),
            f("lost", delta.lost),
            f("corrupt", delta.corrupt),
            f("sync_losses", delta.sync_losses),
            f("viewers", s.viewers.len()),
        ];
        fields.extend(monitor::signal_fields(s.last_signal.as_ref()));
        log("stream_errors", &fields);
    }

    /// The stream as it is now, for status.json (keys in order, as Go's maps came out).
    pub fn describe(&self) -> BTreeMap<&'static str, serde_json::Value> {
        use serde_json::json;
        let s = self.state.lock().unwrap();
        let mut boxes: Vec<&str> = s.viewers.values().map(|v| v.who.as_str()).collect();
        boxes.sort();
        BTreeMap::from([
            ("channel", json!(self.number)),
            ("viewers", if boxes.is_empty() { json!(null) } else { json!(boxes) }),
            ("since", json!(hub::rfc3339(&self.started_at))),
            ("mb", json!(s.bytes / 1_000_000)),
            ("packets", json!(s.ts.packets)),
            ("lost", json!(s.ts.lost)),
            ("corrupt", json!(s.ts.corrupt)),
            ("sync_losses", json!(s.ts.sync_losses)),
            ("signal", json!(s.last_signal)),
        ])
    }

    pub fn stop(&self) {
        self.cancel.notify_one();
    }

    pub fn is_ended(&self) -> bool {
        self.state.lock().unwrap().ended
    }
}

/// A box's time on a channel; logged when its answer ends, however it ends.
struct Watching {
    stream: Arc<ChannelStream>,
    id: u64,
    who: String,
    since: Instant,
    sent: i64,
    reason: &'static str,
}

impl Drop for Watching {
    fn drop(&mut self) {
        self.stream.leave(self.id, &self.who, self.since, self.sent, self.reason);
    }
}

// ---- handlers ----

type AppState = State<crate::App>;

pub async fn serve_lineup(State(app): AppState) -> Response {
    match app.antenna.channels().await {
        Ok(channels) => json_list(&channels),
        Err(e) => hub::error(StatusCode::BAD_GATEWAY, &e),
    }
}

pub async fn serve_guide(State(app): AppState) -> Response {
    match app.antenna.guide().await {
        Ok(guide) => hub::json_no_store(&*guide),
        Err(e) => hub::error(StatusCode::BAD_GATEWAY, &e),
    }
}

pub async fn serve_stream(State(app): AppState, Path(number): Path<String>, req: Request) -> Response {
    let host = crate::access::conn_of(&req).ip().to_string();
    drop(req);
    let who = app.boxes.label_for(&host).unwrap_or(host);
    let (stream, viewing) = match app.antenna.join(&number, &who).await {
        Ok(joined) => joined,
        Err(e) => {
            let status = match e {
                TuneError::NoTuner => StatusCode::SERVICE_UNAVAILABLE,
                TuneError::Other(_) => StatusCode::BAD_GATEWAY,
            };
            return hub::error(status, &e.to_string());
        }
    };
    let watching = Watching { stream, id: viewing.id, who, since: Instant::now(), sent: 0, reason: "box stopped" };
    let body = futures_util::stream::unfold((viewing, watching), |(mut v, mut w)| async move {
        let chunk = match v.backlog.pop_front() {
            Some(chunk) => chunk,
            None => match v.feed.recv().await {
                Some(chunk) => {
                    v.behind.fetch_sub(chunk.len() as i64, Ordering::Relaxed);
                    chunk
                }
                None => {
                    w.reason = "dropped or tuner ended";
                    drop(w); // logs the leaving
                    return None;
                }
            },
        };
        w.sent += chunk.len() as i64;
        Some((Ok::<_, std::io::Error>(chunk), (v, w)))
    });
    let mut resp = Body::from_stream(body).into_response();
    let h = resp.headers_mut();
    h.insert(header::CONTENT_TYPE, HeaderValue::from_static("video/mp2t"));
    h.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store"));
    resp
}

pub use monitor::serve_status;

/// Go's fmt.Sprint of a decoded JSON value, for log lines.
pub fn go_sprint(v: &serde_json::Value) -> String {
    use serde_json::Value;
    match v {
        Value::Null => "<nil>".into(),
        Value::Bool(b) => b.to_string(),
        Value::Number(n) => go_float_v(n.as_f64().unwrap_or(0.0)),
        Value::String(s) => s.clone(),
        Value::Array(items) => format!("[{}]", items.iter().map(go_sprint).collect::<Vec<_>>().join(" ")),
        Value::Object(map) => {
            let mut keys: Vec<&String> = map.keys().collect();
            keys.sort();
            let parts: Vec<String> = keys.iter().map(|k| format!("{k}:{}", go_sprint(&map[*k]))).collect();
            format!("map[{}]", parts.join(" "))
        }
    }
}

/// Go's %v of a float64 (%g, shortest): an exponent once it reaches 6 digits before the point.
fn go_float_v(x: f64) -> String {
    if x.is_finite() && x == x.trunc() && x.abs() >= 1e6 && x.abs() < 1e21 {
        let digits = format!("{}", x.abs() as i64);
        let significant = digits.trim_end_matches('0').len().max(1);
        let rest = &digits[1..significant];
        let sign = if x < 0.0 { "-" } else { "" };
        let point = if rest.is_empty() { "" } else { "." };
        return format!("{sign}{}{point}{rest}e+{:02}", &digits[..1], digits.len() - 1);
    }
    go_float(x)
}

#[cfg(test)]
mod relay_tests;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sprint_like_go() {
        use serde_json::json;
        assert_eq!(go_sprint(&json!(2)), "2");
        assert_eq!(go_sprint(&json!(20231020)), "2.023102e+07");
        assert_eq!(go_sprint(&json!(100)), "100");
        assert_eq!(go_sprint(&json!(1000000)), "1e+06");
        assert_eq!(go_sprint(&json!(12)), "12");
        assert_eq!(go_sprint(&json!(["Antenna", "Cable"])), "[Antenna Cable]");
        assert_eq!(go_sprint(&json!(null)), "<nil>");
    }
}

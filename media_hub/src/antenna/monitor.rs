//! Watching the HDHomeRun, for the hub's log:
//!
//!   - hdhomerun_device: model, firmware, tuner count, lineup scan state; at start, every few hours,
//!     and whenever it changes (a firmware update, a new address).
//!   - tuner_status: each tuner in use, every minute: channel, frequency, signal strength, signal
//!     quality, symbol quality (100 = every packet received clean), the rate it's sending at.
//!   - stream_errors: whenever packets were lost on a channel being watched, with the signal then.
//!   - signal_survey: every hour nobody's watching, each station tuned for a few seconds with its
//!     signal and losses, so reception can be followed over days (and as the antenna improves).
//!
//! GET /antenna/status.json shows the same as it is right now.

use std::collections::{BTreeMap, HashSet};
use std::sync::Arc;
use std::time::{Duration, Instant};

use axum::extract::State;
use axum::response::Response;
use serde::{Deserialize, Serialize};

use super::tsstats::TsStats;
use super::{Antenna, Fields, LineupChannel, f, get_json, go_sprint, log};
use crate::hub;

/// How often the tuners are asked for their signal while something's being watched...
const TUNER_POLL_EVERY: Duration = Duration::from_secs(10);
/// ...and how often that goes in the log (stream errors go in as they happen).
const TUNER_LOG_EVERY: Duration = Duration::from_secs(60);
/// The device's details are logged at least this often.
const DEVICE_LOG_EVERY: Duration = Duration::from_secs(6 * 3600);
/// A reception survey runs this often, when no tuner is in use.
const SURVEY_EVERY: Duration = Duration::from_secs(3600);
/// Each station is watched this long in a survey.
const SURVEY_LISTEN: Duration = Duration::from_secs(6);

/// One tuner in the HDHomeRun's status.json; only Resource is set for an idle one.
#[allow(non_snake_case)]
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct TunerStatus {
    pub Resource: String,
    pub VctNumber: String,
    pub VctName: String,
    pub Frequency: i64,
    pub SignalStrengthPercent: i64,
    pub SignalQualityPercent: i64,
    pub SymbolQualityPercent: i64,
    pub TargetIP: String,
    pub NetworkRate: i64,
}

impl TunerStatus {
    pub fn in_use(&self) -> bool {
        !self.VctNumber.is_empty()
    }
}

/// A stream's signal readings, for its average and worst.
#[derive(Debug, Default)]
pub struct SignalStats {
    samples: i64,
    strength_sum: i64,
    quality_sum: i64,
    sym_sum: i64,
    strength_min: i64,
    quality_min: i64,
    sym_min: i64,
}

impl SignalStats {
    pub fn add(&mut self, t: &TunerStatus) {
        let first = self.samples == 0;
        if first || t.SignalStrengthPercent < self.strength_min {
            self.strength_min = t.SignalStrengthPercent;
        }
        if first || t.SignalQualityPercent < self.quality_min {
            self.quality_min = t.SignalQualityPercent;
        }
        if first || t.SymbolQualityPercent < self.sym_min {
            self.sym_min = t.SymbolQualityPercent;
        }
        self.samples += 1;
        self.strength_sum += t.SignalStrengthPercent;
        self.quality_sum += t.SignalQualityPercent;
        self.sym_sum += t.SymbolQualityPercent;
    }

    /// Fields for a log line: averages and worsts, or nothing if the tuner was never read.
    pub fn fields(&self) -> Fields {
        if self.samples == 0 {
            return Vec::new();
        }
        vec![
            f("strength_avg", self.strength_sum / self.samples),
            f("strength_min", self.strength_min),
            f("quality_avg", self.quality_sum / self.samples),
            f("quality_min", self.quality_min),
            f("symbol_avg", self.sym_sum / self.samples),
            f("symbol_min", self.sym_min),
        ]
    }
}

pub fn signal_fields(t: Option<&TunerStatus>) -> Fields {
    let Some(t) = t else { return Vec::new() };
    vec![
        f("tuner", &t.Resource),
        f("strength", t.SignalStrengthPercent),
        f("quality", t.SignalQualityPercent),
        f("symbol", t.SymbolQualityPercent),
    ]
}

impl Antenna {
    pub async fn tuner_statuses(&self) -> Result<Vec<TunerStatus>, String> {
        let base = self.tuner().await?;
        get_json(&self.http, &format!("{base}/status.json")).await
    }

    /// Runs for the hub's lifetime.
    pub async fn monitor(self: Arc<Self>) {
        self.log_device().await;
        let mut last_device = Instant::now();
        let mut last_tuner_log: Option<Instant> = None;
        // The first survey a couple of minutes in.
        let mut last_survey = Instant::now() - SURVEY_EVERY + Duration::from_secs(120);
        let mut tick = tokio::time::interval_at(tokio::time::Instant::now() + TUNER_POLL_EVERY, TUNER_POLL_EVERY);
        loop {
            tick.tick().await;
            if last_device.elapsed() > DEVICE_LOG_EVERY {
                self.log_device().await;
                last_device = Instant::now();
            }
            let streams = self.active_streams();
            if streams.is_empty() {
                if last_survey.elapsed() > SURVEY_EVERY {
                    self.survey().await;
                    last_survey = Instant::now();
                }
                continue;
            }
            let Ok(tuners) = self.tuner_statuses().await else {
                continue; // the stream itself will say if the tuner's gone
            };
            let log_tuners = last_tuner_log.is_none_or(|t| t.elapsed() >= TUNER_LOG_EVERY);
            if log_tuners {
                last_tuner_log = Some(Instant::now());
            }
            for t in tuners.iter().filter(|t| t.in_use()) {
                for s in streams.iter().filter(|s| s.number == t.VctNumber) {
                    s.note_signal(t);
                }
                if log_tuners {
                    crate::event!("tuner_status", "tuner" => t.Resource, "channel" => t.VctNumber,
                        "name" => t.VctName, "frequency_mhz" => t.Frequency / 1_000_000,
                        "strength" => t.SignalStrengthPercent, "quality" => t.SignalQualityPercent,
                        "symbol" => t.SymbolQualityPercent, "kbps" => t.NetworkRate / 1000, "to" => t.TargetIP);
                }
            }
            for s in &streams {
                s.report_errors();
            }
        }
    }

    /// What the HDHomeRun says about itself, less DeviceAuth (a credential for SiliconDust's
    /// services), with its lineup scan state.
    pub async fn device(&self) -> Result<BTreeMap<String, serde_json::Value>, String> {
        let base = self.tuner().await?;
        let mut info: BTreeMap<String, serde_json::Value> = get_json(&self.http, &format!("{base}/discover.json")).await?;
        info.remove("DeviceAuth");
        if let Ok(scan) = get_json::<serde_json::Map<String, serde_json::Value>>(&self.http, &format!("{base}/lineup_status.json")).await {
            for (k, v) in scan {
                info.insert(format!("Lineup{k}"), v);
            }
        }
        Ok(info)
    }

    async fn log_device(&self) {
        let info = match self.device().await {
            Ok(info) => info,
            Err(e) => {
                crate::event!("hdhomerun_unreachable", "error" => e);
                return;
            }
        };
        let changed = {
            let mut state = self.state.lock().unwrap();
            let changed = state.last_device.as_ref() != Some(&info);
            state.last_device = Some(info.clone());
            changed
        };
        let mut fields: Fields = info.iter().map(|(k, v)| (k.clone(), Some(go_sprint(v)))).collect();
        fields.push(f("changed", changed));
        log("hdhomerun_device", &fields);
    }

    /// Tunes one channel of each station (its first subchannel: they share a frequency) for a few
    /// seconds, and logs its signal and what was lost meanwhile.
    async fn survey(&self) {
        let Ok(channels) = self.channels().await else { return };
        let mut seen = HashSet::new();
        for c in channels {
            let major = c.number.split('.').next().unwrap_or_default().to_string();
            if !seen.insert(major) {
                continue;
            }
            if !self.active_streams().is_empty() {
                crate::event!("signal_survey_stopped", "reason" => "someone started watching");
                return;
            }
            self.survey_channel(&c).await;
        }
    }

    async fn survey_channel(&self, c: &LineupChannel) {
        let Ok(base) = self.tuner().await else { return };
        let host = reqwest::Url::parse(&base).ok().and_then(|u| u.host_str().map(str::to_string)).unwrap_or_default();
        let request = self
            .stream_http
            .get(format!("http://{host}:{}/auto/v{}", self.stream_port, c.number))
            .timeout(SURVEY_LISTEN + Duration::from_secs(5));
        let mut resp = match request.send().await {
            Ok(r) => r,
            Err(e) => {
                crate::event!("signal_survey", "channel" => c.number, "name" => c.name, "error" => e.without_url().to_string());
                return;
            }
        };
        if resp.status() != reqwest::StatusCode::OK {
            crate::event!("signal_survey", "channel" => c.number, "name" => c.name, "error" => resp.status().to_string());
            return;
        }
        let mut stats = TsStats::default();
        let mut signal = SignalStats::default();
        let mut last: Option<TunerStatus> = None;
        let mut bytes = 0i64;
        let start = Instant::now();
        let mut next_poll = start + Duration::from_secs(2);
        while start.elapsed() < SURVEY_LISTEN {
            let chunk = resp.chunk().await;
            if let Ok(Some(chunk)) = &chunk {
                bytes += chunk.len() as i64;
                stats.add(chunk);
            }
            if Instant::now() > next_poll {
                next_poll = Instant::now() + Duration::from_secs(2);
                if let Ok(tuners) = self.tuner_statuses().await {
                    for t in tuners.into_iter().filter(|t| t.VctNumber == c.number) {
                        signal.add(&t);
                        last = Some(t);
                    }
                }
            }
            if !matches!(chunk, Ok(Some(_))) {
                break;
            }
        }
        drop(resp);
        let seconds = start.elapsed().as_secs_f64();
        let mut fields: Fields = vec![
            f("channel", &c.number),
            f("name", &c.name),
            f("seconds", format!("{seconds:.1}")),
            f("kbps", ((bytes * 8 / 1000) as f64 / seconds) as i64),
            f("packets", stats.packets),
            f("lost", stats.lost),
            f("corrupt", stats.corrupt),
            f("sync_losses", stats.sync_losses),
        ];
        if let Some(t) = &last {
            fields.push(f("frequency_mhz", t.Frequency / 1_000_000));
        }
        fields.extend(signal.fields());
        log("signal_survey", &fields);
    }
}

/// GET /antenna/status.json: the HDHomeRun and every stream, as they are now.
pub async fn serve_status(State(app): State<crate::App>) -> Response {
    use serde_json::{Value, json};
    let a = &app.antenna;
    let mut status: BTreeMap<&str, Value> = BTreeMap::new();
    status.insert("hub_version", json!(a.version));
    match a.device().await {
        Ok(info) => status.insert("hdhomerun", json!(info)),
        Err(e) => status.insert("hdhomerun_error", json!(e)),
    };
    if let Ok(tuners) = a.tuner_statuses().await {
        let by_tuner: BTreeMap<String, Value> = tuners
            .into_iter()
            .map(|t| (t.Resource.clone(), if t.in_use() { json!(t) } else { json!("idle") }))
            .collect();
        status.insert("tuners", json!(by_tuner));
    }
    let streams: Vec<_> = a.active_streams().iter().map(|s| s.describe()).collect();
    status.insert("streams", if streams.is_empty() { Value::Null } else { json!(streams) });
    hub::json_no_store(&status)
}

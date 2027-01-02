//! Antenna channels, two ways: the hub's (server/src/antenna), or an HDHomeRun's own
//! answers (lineup.json, discover.json) and SiliconDust's guide pages. Both give the antenna's
//! channels (same source id and category), so a box moving between them keeps its favourites.

use crate::out::{Channel, Out, Programme, episode_label, there};
use serde_json::{Map, Value};
use std::collections::HashMap;

pub const SOURCE_ID: &str = "antenna";

/// "Locals" in the name puts it with the other local stations, under Locals in the sidebar (Sep 29).
pub const CATEGORY: &str = "📡 Antenna Locals";

fn json(body: &str) -> Result<Value, String> {
    serde_json::from_str(body.trim_start_matches('\u{FEFF}'))
        .map_err(|e| format!("Not a tuner's answer: {e}"))
}

fn array(body: &str) -> Result<Vec<Value>, String> {
    match json(body)? {
        Value::Array(a) => Ok(a),
        _ => Err("Not a tuner's answer: expected a list".into()),
    }
}

fn s(o: &Map<String, Value>, key: &str) -> Option<String> {
    match o.get(key)? {
        Value::String(v) => there(v),
        Value::Number(n) => Some(n.to_string()),
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

fn l(o: &Map<String, Value>, key: &str) -> Option<i64> {
    match o.get(key)? {
        Value::Number(n) => n.as_i64(),
        Value::String(v) => v.trim().parse().ok(),
        _ => None,
    }
}

/// "S14E07" to its season and number.
fn episode_code(code: Option<String>) -> (Option<i64>, Option<i64>) {
    let Some(c) = code else { return (None, None) };
    let b = c.as_bytes();
    if b.first().map(u8::to_ascii_uppercase) != Some(b'S') {
        return (None, None);
    }
    let Some(e) = c.find(['E', 'e']) else {
        return (None, None);
    };
    let (season, number) = (&c[1..e], &c[e + 1..]);
    let digits = |x: &str| !x.is_empty() && x.bytes().all(|d| d.is_ascii_digit());
    if !digits(season) || !digits(number) {
        return (None, None);
    }
    (season.parse().ok(), number.parse().ok())
}

fn channel(
    number: String,
    name: Option<String>,
    logo: Option<String>,
    stream: String,
    country: Option<&str>,
) -> Channel {
    Channel {
        id: format!("{SOURCE_ID}:{number}"),
        source: SOURCE_ID,
        name: name.unwrap_or_else(|| number.clone()),
        number: number.split('.').next().and_then(|n| n.parse().ok()),
        number_label: Some(number.clone()),
        group: Some(CATEGORY.into()),
        logo,
        stream,
        guide_id: Some(number),
        country: country.map(Into::into),
        ..Default::default()
    }
}

/// The hub's lineup.json: [{"number":"3.1","name":"WAVE","logo":"…","stream":"/antenna/stream/3.1"}, …].
/// Channels keep their broadcast numbers (3.1), which never change, so nothing gets renumbered.
pub fn hub_channels(body: &str, hub_url: &str) -> Result<String, String> {
    let mut out = Out::default();
    for e in array(body)? {
        let Some(o) = e.as_object() else { continue };
        let (Some(number), Some(stream)) = (s(o, "number"), s(o, "stream")) else {
            continue;
        };
        let url = format!("{}{stream}", hub_url.trim_end_matches('/'));
        out.channel(&channel(
            number,
            s(o, "name"),
            s(o, "logo"),
            url,
            Some("US"),
        ));
    }
    Ok(out.0)
}

/// The hub's guide.json: {"3.1": [{"title","episodeNumber":"S14E07","episode","synopsis","start","end"}], …}
/// for the wanted channels (number, channel id). Every wanted channel gets a list.
pub fn hub_guide(body: &str, wanted: &[(String, String)]) -> Result<String, String> {
    let root = json(body)?;
    let by_number = root.as_object().ok_or("Not a guide: expected an object")?;
    let mut out = Out::default();
    let mut found = HashMap::new();
    let ids: Vec<String> = wanted.iter().map(|(_, id)| id.clone()).collect();
    for (number, id) in wanted {
        let list: Vec<Programme> = by_number
            .get(number)
            .and_then(Value::as_array)
            .map(|a| {
                a.iter()
                    .filter_map(|p| {
                        listing(
                            p.as_object()?,
                            id,
                            "title",
                            "start",
                            "end",
                            "episodeNumber",
                            "episode",
                            "synopsis",
                        )
                    })
                    .collect()
            })
            .unwrap_or_default();
        found.insert(id.clone(), list);
    }
    out.guide(&ids, &mut found);
    Ok(out.0)
}

#[allow(clippy::too_many_arguments)]
fn listing(
    o: &Map<String, Value>,
    id: &str,
    title: &str,
    start: &str,
    end: &str,
    code: &str,
    episode: &str,
    plot: &str,
) -> Option<Programme> {
    let t = s(o, title)?;
    let (st, en) = (l(o, start)?, l(o, end)?);
    let (season, number) = episode_code(s(o, code));
    Some(Programme {
        channel_id: id.into(),
        title: t,
        start: st,
        end: en,
        description: s(o, plot),
        episode: episode_label(season, number, s(o, episode).as_deref()),
    })
}

/// discover.json: one `D` record, the device id and its DeviceAuth (what SiliconDust's guide asks
/// for), either empty if missing.
pub fn discover(body: &str) -> String {
    let (id, auth) = match json(body) {
        Ok(Value::Object(o)) => (s(&o, "DeviceID"), s(&o, "DeviceAuth")),
        _ => (None, None),
    };
    let mut out = Out::default();
    out.record("D", &[&id.unwrap_or_default(), &auth.unwrap_or_default()]);
    out.0
}

/// An HDHomeRun's lineup.json: [{"GuideNumber":"3.1","GuideName":"WAVE","URL":"http://…","DRM":0}, …],
/// with logos from a guide page (`logos_page`, empty if none). Encrypted (DRM) channels are left
/// out: an HDHomeRun can't play them.
pub fn tuner_channels(lineup: &str, logos_page: &str) -> Result<String, String> {
    let mut logos = HashMap::new();
    if !logos_page.is_empty() {
        for e in array(logos_page)? {
            let Some(o) = e.as_object() else { continue };
            if let (Some(n), Some(url)) = (s(o, "GuideNumber"), s(o, "ImageURL")) {
                logos.insert(n, url);
            }
        }
    }
    let mut out = Out::default();
    for e in array(lineup)? {
        let Some(o) = e.as_object() else { continue };
        let (Some(number), Some(url)) = (s(o, "GuideNumber"), s(o, "URL")) else {
            continue;
        };
        if o.get("DRM").and_then(Value::as_i64).unwrap_or(0) != 0 {
            continue;
        }
        let logo = logos.get(&number).cloned();
        out.channel(&channel(number, s(o, "GuideName"), logo, url, None));
    }
    Ok(out.0)
}

/// The latest end time on a guide page, in epoch seconds: where the next page starts.
pub fn latest_end(page: &str) -> Result<i64, String> {
    Ok(array(page)?
        .iter()
        .filter_map(|c| c.get("Guide")?.as_array().cloned())
        .flatten()
        .filter_map(|p| p.get("EndTime")?.as_i64())
        .max()
        .unwrap_or(0))
}

/// SiliconDust guide pages, [{"GuideNumber":"3.1","Guide":[{"StartTime","EndTime","Title",
/// "EpisodeNumber","EpisodeTitle","Synopsis"}]}, …], for the wanted channels (number, channel id).
/// A listing on two pages counts once; every wanted channel gets a list.
pub fn tuner_guide(pages: &[&str], wanted: &[(String, String)]) -> Result<String, String> {
    let ids: HashMap<&str, &str> = wanted
        .iter()
        .map(|(n, id)| (n.as_str(), id.as_str()))
        .collect();
    let mut found: HashMap<String, Vec<Programme>> = HashMap::new();
    let mut seen: HashMap<String, std::collections::HashSet<i64>> = HashMap::new();
    for page in pages {
        for c in array(page)? {
            let Some(o) = c.as_object() else { continue };
            let Some(number) = s(o, "GuideNumber") else {
                continue;
            };
            let Some(id) = ids.get(number.as_str()) else {
                continue;
            };
            let Some(list) = o.get("Guide").and_then(Value::as_array) else {
                continue;
            };
            for p in list {
                let Some(p) = p.as_object().and_then(|p| {
                    listing(
                        p,
                        id,
                        "Title",
                        "StartTime",
                        "EndTime",
                        "EpisodeNumber",
                        "EpisodeTitle",
                        "Synopsis",
                    )
                }) else {
                    continue;
                };
                if seen.entry(id.to_string()).or_default().insert(p.start) {
                    found.entry(id.to_string()).or_default().push(p);
                }
            }
        }
    }
    let order: Vec<String> = wanted.iter().map(|(_, id)| id.clone()).collect();
    let mut out = Out::default();
    out.guide(&order, &mut found);
    Ok(out.0)
}

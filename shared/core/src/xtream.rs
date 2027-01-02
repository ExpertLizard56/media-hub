//! Xtream Codes panels' answers (player_api.php): the login, the live categories and streams, and
//! each channel's guide. The whole channel list is read, mapped and cleaned up in one pass here
//! (it was three passes in Kotlin, the name clean-up spread over four threads: ~350 ms for 5,700).

use crate::out::{Channel, Out, Programme, episode_label, there};
use base64::Engine;
use regex_lite::Regex;
use serde_json::Value;
use std::collections::{HashMap, HashSet};
use std::sync::LazyLock;

pub const SOURCE_ID: &str = "xtream";

// Plain-language messages for the login screen (Kotlin's XtreamErrors has the same words).
pub const NOT_A_PROVIDER: &str =
    "That address answered, but not like an IPTV provider. Check the server address.";
pub const BAD_LIST: &str = "Logged in, but the provider sent a channel list this app can't read.";

fn root(body: &str) -> Result<Value, String> {
    serde_json::from_str(body.trim_start_matches('\u{FEFF}'))
        .map_err(|_| NOT_A_PROVIDER.to_string())
}

/// A field's text, trimmed; None if missing, null or empty. Numbers as written.
fn text(v: Option<&Value>) -> Option<String> {
    match v? {
        Value::String(s) => there(s),
        Value::Number(n) => Some(n.to_string()),
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

fn long(v: Option<&Value>) -> Option<i64> {
    if let Some(Value::Number(n)) = v {
        return n.as_i64().or_else(|| n.as_f64().map(|f| f as i64));
    }
    let t = text(v)?;
    t.parse()
        .ok()
        .or_else(|| t.parse::<f64>().ok().map(|f| f as i64))
}

fn int(v: Option<&Value>) -> Option<i64> {
    long(v).map(|n| n as i32 as i64)
}

/// The login: one `A` record: authorized (1/0), status, expires (epoch seconds), max connections,
/// active connections, allowed formats (comma-separated).
pub fn auth(body: &str) -> Result<String, String> {
    let root = root(body)?;
    let user = root
        .as_object()
        .and_then(|o| o.get("user_info"))
        .and_then(Value::as_object)
        .ok_or(NOT_A_PROVIDER)?;
    let authorized = matches!(
        text(user.get("auth")).map(|s| s.to_lowercase()).as_deref(),
        Some("1" | "true")
    );
    let formats: Vec<String> = user
        .get("allowed_output_formats")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(|f| text(Some(f))).collect())
        .unwrap_or_default();
    let s = |v: Option<i64>| v.map(|n| n.to_string()).unwrap_or_default();
    let mut out = Out::default();
    out.record(
        "A",
        &[
            if authorized { "1" } else { "0" },
            &text(user.get("status")).unwrap_or_default(),
            &s(long(user.get("exp_date"))),
            &s(int(user.get("max_connections"))),
            &s(int(user.get("active_cons"))),
            &formats.join(","),
        ],
    );
    Ok(out.0)
}

/// Some panels return {} or an error object instead of an empty list.
fn array(body: &str) -> Result<Vec<Value>, String> {
    match root(body)? {
        Value::Array(a) => Ok(a),
        Value::Object(o) if o.is_empty() => Ok(Vec::new()),
        _ => Err(BAD_LIST.into()),
    }
}

/// Prefer MPEG-TS (lower zap latency); HLS only if the account disallows TS.
pub fn stream_extension(formats: &str) -> &'static str {
    let f: Vec<&str> = formats.split(',').filter(|s| !s.is_empty()).collect();
    if f.is_empty() || f.iter().any(|s| s.eq_ignore_ascii_case("ts")) {
        "ts"
    } else {
        "m3u8"
    }
}

/// The live channel list, from the categories' and streams' answers. Records:
/// - `S` channels, skipped channels, categories, skipped categories
/// - `K` per category: name, channels in it (the names channel filtering keys on, for the log)
/// - `N` channels per country ("US:4100,CA:900,none:12"), `R` region tags stripped ("US:3000,CA:800")
/// - `C` the channels, region tags off their names
pub fn channels(
    categories: &str,
    streams: &str,
    prefix: &str,
    formats: &str,
) -> Result<String, String> {
    let ext = stream_extension(formats);
    let cats = array(categories)?;
    let mut names: HashMap<String, String> = HashMap::new();
    let mut cat_list = Vec::new();
    for c in &cats {
        let Some(o) = c.as_object() else { continue };
        let Some(id) = text(o.get("category_id")) else {
            continue;
        };
        let name = text(o.get("category_name")).unwrap_or_else(|| id.clone());
        names.insert(id.clone(), name.clone());
        cat_list.push((id, name));
    }
    let entries = array(streams)?;
    struct S {
        id: String,
        num: Option<i64>,
        name: String,
        icon: Option<String>,
        epg: Option<String>,
        cat: Option<String>,
    }
    let list: Vec<S> = entries
        .iter()
        .filter_map(|e| {
            let o = e.as_object()?;
            let id = text(o.get("stream_id"))?;
            Some(S {
                num: int(o.get("num")),
                name: text(o.get("name")).unwrap_or_else(|| format!("Channel {id}")),
                icon: text(o.get("stream_icon")),
                epg: text(o.get("epg_channel_id")),
                cat: text(o.get("category_id")),
                id,
            })
        })
        .collect();

    let mut out = Out::default();
    let n = |x: usize| x.to_string();
    out.record(
        "S",
        &[
            &n(list.len()),
            &n(entries.len() - list.len()),
            &n(cat_list.len()),
            &n(cats.len() - cat_list.len()),
        ],
    );
    let mut per_cat: HashMap<&str, usize> = HashMap::new();
    for s in &list {
        if let Some(c) = &s.cat {
            *per_cat.entry(c.as_str()).or_default() += 1;
        }
    }
    for (id, name) in &cat_list {
        out.record(
            "K",
            &[name, &n(per_cat.get(id.as_str()).copied().unwrap_or(0))],
        );
    }

    let tags = detect(list.iter().map(|s| s.name.as_str()));
    let mut countries: Vec<(String, usize)> = Vec::new();
    let mut stripped: Vec<(String, usize)> = Vec::new();
    let bump = |v: &mut Vec<(String, usize)>, k: &str| match v.iter_mut().find(|e| e.0 == k) {
        Some(e) => e.1 += 1,
        None => v.push((k.to_string(), 1)),
    };
    let channels: Vec<Channel> = list
        .iter()
        .map(|s| {
            let group = s
                .cat
                .as_ref()
                .map(|c| names.get(c).cloned().unwrap_or_else(|| c.clone()));
            let country = country_of(&s.name, &tags, s.epg.as_deref(), group.as_deref());
            let name = strip(&s.name, &tags);
            bump(&mut countries, country.as_deref().unwrap_or("none"));
            if name != s.name {
                bump(&mut stripped, &s.name.chars().take(2).collect::<String>());
            }
            Channel {
                id: format!("{SOURCE_ID}:{}", s.id),
                source: SOURCE_ID,
                name: name.to_string(),
                number: s.num,
                group,
                logo: logo_for(&s.name, s.icon.as_deref()),
                stream: format!("{prefix}{}.{ext}", encode(&s.id)),
                guide_id: s.epg.clone(),
                network: network_for(&s.name),
                country,
                number_label: None,
            }
        })
        .collect();
    countries.sort_by_key(|c| std::cmp::Reverse(c.1));
    let join = |v: &[(String, usize)]| {
        v.iter()
            .map(|(k, c)| format!("{k}:{c}"))
            .collect::<Vec<_>>()
            .join(",")
    };
    out.record("N", &[&join(&countries)]);
    out.record("R", &[&join(&stripped)]);
    for c in &channels {
        out.channel(c);
    }
    Ok(out.0)
}

/// A stream id in a URL, as Java's URLEncoder does it, but spaces as %20.
fn encode(s: &str) -> String {
    let mut o = String::with_capacity(s.len());
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'*' | b'_') {
            o.push(b as char);
        } else {
            o.push_str(&format!("%{b:02X}"));
        }
    }
    o
}

static SERVICE_SLOT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)^\s*(?:US |CA )?\((ESPN\+|Peacock|Paramount|SN\+|TSN\+)\s*\d+\)").unwrap()
});
const TV_LOGOS: &str = "https://raw.githubusercontent.com/tv-logo/tv-logos/main/countries/";

fn service(name: &str) -> Option<String> {
    Some(SERVICE_SLOT.captures(name)?.get(1)?.as_str().to_uppercase())
}

/// The single service a slot belongs to, from its name: its category names two ("Peacock & Paramount").
pub fn network_for(name: &str) -> Option<String> {
    let s = match service(name)?.as_str() {
        "ESPN+" => "ESPN+",
        "PEACOCK" => "Peacock",
        "PARAMOUNT" => "Paramount+",
        "SN+" => "Sportsnet+",
        "TSN+" => "TSN+",
        _ => return None,
    };
    Some(s.into())
}

/// The provider's logo, or where it has none (ESPN+) or the same stand-in for every slot (Peacock,
/// Paramount, SN+, TSN+), the service's own, from the public tv-logos collection (no TSN+ logo
/// there, so TSN's).
pub fn logo_for(name: &str, icon: Option<&str>) -> Option<String> {
    if let Some(i) = icon.filter(|i| !i.to_ascii_lowercase().ends_with("/example.png")) {
        return Some(i.to_string());
    }
    let path = match service(name)?.as_str() {
        "ESPN+" => "united-states/espn-plus-us.png",
        "PEACOCK" => "united-states/nbc-peacock-flat-us.png",
        "PARAMOUNT" => "united-states/paramount-plus-us.png",
        "SN+" => "canada/sportsnet-snnowplus-ca.png",
        "TSN+" => "canada/tsn-ca.png",
        _ => return None,
    };
    Some(format!("{TV_LOGOS}{path}"))
}

// Region tags in front of channel names ("US MLB 03: …", "CA (TSN+ 006) | …", "UK◈ Sky Sports"):
// known region codes always come off, and any other two-capital start used on AUTO_DETECT_MIN or
// more channels is taken as a new one. Rare two-letter starts are real names ("TV Asia", "CW").
const KNOWN: [&str; 19] = [
    "US", "CA", "UK", "GB", "EN", "MX", "IT", "SG", "AU", "NZ", "IE", "FR", "DE", "ES", "PT", "BR",
    "NL", "PH", "ZA",
];
pub const AUTO_DETECT_MIN: usize = 20;

/// Two capitals, then the provider's separator (spaces and/or "◈"): the tag and where the name starts.
fn prefix(name: &str) -> Option<(&str, usize)> {
    let b = name.as_bytes();
    if b.len() < 3 || !b[0].is_ascii_uppercase() || !b[1].is_ascii_uppercase() {
        return None;
    }
    let rest = &name[2..];
    let spaces = |s: &str| s.len() - s.trim_start_matches(is_space).len();
    let lead = spaces(rest);
    if let Some(after) = rest[lead..].strip_prefix('◈') {
        return Some((&name[..2], name.len() - after.len() + spaces(after)));
    }
    (lead > 0).then(|| (&name[..2], 2 + lead))
}

/// Java's `\s`: ASCII space, tab, line breaks, vertical tab, form feed.
fn is_space(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\n' | '\u{0B}' | '\u{0C}' | '\r')
}

/// Tags to strip for this provider's list: the known ones plus any used on many channels.
pub fn detect<'a>(names: impl Iterator<Item = &'a str>) -> HashSet<String> {
    let mut counts: HashMap<&str, usize> = HashMap::new();
    for n in names {
        if let Some((tag, _)) = prefix(n) {
            *counts.entry(tag).or_default() += 1;
        }
    }
    let mut tags: HashSet<String> = KNOWN.iter().map(|s| s.to_string()).collect();
    tags.extend(
        counts
            .into_iter()
            .filter(|(_, n)| *n >= AUTO_DETECT_MIN)
            .map(|(t, _)| t.to_string()),
    );
    tags
}

/// The country `name` is from: its region tag (the provider's own marking), else a category named
/// "USA …" (Sep 27), else its guide id's ending ("BBCAmerica.us").
pub fn country_of(
    name: &str,
    tags: &HashSet<String>,
    guide_id: Option<&str>,
    category: Option<&str>,
) -> Option<String> {
    if let Some((tag, _)) = prefix(name).filter(|(t, _)| tags.contains(*t)) {
        let c = match tag {
            "UK" => Some("GB"),
            "EN" => None,
            t if KNOWN.contains(&t) => Some(t),
            _ => None,
        };
        if let Some(c) = c {
            return Some(c.into());
        }
    }
    if category.is_some_and(|c| USA.is_match(c)) {
        return Some("US".into());
    }
    let g = guide_id?.as_bytes();
    let n = g.len();
    if n < 3 || g[n - 3] != b'.' || !g[n - 2].is_ascii_lowercase() || !g[n - 1].is_ascii_lowercase()
    {
        return None;
    }
    let suffix = std::str::from_utf8(&g[n - 2..]).ok()?.to_ascii_uppercase();
    let suffix = if suffix == "UK" {
        "GB".to_string()
    } else {
        suffix
    };
    ISO_COUNTRIES
        .split(' ')
        .any(|c| c == suffix)
        .then_some(suffix)
}

static USA: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\bUSA\b").unwrap());

/// Real country codes only (Java's Locale.getISOCountries): one guide id ends ".hc", which isn't one.
const ISO_COUNTRIES: &str = "AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN BO BQ BR BS BT BV BW BY BZ CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG EH ER ES ET FI FJ FK FM FO FR GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GS GT GU GW GY HK HM HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM JO JP KE KG KH KI KM KN KP KR KW KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS MT MU MV MW MX MY MZ NA NC NE NF NG NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM PN PR PS PT PW PY QA RE RO RS RU RW SA SB SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC TD TF TG TH TJ TK TL TM TN TO TR TT TV TW TZ UA UG UM US UY UZ VA VC VE VG VI VN VU WF WS YE YT ZA ZM ZW";

/// `name` without its region tag, if it has one of `tags`; unchanged if nothing would be left.
pub fn strip<'a>(name: &'a str, tags: &HashSet<String>) -> &'a str {
    match prefix(name) {
        Some((tag, at)) if tags.contains(tag) => match name[at..].trim() {
            "" => name,
            rest => rest,
        },
        _ => name,
    }
}

/// One channel's guide (get_simple_data_table, or get_short_epg, same shape):
/// {"epg_listings":[{"title":…,"start_timestamp":…,"stop_timestamp":…}]}, the listings from
/// `from` to `until` (epoch seconds) as `P` records by start, episode markers split off the plot.
/// First an `S` record: listings that couldn't be read.
pub fn guide(body: &str, channel_id: &str, from: i64, until: i64) -> Result<String, String> {
    let root = root(body)?;
    let entries = match root
        .as_object()
        .and_then(|o| o.get("epg_listings"))
        .and_then(Value::as_array)
    {
        Some(a) => a.as_slice(),
        None if root.as_array().is_some_and(Vec::is_empty) => &[],
        None => return Err(BAD_LIST.into()),
    };
    let mut outside = 0;
    let mut list: Vec<Programme> = entries
        .iter()
        .filter_map(|e| {
            let o = e.as_object()?;
            let start = long(o.get("start_timestamp"))?;
            let end = long(o.get("stop_timestamp"))?;
            if end <= from || start >= until {
                outside += 1;
                return None;
            }
            let title = without_superscript_tags(&decode_maybe_base64(&text(o.get("title"))?));
            if title.is_empty() {
                return None;
            }
            let description = text(o.get("description")).map(|d| decode_maybe_base64(&d));
            let (episode, plot) = split_episode(description.as_deref());
            Some(Programme {
                channel_id: channel_id.into(),
                title,
                start,
                end,
                description: plot,
                episode,
            })
        })
        .collect();
    list.sort_by_key(|p| p.start);
    let mut out = Out::default();
    out.record("S", &[&(entries.len() - list.len() - outside).to_string()]);
    for p in &list {
        out.programme(p);
    }
    Ok(out.0)
}

static EPISODE_LINE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)^S(\d{1,3})\s*E(\d{1,4})\b[\s:.\-–—|]*(.*)$").unwrap());
const MAX_EPISODE_TITLE: usize = 80;

/// The episode and the plot, when a description's first line is an episode marker ("S02 E08 Big
/// City Mysteries", the plot on the next line). Anything else is all plot.
pub fn split_episode(description: Option<&str>) -> (Option<String>, Option<String>) {
    let Some(text) = description.map(str::trim).filter(|t| !t.is_empty()) else {
        return (None, None);
    };
    let lines: Vec<&str> = text
        .split("\r\n")
        .flat_map(|l| l.split(['\n', '\r']))
        .collect();
    let Some(m) = EPISODE_LINE.captures(lines[0].trim()) else {
        return (None, Some(text.into()));
    };
    let title = m.get(3).map_or("", |t| t.as_str());
    if lines.len() == 1 && title.encode_utf16().count() > MAX_EPISODE_TITLE {
        return (None, Some(text.into()));
    }
    let num = |g| m.get(g).and_then(|x| x.as_str().parse::<i64>().ok());
    let episode = episode_label(num(1), num(2), Some(title));
    let plot = lines[1..].join("\n");
    (episode, there(&plot))
}

/// Drops tags written in raised Unicode letters ("ᴸⁱᵛᵉ", "ᴴᴰ"): superscripts, subscripts, phonetic
/// small capitals and modifier letters. Ordinary letters in any script stay.
pub fn without_superscript_tags(text: &str) -> String {
    let kept: String = text
        .chars()
        .filter(|c| !matches!(c, '\u{02B0}'..='\u{02FF}' | '\u{1D00}'..='\u{1DBF}' | '\u{2070}'..='\u{209F}'))
        .collect();
    let mut out = String::with_capacity(kept.len());
    let mut run = 0;
    for c in kept.chars() {
        if is_space(c) {
            run += 1;
            if run == 1 {
                out.push(c);
            } else if run == 2 {
                out.pop();
                out.push(' ');
            }
        } else {
            run = 0;
            out.push(c);
        }
    }
    out.trim().to_string()
}

/// Base64 as Java decodes it: stray bits after the last byte are let through.
static LENIENT: base64::engine::GeneralPurpose = base64::engine::GeneralPurpose::new(
    &base64::alphabet::STANDARD,
    base64::engine::GeneralPurposeConfig::new().with_decode_allow_trailing_bits(true),
);

/// Base64 text decodes to readable UTF-8; anything else is taken as already plain ("News" decodes
/// to bytes that aren't text).
pub fn decode_maybe_base64(text: &str) -> String {
    let b = text.as_bytes();
    let body = text.trim_end_matches('=');
    let looks = !text.is_empty()
        && text.len().is_multiple_of(4)
        && b.len() - body.len() <= 2
        && !body.is_empty()
        && body
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || c == b'+' || c == b'/');
    if !looks {
        return text.to_string();
    }
    let Ok(bytes) = LENIENT.decode(text) else {
        return text.to_string();
    };
    let Ok(decoded) = String::from_utf8(bytes) else {
        return text.to_string();
    };
    if decoded
        .chars()
        .any(|c| c == '\u{FFFD}' || (c.is_control() && c != '\n'))
    {
        return text.to_string();
    }
    decoded.trim().to_string()
}

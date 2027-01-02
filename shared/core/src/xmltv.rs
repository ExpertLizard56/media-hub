//! XMLTV guides (the kind a playlist's url-tvg points to):
//!
//! ```text
//! <programme start="20261012200000 -0400" stop="20261012210000 -0400" channel="wave.us">
//!   <title>The Voice</title><sub-title>…</sub-title><desc>…</desc>
//!   <episode-num system="onscreen">S28E07</episode-num>
//! </programme>
//! ```
//!
//! Read as it downloads ([Guide::feed]), one programme at a time, keeping only the wanted channels
//! in the time asked for: a provider's guide can be hundreds of megabytes. Was Kotlin regexes, one
//! compiled per attribute per programme; now plain byte searches.

use crate::out::{Out, Programme, episode_label, epoch};
use regex_lite::Regex;
use std::collections::{HashMap, HashSet};
use std::sync::LazyLock;

pub struct Guide {
    /// Guide id to channel id.
    wanted: HashMap<String, String>,
    /// Channel ids in the order asked for, each once.
    ids: Vec<String>,
    from_ms: i64,
    until_ms: i64,
    pending: Vec<u8>,
    found: HashMap<String, Vec<Programme>>,
}

const OPEN: &[u8] = b"<programme";
const CLOSE: &[u8] = b"</programme>";

impl Guide {
    /// `wanted`: (guide id, channel id) pairs; a later pair for the same guide id wins.
    pub fn new(wanted: Vec<(String, String)>, from_ms: i64, until_ms: i64) -> Self {
        let mut seen = HashSet::new();
        let map: HashMap<String, String> = wanted.into_iter().collect();
        let ids = map
            .values()
            .filter(|id| seen.insert((*id).clone()))
            .cloned()
            .collect();
        Guide {
            wanted: map,
            ids,
            from_ms,
            until_ms,
            pending: Vec::new(),
            found: HashMap::new(),
        }
    }

    pub fn feed(&mut self, data: &[u8]) {
        self.pending.extend_from_slice(data);
        let mut done = 0;
        loop {
            let Some(open) = find(&self.pending, OPEN, done) else {
                // Keep a tail long enough to hold a "<programme" split across reads.
                done = done.max(self.pending.len().saturating_sub(16));
                break;
            };
            let Some(close) = find(&self.pending, CLOSE, open) else {
                done = open;
                break;
            };
            let text = String::from_utf8_lossy(&self.pending[open..close]).into_owned();
            if let Some(p) = self.programme(&text) {
                self.found.entry(p.channel_id.clone()).or_default().push(p);
            }
            done = close + CLOSE.len();
        }
        self.pending.drain(..done);
    }

    /// `G` and `P` records: every wanted channel, with its programmes (one per start time) by start.
    pub fn finish(mut self) -> String {
        for list in self.found.values_mut() {
            let mut starts = HashSet::new();
            list.retain(|p| starts.insert(p.start));
        }
        let mut out = Out::default();
        out.guide(&self.ids, &mut self.found);
        out.0
    }

    fn programme(&self, text: &str) -> Option<Programme> {
        let tag = &text[..text.find('>')?];
        let id = self.wanted.get(&unescape(attribute(tag, "channel")?))?;
        let start = time(attribute(tag, "start")?)?;
        let end = time(attribute(tag, "stop")?)?;
        if end * 1000 <= self.from_ms || start * 1000 >= self.until_ms {
            return None;
        }
        let title = element(text, "title")?;
        // "S28E07" shown as is; xmltv_ns ("27.6.") counts from 0.
        let onscreen = ONSCREEN.captures(text);
        let ns = XMLTV_NS.captures(text);
        let num = |c: &Option<regex_lite::Captures>, g: usize, add: i64| {
            c.as_ref()
                .and_then(|c| c.get(g)?.as_str().parse::<i64>().ok())
                .map(|n| n + add)
        };
        let season = num(&onscreen, 1, 0).or_else(|| num(&ns, 1, 1));
        let number = num(&onscreen, 2, 0).or_else(|| num(&ns, 2, 1));
        let sub = element(text, "sub-title");
        Some(Programme {
            channel_id: id.clone(),
            title,
            start,
            end,
            description: element(text, "desc"),
            episode: episode_label(season, number, sub.as_deref()),
        })
    }
}

static ONSCREEN: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r#"(?i)<episode-num[^>]*system="onscreen"[^>]*>\s*S(\d+)\s*E(\d+)"#).unwrap()
});
static XMLTV_NS: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r#"<episode-num[^>]*system="xmltv_ns"[^>]*>\s*(\d+)\s*\.\s*(\d+)"#).unwrap()
});

fn find(hay: &[u8], needle: &[u8], from: usize) -> Option<usize> {
    let first = needle[0];
    let mut i = from;
    while i + needle.len() <= hay.len() {
        let at = i + hay[i..hay.len() - needle.len() + 1]
            .iter()
            .position(|&b| b == first)?;
        if &hay[at..at + needle.len()] == needle {
            return Some(at);
        }
        i = at + 1;
    }
    None
}

fn word(c: u8) -> bool {
    c.is_ascii_alphanumeric() || c == b'_'
}

/// `name="…"` in a tag, the name standing on its own (not the end of a longer one).
fn attribute<'a>(tag: &'a str, name: &str) -> Option<&'a str> {
    let b = tag.as_bytes();
    let key = format!("{name}=\"");
    let mut from = 0;
    while let Some(at) = tag[from..].find(&key).map(|a| a + from) {
        if at == 0 || !word(b[at - 1]) {
            let v = at + key.len();
            let close = tag[v..].find('"')? + v;
            return Some(&tag[v..close]);
        }
        from = at + 1;
    }
    None
}

/// The first `<name …>…</name>` element's text, unescaped and trimmed; None if empty.
fn element(text: &str, name: &str) -> Option<String> {
    let b = text.as_bytes();
    let open = format!("<{name}");
    let close = format!("</{name}>");
    let mut from = 0;
    while let Some(at) = text[from..].find(&open).map(|a| a + from) {
        let after = at + open.len();
        if after < b.len() && word(b[after]) {
            from = after;
            continue;
        }
        let gt = text[after..].find('>')? + after + 1;
        let end = text[gt..].find(&close)? + gt;
        let v = unescape(&text[gt..end]);
        let v = v.trim();
        return (!v.is_empty()).then(|| v.to_string());
    }
    None
}

/// XMLTV's time, "20261012200000 -0400" (the zone may be missing: UTC), in epoch seconds.
fn time(text: &str) -> Option<i64> {
    let mut parts = text.trim().split(' ');
    let digits: String = parts.next()?.chars().take(14).collect();
    let digits = format!("{digits:0<14}");
    if !digits.bytes().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let n = |a: usize, b: usize| digits[a..b].parse::<i64>().ok();
    let utc = epoch(
        n(0, 4)?,
        n(4, 6)?,
        n(6, 8)?,
        n(8, 10)?,
        n(10, 12)?,
        n(12, 14)?,
    )?;
    let zone = parts.next().unwrap_or("+0000");
    let zb = zone.as_bytes();
    if zb.len() != 5 || !(zb[0] == b'+' || zb[0] == b'-') || !zb[1..].iter().all(u8::is_ascii_digit)
    {
        return None;
    }
    let offset = zone[1..3].parse::<i64>().ok()? * 3600 + zone[3..5].parse::<i64>().ok()? * 60;
    Some(if zb[0] == b'+' {
        utc - offset
    } else {
        utc + offset
    })
}

/// CDATA, numeric character references and the five named ones.
pub fn unescape(text: &str) -> String {
    if !text.contains(['&', '<']) {
        return text.to_string();
    }
    let mut s = String::with_capacity(text.len());
    let mut rest = text;
    // CDATA first: what's inside is taken as is (then still entity-decoded, as before).
    while let Some(a) = rest.find("<![CDATA[") {
        let Some(b) = rest[a + 9..].find("]]>") else {
            break;
        };
        s.push_str(&rest[..a]);
        s.push_str(&rest[a + 9..a + 9 + b]);
        rest = &rest[a + 9 + b + 3..];
    }
    s.push_str(rest);
    if !s.contains('&') {
        return s;
    }
    let mut out = String::with_capacity(s.len());
    let mut rest = s.as_str();
    while let Some(a) = rest.find("&#") {
        out.push_str(&rest[..a]);
        let after = &rest[a + 2..];
        let (hex, digits_from) = if after.starts_with('x') {
            (true, 1)
        } else {
            (false, 0)
        };
        let digits_len = after[digits_from..]
            .bytes()
            .take_while(u8::is_ascii_hexdigit)
            .count();
        let semi = digits_from + digits_len;
        if digits_len > 0 && after.as_bytes().get(semi) == Some(&b';') {
            let d = &after[digits_from..semi];
            let code = if hex {
                u32::from_str_radix(d, 16).ok()
            } else {
                d.parse().ok()
            };
            if let Some(ch) = code.and_then(char::from_u32) {
                out.push(ch);
                rest = &after[semi + 1..];
                continue;
            }
        }
        out.push_str("&#");
        rest = after;
    }
    out.push_str(rest);
    out.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

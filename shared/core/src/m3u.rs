//! M3U playlists (Settings, M3U Playlist): a private IPTV server's, or a tool's like Threadfin.

use crate::out::{Channel, Out};
use std::collections::HashMap;

pub const SOURCE_ID: &str = "playlist";

/// The category channels go in when the playlist doesn't give one.
pub const DEFAULT_GROUP: &str = "Playlist";

/// Whether `text` is a playlist at all.
pub fn is_playlist(text: &str) -> bool {
    text.trim_start_matches(['\u{FEFF}', ' ', '\n', '\r', '\t'])
        .starts_with("#EXTM3U")
}

/// The guide's address the playlist names (url-tvg, or x-tvg-url), if it does.
pub fn guide_url(text: &str) -> Option<String> {
    let header = text
        .lines()
        .find(|l| l.trim_start_matches('\u{FEFF}').starts_with("#EXTM3U"))?;
    let a = attributes(header);
    let url = a.get("url-tvg").or_else(|| a.get("x-tvg-url"))?;
    let first = url.split(',').next()?.trim();
    (!first.is_empty()).then(|| first.to_string())
}

/// The playlist's channels: `U` (its guide's address, if any), then `C` records.
pub fn read(text: &str) -> Result<String, String> {
    if !is_playlist(text) {
        return Err("That link isn't a playlist".into());
    }
    let mut out = Out::default();
    if let Some(url) = guide_url(text) {
        out.record("U", &[&url]);
    }
    for c in channels(text) {
        out.channel(&c);
    }
    Ok(out.0)
}

pub fn channels(text: &str) -> Vec<Channel> {
    let mut channels = Vec::new();
    let mut ids: HashMap<String, u32> = HashMap::new();
    let mut info: Option<&str> = None;
    for raw in text.lines() {
        let line = raw.trim();
        if line.starts_with("#EXTINF") {
            info = Some(line);
        } else if line.is_empty() || line.starts_with('#') {
        } else if let Some(i) = info.take() {
            channels.push(channel(i, line, &mut ids));
        }
    }
    channels
}

fn channel(info: &str, url: &str, ids: &mut HashMap<String, u32>) -> Channel {
    let start = name_start(info);
    let a = attributes(&info[..start]);
    let get = |k: &str| a.get(k).filter(|v| !v.is_empty()).cloned();
    let name = match info[start..].trim() {
        "" => a
            .get("tvg-name")
            .cloned()
            .unwrap_or_else(|| url.to_string()),
        n => n.to_string(),
    };
    // Playlists name these two ways: tvg-chno and tvg-id, or (an HDHomeRun's own) channel-number and channel-id.
    let number = a
        .get("tvg-chno")
        .or_else(|| a.get("channel-number"))
        .filter(|v| !v.is_empty())
        .cloned();
    let guide_id = a
        .get("tvg-id")
        .or_else(|| a.get("channel-id"))
        .filter(|v| !v.is_empty())
        .cloned();
    let key = guide_id
        .clone()
        .or_else(|| get("tvg-name"))
        .unwrap_or_else(|| name.clone());
    // Ids must be unique everywhere downstream: a second channel with the same key gets a count.
    let seen = ids.entry(key.clone()).and_modify(|n| *n += 1).or_insert(1);
    let id = if *seen > 1 {
        format!("{SOURCE_ID}:{key}#{seen}")
    } else {
        format!("{SOURCE_ID}:{key}")
    };
    Channel {
        id,
        source: SOURCE_ID,
        name,
        number: number
            .as_deref()
            .and_then(|n| n.split('.').next()?.parse().ok()),
        number_label: number.filter(|n| n.contains('.')),
        group: Some(get("group-title").unwrap_or_else(|| DEFAULT_GROUP.into())),
        logo: get("tvg-logo"),
        stream: url.to_string(),
        guide_id,
        ..Default::default()
    }
}

/// The name follows the first comma outside the attributes' quotes; it may have commas of its own.
fn name_start(info: &str) -> usize {
    let mut quoted = false;
    for (i, c) in info.char_indices() {
        if c == '"' {
            quoted = !quoted;
        } else if c == ',' && !quoted {
            return i + 1;
        }
    }
    info.len()
}

/// `key="value"` pairs: keys lowercased, values trimmed. A later key wins, as before.
fn attributes(text: &str) -> HashMap<String, String> {
    let b = text.as_bytes();
    let mut found = HashMap::new();
    let mut i = 0;
    while let Some(q) = text[i..].find("=\"").map(|q| q + i) {
        let mut k = q;
        while k > 0 && (b[k - 1].is_ascii_alphanumeric() || b[k - 1] == b'_' || b[k - 1] == b'-') {
            k -= 1;
        }
        let value_start = q + 2;
        let Some(close) = text[value_start..].find('"').map(|c| c + value_start) else {
            break;
        };
        if k < q {
            found.insert(
                text[k..q].to_ascii_lowercase(),
                text[value_start..close].trim().to_string(),
            );
        }
        i = close + 1;
    }
    found
}

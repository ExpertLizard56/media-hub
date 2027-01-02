//! The Music app's core: the hub's library list (several MB for a big library) and the copy kept
//! on the phone, both read into the app's tracks in one pass. Was kotlinx JSON trees, the whole
//! list held twice in memory while it was read.
//!
//! Each track comes back as a `T` record: id, title, artist, album artist, album, track, disc,
//! year, length (ms), stream address, download address, waveform address, cover address, added (ms).
//! A song removed from an album that still has others is an `R` record: id, title, artist, album
//! artist, album, track, disc.

use crate::out::Out;
use serde_json::{Map, Value};

pub const PREFIX: &str = "hub:";

/// The hub's /music/library.json. `base` is the hub's address the tracks play from; `away`: the
/// phone reaches it over the internet, so it streams the small copies.
pub fn library(body: &str, base: &str, away: bool) -> Result<String, String> {
    let root: Value = serde_json::from_str(body).map_err(|e| format!("music library: {e}"))?;
    let mut out = Out::default();
    for o in root
        .get("removed")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter_map(Value::as_object)
    {
        removed(&mut out, o, PREFIX);
    }
    let Some(tracks) = root.get("tracks").and_then(Value::as_array) else {
        return Ok(out.0);
    };
    for o in tracks.iter().filter_map(Value::as_object) {
        let id = string(o, "id");
        if id.trim().is_empty() {
            continue;
        }
        let artist = string(o, "artist").trim().to_string();
        let original = format!("{base}/music/track/{id}");
        let small = if number(o, "mobileBytes") > 0 {
            format!("{original}?quality=mobile")
        } else {
            original.clone()
        };
        // "wave" is when the hub made the shape: a new one has a new address, so the phone's kept copy is replaced.
        let wave = number(o, "wave");
        let wave = if wave > 0 {
            format!("{base}/music/wave/{id}?v={wave}")
        } else {
            String::new()
        };
        let art = if o
            .get("hasArt")
            .is_some_and(|v| v.as_bool() == Some(true) || v.as_str() == Some("true"))
        {
            format!("{base}/music/art/{id}")
        } else {
            String::new()
        };
        let title = string(o, "title").trim().to_string();
        let album_artist = string(o, "albumArtist").trim().to_string();
        track(
            &mut out,
            &[
                &format!("{PREFIX}{id}"),
                if title.is_empty() { "Untitled" } else { &title },
                &artist,
                if album_artist.is_empty() {
                    &artist
                } else {
                    &album_artist
                },
                string(o, "album").trim(),
            ],
            [
                number(o, "track"),
                number(o, "disc"),
                number(o, "year"),
                number(o, "durationMs"),
            ],
            &[if away { &small } else { &original }, &small, &wave, &art],
            number(o, "added"),
        );
    }
    Ok(out.0)
}

/// The library as the app saved it last time (TrackCache's JSON). A track missing its id or
/// address is left out; one marked `removed` has no address.
pub fn saved(body: &str) -> Result<String, String> {
    let root: Value = serde_json::from_str(body).map_err(|e| format!("saved library: {e}"))?;
    let mut out = Out::default();
    for o in root
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(Value::as_object)
    {
        if o.get("removed").and_then(Value::as_bool) == Some(true) {
            removed(&mut out, o, "");
            continue;
        }
        let (id, stream) = (string(o, "id"), string(o, "streamUrl"));
        if o.get("id").is_none_or(Value::is_null) || o.get("streamUrl").is_none_or(Value::is_null) {
            continue;
        }
        let download = string(o, "downloadUrl");
        track(
            &mut out,
            &[
                id,
                string(o, "title"),
                string(o, "artist"),
                string(o, "albumArtist"),
                string(o, "album"),
            ],
            [
                number(o, "track"),
                number(o, "disc"),
                number(o, "year"),
                number(o, "durationMs"),
            ],
            &[
                stream,
                if download.is_empty() {
                    stream
                } else {
                    download
                },
                string(o, "waveUrl"),
                string(o, "artUrl"),
            ],
            number(o, "addedAt"),
        );
    }
    Ok(out.0)
}

fn removed(out: &mut Out, o: &Map<String, Value>, prefix: &str) {
    let (id, artist) = (string(o, "id"), string(o, "artist").trim());
    let album_artist = string(o, "albumArtist").trim();
    if id.is_empty() {
        return;
    }
    out.record(
        "R",
        &[
            &format!("{prefix}{id}"),
            string(o, "title").trim(),
            artist,
            if album_artist.is_empty() {
                artist
            } else {
                album_artist
            },
            string(o, "album").trim(),
            &number(o, "track").to_string(),
            &number(o, "disc").to_string(),
        ],
    );
}

fn track(out: &mut Out, names: &[&str; 5], numbers: [i64; 4], addresses: &[&str; 4], added: i64) {
    let n = numbers.map(|n| n.to_string());
    let added = added.to_string();
    let mut fields: Vec<&str> = names.to_vec();
    fields.extend(n.iter().map(String::as_str));
    fields.extend(addresses.iter().copied());
    fields.push(&added);
    out.record("T", &fields);
}

/// A text field ("" if missing or not text; numbers as written).
fn string<'a>(o: &'a Map<String, Value>, key: &str) -> &'a str {
    o.get(key).and_then(Value::as_str).unwrap_or("")
}

/// A whole number, also when sent as text; 0 if missing or not one.
fn number(o: &Map<String, Value>, key: &str) -> i64 {
    match o.get(key) {
        Some(Value::Number(n)) => n
            .as_i64()
            .or_else(|| n.as_f64().map(|f| f as i64))
            .unwrap_or(0),
        Some(Value::String(s)) => s.trim().parse().unwrap_or(0),
        _ => 0,
    }
}

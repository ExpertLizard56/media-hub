//! Which of an indexer's search results are the album: the right words, no karaoke or tribute
//! versions (unless the album itself is one), a size that fits its length; best quality first.

use std::collections::HashSet;

use super::brainz::AlbumInfo;
use super::fetch::Release;
use super::{fold_words, strip_edition, word_set};

const NOT_THE_ALBUM: &[&str] = &[
    "karaoke", "instrumental", "instrumentals", "tribute", "covers", "cover", "lullaby", "lullabies",
    "acapella", "acappella", "remix", "remixes", "remixed", "live", "demo", "demos", "bootleg",
    "8bit", "piano", "orchestral", "reimagined", "sped", "slowed", "nightcore", "cdm", "cds", "single",
];

const BIGGER_EDITION: &[&str] = &["deluxe", "expanded", "anniversary", "edition", "remaster", "remastered", "bonus", "box", "boxset"];

pub fn match_copies(a: &AlbumInfo, found: &[Release]) -> Vec<Release> {
    let need: Vec<String> = fold_words(&format!("{} {}", a.artist, strip_edition(&a.title)))
        .split_whitespace()
        .map(str::to_string)
        .collect();
    let own = word_set(&format!("{} {}", a.artist, a.title));
    let minutes = a.duration_ms as f64 / 60000.0;
    let mut list: Vec<(Release, i32, usize)> = Vec::new();
    for r in found {
        let words = word_set(&r.title.replace('_', " "));
        let mut ok = need.iter().all(|w| words.contains(w) || w == "the" || w == "and");
        for w in NOT_THE_ALBUM {
            if words.contains(*w) && !own.contains(*w) {
                ok = false;
            }
        }
        if !ok {
            continue;
        }
        let mb = r.bytes as f64 / (1u64 << 20) as f64;
        if minutes > 0.0 && r.bytes > 0 && (mb < minutes * 0.7 || mb > minutes * 45.0) {
            continue; // too small for the whole album (about 96 kbps at least), or far too big
        }
        let mut extra = BIGGER_EDITION.iter().filter(|w| words.contains(**w) && !own.contains(**w)).count();
        extra += words.iter().filter(|w| !own.contains(*w)).count(); // every other word counts a little
        let per_minute = if minutes > 0.0 { mb / minutes } else { 0.0 };
        list.push((r.clone(), copy_quality(&words, per_minute), extra));
    }
    list.sort_by(|a, b| b.1.cmp(&a.1).then(b.0.grabs.cmp(&a.0.grabs)).then(a.2.cmp(&b.2)));
    list.into_iter()
        .map(|(mut r, q, _)| {
            r.quality = quality_name(q).to_string();
            r
        })
        .collect()
}

fn quality_name(q: i32) -> &'static str {
    match q {
        4 => "FLAC",
        3 => "FLAC (hi-res or vinyl)",
        2 => "MP3 320",
        1 => "MP3",
        _ => "",
    }
}

fn copy_quality(words: &HashSet<String>, mb_per_minute: f64) -> i32 {
    let has = |w: &str| words.contains(w);
    let flac = has("flac") || has("lossless");
    let hires = has("24bit")
        || has("24") && (has("bit") || has("96") || has("192") || has("88") || has("176") || has("48") || has("44"))
        || has("96khz")
        || has("192khz")
        || has("hi") && has("res")
        || has("hires")
        || mb_per_minute > 14.0;
    if flac && !hires && !has("vinyl") {
        4
    } else if flac {
        3 // hi-res is several times bigger for no difference on a phone; vinyl rips carry the record's noise
    } else if has("320") || has("320kbps") {
        2
    } else if has("mp3") || has("v0") || has("vbr") {
        1
    } else {
        0
    }
}

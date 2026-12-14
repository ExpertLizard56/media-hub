//! The music tests from the Go hub (music_test.go, musicfetch_test.go, musiclookup_test.go); the tag
//! readers' tests are in tags.rs.

use std::collections::HashSet;
use std::path::PathBuf;

use super::brainz::{AlbumInfo, rank_lookup};
use super::fetch::{Release, inner_path, parse_newznab, safe_name};
use super::matching::match_copies;
use super::wave::{BARS, measure, scale_bars};
use super::{Track, fold_words, mobile, names_from_path, redact, strip_edition};

#[test]
fn names_from_paths() {
    let cases: &[(&str, &str, &str, &str, i64)] = &[
        // Files in one flat folder, titles only.
        ("21 Guns.wav", "21 Guns", "", "", 0),
        ("100 Ways to Hate.wav", "100 Ways to Hate", "", "", 0),
        ("B.Y.O.B..wav", "B.Y.O.B.", "", "", 0),
        ("Dead & Bloated.mp3", "Dead & Bloated", "", "", 0),
        ("Music/Chop Suey.wav", "Chop Suey", "", "Music", 0),
        // The usual layouts.
        ("Green Day/American Idiot/03 - Holiday.flac", "Holiday", "Green Day", "American Idiot", 3),
        ("Green Day/American Idiot (2004)/03. Holiday.flac", "Holiday", "Green Day", "American Idiot", 3),
        ("Green Day/American Idiot/CD1/03 Holiday.flac", "Holiday", "Green Day", "American Idiot", 3),
        ("Green Day - American Idiot [2004]/1-03 Holiday.mp3", "Holiday", "Green Day", "American Idiot", 3),
        ("Green Day - Holiday.mp3", "Holiday", "Green Day", "", 0),
        ("Linkin Park/Linkin Park - Meteora/07 - Numb.mp3", "Numb", "Linkin Park", "Meteora", 7),
    ];
    for &(rel, title, artist, album, track) in cases {
        let got = names_from_path(rel);
        assert_eq!(
            (got.title.as_str(), got.artist.as_str(), got.album.as_str(), got.track),
            (title, artist, album, track),
            "{rel}"
        );
    }
}

#[test]
fn needs_mobile() {
    let cases: &[(&str, i64, i64, bool)] = &[
        ("ADPCM WAV, ~90 kbps", 3_568_188, 321_452, false),
        ("plain 16-bit WAV, 1411 kbps", 42_336_000, 240_000, true),
        ("FLAC, ~900 kbps", 27_000_000, 240_000, true),
        ("320 kbps MP3", 9_600_000, 240_000, false),
        ("no length known", 9_600_000, 0, false),
    ];
    for &(name, bytes, ms, want) in cases {
        let t = Track { id: name.into(), bytes, duration_ms: ms, ..Default::default() };
        assert_eq!(mobile::needs(&t, &HashSet::new()), want, "{name}");
    }
    // One found not worth it isn't tried again.
    let t = Track { id: "flac".into(), bytes: 27_000_000, duration_ms: 240_000, ..Default::default() };
    assert!(!mobile::needs(&t, &HashSet::from(["flac".to_string()])));
}

#[test]
fn measure_wave() {
    // 2 seconds at 8 kHz: silent first half, a steady tone at half volume, a loud click at the end.
    let mut pcm = Vec::new();
    for n in 0..16000 {
        let mut v: i16 = if n >= 8000 { 16000 } else { 0 };
        if n == 15999 {
            v = -32000;
        }
        pcm.extend_from_slice(&v.to_le_bytes());
    }
    let peaks = measure(&pcm[..], 2000).unwrap();
    let bars = scale_bars(&peaks);
    assert_eq!(bars.len(), BARS);
    assert_eq!((bars[0], bars[BARS / 4]), (0, 0), "silence should be 0");
    assert_eq!(bars[BARS - 1], 255, "the loudest slice should be 255");
    assert!(bars[BARS * 3 / 4] >= 240, "a steady tone should be near the top, got {}", bars[BARS * 3 / 4]);
    assert!(measure(&[][..], 0).is_err(), "no length should be an error");
}

const NEWZNAB_SAMPLE: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/">
<channel>
<item>
  <title>Green Day - 21st Century Breakdown (2009) [FLAC]</title>
  <link>https://api.nzbgeek.info/api?t=get&amp;id=abc&amp;apikey=SECRET</link>
  <pubDate>Tue, 12 May 2009 10:00:00 +0000</pubDate>
  <category>Audio &gt; Lossless</category>
  <enclosure url="x" length="123" type="application/x-nzb"/>
  <newznab:attr name="size" value="456789"/>
  <newznab:attr name="grabs" value="42"/>
</item>
<item><title></title><link>skip-me</link></item>
</channel>
</rss>"#;

#[test]
fn newznab() {
    let got = parse_newznab(NEWZNAB_SAMPLE.as_bytes()).unwrap();
    assert_eq!(got.len(), 1);
    let r = &got[0];
    assert_eq!((r.bytes, r.grabs, r.posted.as_str()), (456789, 42, "2009-05-12"));
    assert_eq!(r.title, "Green Day - 21st Century Breakdown (2009) [FLAC]");
    assert_eq!(r.category, "Audio > Lossless");
    assert_eq!(r.link, "https://api.nzbgeek.info/api?t=get&id=abc&apikey=SECRET");
    assert_eq!(r.id.len(), 16);
    // The link (with the key) never goes to the app.
    assert!(!serde_json::to_string(r).unwrap().contains("SECRET"));
    let err = parse_newznab(br#"<error code="100" description="Incorrect user credentials"/>"#).unwrap_err();
    assert_eq!(err, "indexer error 100: Incorrect user credentials");
    assert!(parse_newznab(b"").is_err());
    assert!(parse_newznab(b"<rss><channel></rss>").is_err());
}

#[test]
fn safe_names() {
    for (input, want) in [
        ("Green Day - Dookie (1994) [FLAC]", "Green Day - Dookie (1994) [FLAC]"),
        ("../../etc/passwd", "_.._etc_passwd"),
        (r"a/b\c:d", "a_b_c_d"),
        ("   ", "download"),
        ("..", "download"),
    ] {
        assert_eq!(safe_name(input), want, "{input}");
    }
    let long = "é".repeat(100); // 200 bytes: cut at a character, not mid-way
    assert_eq!(safe_name(&long).len(), 150);
}

#[test]
fn redacts() {
    let got = redact("GET https://x/?apikey=SECRET failed", &["SECRET", ""]);
    assert!(!got.contains("SECRET"), "{got}");
}

#[test]
fn matches_copies() {
    let a = AlbumInfo { title: "Dookie".into(), artist: "Green Day".into(), duration_ms: 40 * 60000, ..Default::default() };
    let mb: i64 = 1 << 20;
    let rel = |id: &str, title: &str, bytes: i64| Release { id: id.into(), title: title.into(), bytes, ..Default::default() };
    let found = vec![
        rel("lullaby", "Dookie Lullabies Lullaby Covers of Green Days Dookie FLAC", 200 * mb),
        rel("mp3", "Green Day - Dookie (1994) MP3 320kbps", 95 * mb),
        rel("flac", "Green.Day-Dookie.1994.FLAC", 280 * mb),
        rel("hires", "Green Day-Dookie 30th Anniversary Deluxe Edition-24BIT-WEB-FLAC-2023", 1400 * mb),
        rel("single", "Green Day - Dookie Single FLAC", 30 * mb),
        rel("tiny", "Green Day - Dookie FLAC", 10 * mb),
        rel("other", "Green Day - Nimrod FLAC", 300 * mb),
        rel("karaoke", "Green Day - Dookie Karaoke FLAC", 300 * mb),
    ];
    let ids: Vec<String> = match_copies(&a, &found).into_iter().map(|r| r.id).collect();
    assert_eq!(ids.join(","), "flac,hires,mp3");
    // A live album keeps its live copies.
    let live = AlbumInfo { title: "Bullet in a Bible (Live)".into(), artist: "Green Day".into(), duration_ms: 70 * 60000, ..Default::default() };
    assert_eq!(match_copies(&live, &[rel("x", "Green Day - Bullet In A Bible Live FLAC", 500 * mb)]).len(), 1);
}

#[test]
fn fold_and_edition() {
    assert_eq!(fold_words("Simon & Garfunkel’s  Greatest-Hits!"), "simon and garfunkels greatest hits");
    assert_eq!(strip_edition("Dookie (30th Anniversary Deluxe)"), "Dookie");
    assert_eq!(inner_path("Release/CD1/01 Song.flac"), PathBuf::from("CD1").join("01 Song.flac"));
    assert_eq!(inner_path("01 Song.flac"), PathBuf::from("01 Song.flac"));
    assert_eq!(inner_path("Release/../x.flac"), PathBuf::from("download").join("x.flac"));
}

fn album(id: &str, title: &str, artist: &str, kind_type: &str) -> AlbumInfo {
    AlbumInfo { id: id.into(), title: title.into(), artist: artist.into(), kind_type: kind_type.into(), releases: 1, ..Default::default() }
}

#[test]
fn ranks_lookups() {
    let dookie = AlbumInfo { releases: 30, ..album("1", "Dookie", "Green Day", "Album") };
    let demos = AlbumInfo { secondary: true, ..album("2", "Dookie Demos", "Green Day", "Album") };
    let lullaby = album("3", "Dookie Lullabies: Lullaby Covers of Green Day's Dookie", "Sparrow Sleeps", "Album");
    let single = album("4", "Dookie", "Someone", "Single");
    let their_ep = album("5", "Rocky & Blade", "Dookie & SKAV", "EP");

    // "dookie" is also an artist's name: the well-known album still comes first.
    let got = rank_lookup("dookie", &[their_ep], &[demos, lullaby.clone(), single, dookie.clone()]);
    let ids: String = got.iter().map(|a| a.id.as_str()).collect();
    assert_eq!(ids, "152", "album, the artist's EP, demos; no lullabies or singles");

    // Typing the word keeps it.
    assert_eq!(rank_lookup("dookie lullabies", &[], &[lullaby]).len(), 1);

    // An artist's name: their own albums, no duplicates.
    assert_eq!(rank_lookup("green day", std::slice::from_ref(&dookie), std::slice::from_ref(&dookie)).len(), 1);

    // An artist's discography comes under headings, each newest first; others' albums after.
    let kc = |id: &str, title: &str, t: &str, year: i64| AlbumInfo { year, releases: 0, ..album(id, title, "King Crimson", t) };
    let red = kc("r", "Red", "Album", 1974);
    let thrak = kc("t", "THRAK", "Album", 1995);
    let vrooom = kc("v", "VROOOM", "EP", 1994);
    let usa = AlbumInfo { secondary: true, kind: "Live".into(), votes: 3, ..kc("u", "USA", "Album", 1975) };
    let archive = AlbumInfo { secondary: true, kind: "Live".into(), ..kc("a", "Live in Some Town", "Album", 2025) };
    let guide = AlbumInfo { secondary: true, kind: "Compilation".into(), ..kc("g", "A Young Person's Guide to King Crimson", "Album", 1976) };
    let songbook = AlbumInfo { year: 2005, releases: 0, ..album("s", "King Crimson Songbook", "The Crimson Jazz Trio", "Album") };
    let got = rank_lookup("king crimson", &[guide.clone(), archive, usa, red, vrooom, thrak], &[songbook.clone(), guide]);
    let order: String = got.iter().map(|a| format!("{}:{} ", a.id, a.group)).collect();
    assert_eq!(order, "t:Albums r:Albums v:EPs u:Live albums a:Live albums g:Compilations s:More ");
    let got = rank_lookup("king crimson songbook", &[], &[songbook]);
    assert_eq!(got[0].group, "Albums", "with nothing before them, others' albums go under Albums");
}

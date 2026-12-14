//! The Go catalog tests (catalog_test, catalogrecord_test, catalogsources_test, catalogfiles_test,
//! catalogtitles_test, catalogdevices_test), ported.

use std::collections::HashMap;
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::body::Body;
use axum::extract::Request;
use axum::http::StatusCode;
use axum::response::IntoResponse;
use chrono::{DateTime, Local, TimeZone};
use serde_json::Value;

use super::*;
use crate::hub::{GoTime, Options};
use crate::router_tests::{call, test_app};

fn local(y: i32, mo: u32, d: u32, h: u32) -> DateTime<Local> {
    Local.with_ymd_and_hms(y, mo, d, h, 0, 0).unwrap()
}

fn go_time(t: DateTime<Local>) -> GoTime {
    GoTime(t.fixed_offset())
}

fn test_catalog(dir: &Path, at: DateTime<Local>) -> Catalog {
    let mut c = Catalog::new("", dir, "test");
    c.pause = Duration::ZERO;
    c.set_now(at);
    c
}

fn movie(id: i64, released: &str, genres: &[i64]) -> Movie {
    Movie { id, released: released.into(), genre_ids: genres.to_vec(), ..Default::default() }
}

fn write(dir: &Path, name: &str, body: &str) {
    std::fs::write(dir.join(name), body).unwrap();
}

/// A local HTTP server for the outside services; gives its address.
async fn serve(router: axum::Router) -> String {
    let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = l.local_addr().unwrap();
    tokio::spawn(async move { axum::serve(l, router).await.unwrap() });
    format!("http://{addr}")
}

#[test]
fn seed_loads() {
    let d = tempfile::tempdir().unwrap();
    let c = test_catalog(d.path(), Local::now());
    let s = c.state.lock().unwrap();
    assert!(s.seed.tags.len() >= 1000 && s.seed.holidays.len() >= 5, "seed: {} tagged, {} holidays", s.seed.tags.len(), s.seed.holidays.len());
}

#[test]
fn holiday_span_cases() {
    for (start, end, day, inside) in [
        ("10-01", "11-02", "10-31", true),
        ("10-01", "11-02", "11-03", false),
        ("12-26", "01-05", "12-31", true),
        ("12-26", "01-05", "01-03", true),
        ("12-26", "01-05", "01-06", false),
        ("12-26", "01-05", "12-25", false),
    ] {
        assert_eq!(holiday_span(start, end, day).is_some(), inside, "{start}..{end} on {day}");
    }
    assert_eq!(holiday_span_len("12-26", "01-05", "12-30").unwrap().0, 11);
}

#[test]
fn holiday_today_picks_shortest() {
    let d = tempfile::tempdir().unwrap();
    let c = test_catalog(d.path(), Local::now());
    let mut s = c.state.lock().unwrap();
    s.seed.holidays = vec![
        Holiday { name: "Summer".into(), start: "06-01".into(), end: "08-31".into(), ids: vec![] },
        Holiday { name: "Independence Day".into(), start: "06-25".into(), end: "07-10".into(), ids: vec![] },
    ];
    assert_eq!(s.holiday_today(local(2026, 7, 4, 12)).map(|h| h.name.as_str()), Some("Independence Day"));
    assert_eq!(s.holiday_today(local(2026, 8, 4, 12)).map(|h| h.name.as_str()), Some("Summer"));
    assert!(s.holiday_today(local(2026, 9, 4, 12)).is_none());
}

#[test]
fn tags_and_corrections() {
    let d = tempfile::tempdir().unwrap();
    let c = test_catalog(d.path(), Local::now());
    let mut s = c.state.lock().unwrap();
    s.seed = Seed {
        tags: HashMap::from([("1".to_string(), vec!["Animation (Kids)".to_string()])]),
        holidays: vec![Holiday { name: "Christmas".into(), start: "11-20".into(), end: "12-25".into(), ids: vec![1] }],
    };
    let seeded = movie(1, "", &[16, 10751, 35]);
    assert_eq!(s.tags_for(&seeded), ["Animation (Kids)", "Family", "Comedy", "Christmas"]);
    assert_eq!(s.tags_for(&movie(2, "", &[16, 10751])), ["Animation (Kids)", "Family"]);
    assert_eq!(s.tags_for(&movie(3, "", &[16, 18])), ["Animation", "Drama"]);
    write(d.path(), "corrections.json", r#"{"1": ["Horror"]}"#);
    s.load_corrections(d.path(), Local::now(), true);
    assert_eq!(s.tags_for(&seeded), ["Horror"]);
}

#[test]
fn lineup_same_all_day_and_push_down() {
    let d = tempfile::tempdir().unwrap();
    let day = local(2026, 3, 3, 9);
    let c = test_catalog(d.path(), day);
    {
        let mut s = c.state.lock().unwrap();
        s.seed = Seed::default();
        for i in 1..=60 {
            let mut m = movie(i, "2001-01-01", &[27]);
            m.title = "M".into();
            m.rating = 7.0;
            m.votes = 1000 * i;
            s.movies.insert(i, m);
        }
    }
    let first = c.row("tag-horror").expect("row");
    assert_eq!(first.movies.len(), 60);
    c.set_now(day + chrono::Duration::hours(10));
    c.state.lock().unwrap().lineup_day = String::new(); // as if worked out again later the same day
    let again = c.row("tag-horror").unwrap();
    for i in 0..first.movies.len() {
        assert_eq!(first.movies[i].id, again.movies[i].id, "order changed within the day at {i}");
    }
    let top: Vec<i64> = first.movies[..FIRST_SCREEN].iter().map(|m| m.id).collect();
    c.set_now(day + chrono::Duration::days(1));
    let next = c.row("tag-horror").unwrap();
    let stayed = next.movies[..FIRST_SCREEN].iter().filter(|m| top.contains(&m.id)).count();
    assert!(stayed <= FIRST_SCREEN / 2, "{stayed} of yesterday's first screen are still on it");
}

#[test]
fn rows_leave_out_small_tags_and_unreleased() {
    let d = tempfile::tempdir().unwrap();
    let c = test_catalog(d.path(), local(2026, 3, 3, 9));
    {
        let mut s = c.state.lock().unwrap();
        s.seed = Seed::default();
        for i in 1..=10 {
            s.movies.insert(i, movie(i, "2000-01-01", &[37]));
        }
        for i in 11..=13 {
            s.movies.insert(i, movie(i, "2000-01-01", &[10752]));
        }
        s.movies.insert(14, movie(14, "2026-02-20", &[37]));
        s.movies.insert(15, movie(15, "2026-12-01", &[37]));
    }
    let ids: Vec<String> = c.rows().into_iter().map(|r| r.id).collect();
    assert_eq!(ids.join(","), "new,tag-western");
    assert_eq!(c.row("tag-western").unwrap().movies.len(), 11, "the unreleased one left out");
}

#[tokio::test]
async fn refresh_from_tmdb() {
    let srv = serve(axum::Router::new().fallback(|req: Request| async move {
        let q = req.uri().query().unwrap_or("");
        if !q.split('&').any(|p| p == "api_key=abc") {
            return (StatusCode::UNAUTHORIZED, "no key").into_response();
        }
        let path = req.uri().path();
        if path == "/discover/movie" {
            r#"{"results":[{"id":500,"title":"Found","release_date":"1999-05-01","vote_average":8,"vote_count":900,"genre_ids":[27]}]}"#.into_response()
        } else if path.starts_with("/movie/500") {
            r#"{"id":500,"title":"Found","release_date":"1999-05-01","runtime":101,"genres":[{"id":27}],"external_ids":{"imdb_id":"tt0000500"}}"#.into_response()
        } else {
            (StatusCode::NOT_FOUND, r#"{"status_code":34}"#).into_response()
        }
    }))
    .await;
    let d = tempfile::tempdir().unwrap();
    let mut c = test_catalog(d.path(), local(2026, 3, 3, 9));
    c.key = "abc".into();
    c.tmdb = srv;
    c.state.lock().unwrap().seed = Seed { tags: HashMap::from([("77".to_string(), vec!["Drama".to_string()])]), holidays: vec![] };
    c.refresh_now().await;
    let m = c.movie(500).expect("movie 500");
    assert!(m.imdb == "tt0000500" && m.runtime == 101 && m.year() == 1999, "movie 500: {m:?}");
    assert!(c.movie(77).is_none(), "a seeded movie TMDB doesn't know should be dropped");
    let again = Catalog::new("abc", d.path(), "test");
    assert!(again.movie(500).is_some() && !again.state.lock().unwrap().last_refresh.is_zero(), "not saved");
}

fn app_with(dir: &Path, c: Catalog) -> crate::App {
    let mut app = test_app(dir, Options::default());
    app.catalog = Arc::new(c);
    app
}

#[tokio::test]
async fn stremio_catalog() {
    let d = tempfile::tempdir().unwrap();
    let cat = tempfile::tempdir().unwrap();
    let mut c = test_catalog(cat.path(), local(2026, 3, 3, 9));
    c.key = "x".into();
    {
        let mut s = c.state.lock().unwrap();
        s.seed = Seed::default();
        for i in 1..=130 {
            let mut m = movie(i, "2000-01-01", &[37]);
            m.title = "M".into();
            s.movies.insert(i, m);
        }
        s.movies.get_mut(&1).unwrap().imdb = "tt1".into();
    }
    let app = app_with(d.path(), c);
    let get = async |path: &str| -> Value {
        let (s, h, b) = call(&app, "GET", path, "192.168.1.5", false).await;
        assert!(s == StatusCode::OK && h.get("access-control-allow-origin").is_some_and(|v| v == "*"), "{path}: {s}");
        serde_json::from_str(&b).unwrap()
    };
    let man = get("/stremio/manifest.json").await;
    assert!(!man["version"].as_str().unwrap_or("").is_empty() && !man["catalogs"].as_array().unwrap().is_empty(), "manifest: {man}");
    let page = get("/stremio/catalog/movie/tag-western.json").await;
    assert_eq!(page["metas"].as_array().unwrap().len(), crate::stremio::PAGE);
    let page = get("/stremio/catalog/movie/tag-western/skip=100.json").await;
    assert_eq!(page["metas"].as_array().unwrap().len(), 30);
    let meta = get("/stremio/meta/movie/tmdb:5.json").await;
    assert_eq!(meta["meta"]["id"], "tmdb:5");
}

#[test]
fn no_streams_left_out() {
    let d = tempfile::tempdir().unwrap();
    let c = test_catalog(d.path(), local(2026, 3, 3, 9));
    {
        let mut s = c.state.lock().unwrap();
        s.seed = Seed::default();
        for i in 1..=12 {
            let mut m = movie(i, "2000-01-01", &[37]);
            m.imdb = format!("tt{i}");
            s.movies.insert(i, m);
        }
        s.movies.get_mut(&12).unwrap().imdb = String::new();
    }
    // 1: none found (left out); 2: an error (stays); 3: not checked yet (stays); 12: tmdb id, none found.
    write(
        d.path(),
        "streams.json",
        "\u{feff}[{\"id\":\"tt1\",\"streams\":0,\"error\":null,\"checked\":\"x\"},{\"id\":\"tt2\",\"streams\":0,\"error\":\"timeout\",\"checked\":\"x\"},
		{\"id\":\"tt3\"},{\"id\":\"tt4\",\"streams\":5,\"error\":null,\"checked\":\"x\"},{\"id\":\"tmdb:12\",\"streams\":0,\"checked\":\"x\"}]",
    );
    let west = c.row("tag-western").unwrap();
    let got: Vec<i64> = west.movies.iter().map(|m| m.id).collect();
    assert!(got.len() == 10 && !got.contains(&1) && !got.contains(&12) && got.contains(&2) && got.contains(&3), "western: {got:?}");
}

// --- catalogrecord_test ---

#[tokio::test]
async fn movie_records() {
    let d = tempfile::tempdir().unwrap();
    let cat = tempfile::tempdir().unwrap();
    let dir = cat.path();
    let c = test_catalog(dir, local(2026, 3, 3, 9));
    {
        let mut s = c.state.lock().unwrap();
        let mut m = movie(603, "1999-03-31", &[28]);
        m.imdb = "tt0133093".into();
        m.title = "The Matrix".into();
        m.rating = 8.2;
        m.votes = 20000;
        m.imdb_rating = 8.7;
        m.imdb_votes = 2000000;
        m.oscar_wins = 4;
        m.poster = "/p.jpg".into();
        m.wikidata_checked = go_time(local(2026, 3, 1, 8));
        let mut seven = movie(7, "2001-01-01", &[]);
        seven.title = "No IMDb".into();
        seven.added = go_time(local(2026, 1, 1, 0));
        s.movies = HashMap::from([(603, m), (7, seven)]);
    }
    write(dir, "streams.json", r#"[{"id":"tt0133093","title":"The Matrix","streams":12,"streams_4k":3,"top":"Comet 2160p","seconds":2.5,"error":null,"checked":"2026-03-02T10:00:00"},
		{"id":"tmdb:7","streams":0,"error":null,"checked":"2026-03-02T11:00:00"}]"#);
    write(
        dir,
        "plays.jsonl",
        &("\u{feff}".to_string()
            + r#"{"content_id":"tt0133093","time":"2026-03-01T20:00:00","engine":"Exo","start_s":4,"started":true,"rebuffers":2,"played_rank":1,"offered":[{"x":1}],"ram":"4GB","earlier_plays":["19:58:00 Exo, NEVER STARTED"],"served":{"host":"tb1","file":"Matrix.mkv","bytes":20000000000}}"#
            + "\nnot json\n"
            + r#"{"content_id":"tt0133093","time":"2026-03-02T21:00:00","engine":"Exo","start_s":2.5,"started":null,"rebuffers":null,"torbox":{"file":"Matrix.2160p.mkv","file_gb":55.1},"media_hub":{"row":"oscar-winners"}}"#
            + "\n"
            + r#"{"content_id":"tt0133093:1:2","engine":"Exo"}"#
            + "\n"
            + r#"{"content_id":null}"#
            + "\n"),
    );
    write(
        dir,
        "links.jsonl",
        &[
            r#"{"content_id":"tt0133093","time":"2026-03-01T10:00:00","name":"[TB⚡] Comet 2160p","description":"🔍 StremThru | 🌎 en","resolution":"2160p","file":"A.mkv","rank":2,"ok":true,"mbps":300,"resolve_s":1.5,"bytes":30000000000}"#,
            r#"{"content_id":"tt0133093","time":"2026-03-02T10:00:00","name":"[TB⚡] Comet 2160p","file":"A.mkv","rank":1,"ok":true,"mbps":200.5,"resolve_s":2.5}"#,
            r#"{"content_id":"tt0133093","time":"2026-03-02T11:00:00","name":"[TB] MediaFusion 1080p","file":"B.mkv","offered_bytes":null,"ok":false,"error":"timeout"}"#,
            "",
        ]
        .join("\n"),
    );
    let app = app_with(d.path(), c);
    for path in ["/catalog/movie/603", "/catalog/movie/tt0133093", "/catalog/movie/tmdb:603"] {
        let (s, _, body) = call(&app, "GET", path, "192.168.1.5", false).await;
        assert_eq!(s, StatusCode::OK, "{path}: {body}");
        let v: Value = serde_json::from_str(&body).unwrap();
        assert_eq!(v["id"], 603, "{path}");
        assert!(body.contains(r#""rows":["#), "{path}: rows must be a list: {body}");
        // Nothing from other sections repeated, nothing big copied over.
        for gone in [r#""offered""#, r#""ram""#, r#""stremioId""#, r#""movie""#, r#""The Matrix","streams""#] {
            assert!(!body.contains(gone), "{path}: has {gone}");
        }
    }
    let recs = app.catalog.records(Some(vec![603]));
    let rec = &recs[0];
    assert!(
        rec.id == 603
            && rec.imdb == "tt0133093"
            && rec.year == 1999
            && rec.poster == "https://image.tmdb.org/t/p/w500/p.jpg"
            && rec.ratings.imdb.is_some()
            && rec.ratings.sort_by == "imdb"
            && rec.facts.as_ref().is_some_and(|f| f.oscar_wins == 4)
            && !rec.catalog.tags.is_empty()
            && rec.updated == "2026-03-02T21:00:00",
        "{rec:?}"
    );
    let s = rec.streams.as_ref().expect("streams");
    assert!(s.count == 12 && s.count4k == 3 && s.top == "Comet 2160p" && s.error.is_empty(), "streams: {s:?}");
    let p = rec.plays.as_ref().expect("plays");
    assert!(
        p.count == 2
            && p.started == 1
            && p.rebuffers == 2
            && p.avg_start_s == 3.3
            && p.last == "2026-03-02T21:00:00"
            && p.list[0].file == "Matrix.2160p.mkv"
            && p.list[0].gb == 55.1
            && p.list[0].row == "oscar-winners"
            && p.list[1].file == "Matrix.mkv"
            && p.list[1].gb == 20.0
            && p.list[1].failed_tries == 1
            && p.list[1].rank == 1,
        "plays: {p:?}"
    );
    let l = rec.links.as_ref().expect("links");
    assert!(
        l.tries == 3
            && l.worked == 2
            && l.median_mbps == 250.25
            && l.median_resolve == 2.0
            && l.files.len() == 2
            && l.files[0].file == "A.mkv"
            && l.files[0].addon == "Comet"
            && l.files[0].indexer == "StremThru"
            && l.files[0].gb == 30.0
            && l.files[0].best_rank == 1
            && l.files[0].best_mbps == 300.0
            && l.files[1].addon == "MediaFusion"
            && l.files[1].last_error == "timeout",
        "link tests: {l:?}"
    );
    assert_eq!(call(&app, "GET", "/catalog/movie/603", "203.0.113.9", false).await.0, StatusCode::NOT_FOUND, "from outside");
    assert_eq!(call(&app, "GET", "/catalog/movie/tt9999999", "192.168.1.5", false).await.0, StatusCode::NOT_FOUND, "unknown movie");

    let (_, _, body) = call(&app, "GET", "/catalog/movies", "192.168.1.5", false).await;
    let all: Value = serde_json::from_str(&body).unwrap();
    let ids: Vec<i64> = all["movies"].as_array().unwrap().iter().map(|m| m["id"].as_i64().unwrap()).collect();
    assert!(all["count"] == 2 && ids == [7, 603] && !all["generated"].as_str().unwrap().is_empty(), "all: {body}");
    let seven = &app.catalog.records(Some(vec![7]))[0];
    assert!(
        seven.streams.is_some() && seven.catalog.no_streams && seven.plays.is_none() && seven.facts.is_none() && seven.ratings.sort_by == "tmdb",
        "movie 7: {seven:?}"
    );
    let (_, _, body) = call(&app, "GET", "/catalog/movies?since=2026-03-02T12:00:00", "192.168.1.5", false).await;
    let since: Value = serde_json::from_str(&body).unwrap();
    assert!(since["count"] == 1 && since["movies"][0]["id"] == 603, "since: {body}");

    // A changed file is read again; a removed one leaves its part out.
    write(dir, "plays.jsonl", "{\"content_id\":\"tt0133093\"}\n{\"content_id\":\"tt0133093\"}\n{\"content_id\":\"tt0133093\"}\n");
    let later = std::time::SystemTime::now() + Duration::from_secs(60);
    std::fs::File::options().write(true).open(dir.join("plays.jsonl")).unwrap().set_modified(later).unwrap();
    std::fs::remove_file(dir.join("links.jsonl")).unwrap();
    let r = app.catalog.records(Some(vec![603]));
    assert!(r.len() == 1 && r[0].plays.as_ref().is_some_and(|p| p.count == 3) && r[0].links.is_none(), "after changes: {r:?}");
}

// --- catalogsources_test ---

#[tokio::test]
async fn sources_imdb_and_wikidata() {
    let mut gz = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
    std::io::Write::write_all(&mut gz, b"tconst\taverageRating\tnumVotes\ntt0000001\t8.7\t2100000\ntt0000002\t6.1\t50\ntt0099999\t9.9\t9\n").unwrap();
    let gz = gz.finish().unwrap();
    let queries: Arc<Mutex<Vec<String>>> = Default::default();
    let qs = queries.clone();
    let srv = serve(axum::Router::new().fallback(move |req: Request| {
        let (gz, qs) = (gz.clone(), qs.clone());
        async move {
            match req.uri().path() {
                "/ratings.tsv.gz" => gz.into_response(),
                "/sparql" => {
                    let agent = req.headers().get("user-agent").is_some();
                    let body = axum::body::to_bytes(req.into_body(), 1 << 20).await.unwrap();
                    let q = String::from_utf8_lossy(&body)
                        .split('&')
                        .find_map(|p| p.strip_prefix("query=").map(crate::access::percent_decode))
                        .unwrap_or_default();
                    qs.lock().unwrap().push(q.clone());
                    if !agent || !q.contains("\"tt0000001\"") {
                        return (StatusCode::BAD_REQUEST, "bad").into_response();
                    }
                    (
                        [("content-type", "application/sparql-results+json")],
                        r#"{"results":{"bindings":[
 {"imdb":{"value":"tt0000001"},"item":{"value":"http://www.wikidata.org/entity/Q83495"},"kind":{"value":"win"},"v":{"value":"http://www.wikidata.org/entity/Q1"}},
 {"imdb":{"value":"tt0000001"},"item":{"value":"http://www.wikidata.org/entity/Q83495"},"kind":{"value":"win"},"v":{"value":"http://www.wikidata.org/entity/Q2"}},
 {"imdb":{"value":"tt0000001"},"item":{"value":"http://www.wikidata.org/entity/Q83495"},"kind":{"value":"win"},"v":{"value":"http://www.wikidata.org/entity/Q2"}},
 {"imdb":{"value":"tt0000001"},"item":{"value":"http://www.wikidata.org/entity/Q83495"},"kind":{"value":"series"},"v":{"value":"The Matrix series"}},
 {"imdb":{"value":"tt0000002"},"item":{"value":"http://www.wikidata.org/entity/Q7"},"kind":{"value":"book"},"v":{"value":"http://www.wikidata.org/entity/Q8"}},
 {"imdb":{"value":"tt0000002"},"item":{"value":"http://www.wikidata.org/entity/Q7"},"kind":{"value":"true"},"v":{"value":"http://www.wikidata.org/entity/Q645928"}},
 {"imdb":{"value":"tt0000003"},"item":{"value":"http://www.wikidata.org/entity/Q9"}}
]}}"#,
                    )
                        .into_response()
                }
                _ => StatusCode::NOT_FOUND.into_response(),
            }
        }
    }))
    .await;
    let now = local(2026, 3, 3, 9);
    let d = tempfile::tempdir().unwrap();
    let mut c = test_catalog(d.path(), now);
    c.imdb_ratings = format!("{srv}/ratings.tsv.gz");
    c.wikidata = format!("{srv}/sparql");
    c.wikidata_pause = Duration::ZERO;
    {
        let mut s = c.state.lock().unwrap();
        let m = |id: i64, imdb: &str, title: &str, released: &str, rating: f64, votes: i64, genres: &[i64]| Movie {
            id,
            imdb: imdb.into(),
            title: title.into(),
            released: released.into(),
            rating,
            votes,
            genre_ids: genres.to_vec(),
            ..Default::default()
        };
        s.movies = HashMap::from([
            (1, m(1, "tt0000001", "One", "1999-03-31", 7.9, 20000, &[28])),
            (2, m(2, "tt0000002", "Two", "2001-01-01", 7.0, 400, &[])),
            (3, m(3, "tt0000003", "Three", "2001-01-01", 0.0, 0, &[])),
            (4, m(4, "bad id", "Four", "2001-01-01", 0.0, 0, &[])),
            (5, m(5, "", "No IMDb", "2001-01-01", 0.0, 0, &[])),
            (6, m(6, "tt0000006", "Unknown to Wikidata", "2001-01-01", 0.0, 0, &[])),
        ]);
    }
    c.refresh_sources().await;
    let one = c.movie(1).unwrap();
    assert!(
        one.imdb_rating == 8.7
            && one.imdb_votes == 2100000
            && one.oscar_wins == 2
            && one.series == "The Matrix series"
            && one.wikidata == "Q83495"
            && one.tags.iter().any(|t| t == sources::TAG_OSCAR_WINNERS),
        "movie 1: {one:?}"
    );
    assert_eq!(one.best_rating(), (8.7, 2100000), "movie 1 should sort by IMDb");
    let two = c.movie(2).unwrap();
    assert!(
        two.based_on_book
            && two.true_story
            && two.tags.iter().any(|t| t == sources::TAG_BASED_ON_BOOK)
            && two.tags.iter().any(|t| t == sources::TAG_TRUE_STORY),
        "movie 2: {two:?}"
    );
    assert_eq!(two.best_rating(), (7.0, 400), "movie 2 has more TMDB votes, should sort by TMDB");
    let three = c.movie(3).unwrap();
    assert!(three.wikidata == "Q9" && !three.wikidata_checked.is_zero() && sources::source_tags(&three).is_empty(), "movie 3: {three:?}");
    let six = c.movie(6).unwrap();
    assert!(six.wikidata.is_empty() && !six.wikidata_checked.is_zero(), "movie 6 (not on Wikidata): {six:?}");
    assert!(c.movie(4).unwrap().wikidata_checked.is_zero(), "a bad IMDb id must not be asked about");
    {
        let q = queries.lock().unwrap();
        assert!(q.len() == 1 && !q[0].contains("bad id"), "queries: {}", q.len());
    }
    // Saved, and not asked again within WIKIDATA_DAYS.
    let again = Catalog::new("", d.path(), "test");
    {
        let s = again.state.lock().unwrap();
        assert!(s.movies.get(&1).is_some_and(|m| m.oscar_wins == 2) && !s.last_sources.is_zero(), "not saved");
    }
    c.set_now(now + chrono::Duration::days(1));
    c.refresh_sources().await;
    assert_eq!(queries.lock().unwrap().len(), 1, "asked Wikidata again the next day");
    // Stremio shows IMDb's rating and the Oscars.
    let meta = crate::stremio::meta_of(&one, true);
    assert!(meta["imdbRating"] == "8.7" && meta["awards"] == "Won 2 Academy Awards", "stremio meta: {meta:?}");
}

#[tokio::test]
async fn sources_failing_keeps_going() {
    let srv = serve(axum::Router::new().fallback(|| async { (StatusCode::SERVICE_UNAVAILABLE, "down") })).await;
    let d = tempfile::tempdir().unwrap();
    let mut c = test_catalog(d.path(), local(2026, 3, 3, 9));
    c.imdb_ratings = format!("{srv}/r");
    c.wikidata = format!("{srv}/s");
    c.wikidata_pause = Duration::ZERO;
    {
        let mut m = movie(1, "1999-03-31", &[]);
        m.imdb = "tt0000001".into();
        m.title = "One".into();
        m.rating = 7.9;
        m.votes = 20000;
        c.state.lock().unwrap().movies = HashMap::from([(1, m)]);
    }
    c.refresh_sources().await;
    let m = c.movie(1).unwrap();
    assert!(m.imdb_rating == 0.0 && m.wikidata_checked.is_zero() && !c.state.lock().unwrap().last_sources.is_zero(), "after failures: {m:?}");
}

// --- catalogfiles_test ---

#[test]
fn file_records() {
    let d = tempfile::tempdir().unwrap();
    let dir = d.path();
    let h1 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    let h2 = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    // Old play: only stream_fp + offered (BOM first). A stalled new play with a hash. A not-started play.
    write(dir, "plays.jsonl", &format!("{}{}\n{}\nnot json\n{}\n", "\u{feff}",
        r#"{"time":"2026-11-20T21:00:00","box":"bedroom","play_time":"20:59:00","started":true,"start_s":3.5,"rebuffers":0,"stream_fp":"old111111111","content_id":"tt1:1:1","offered":[{"fp":"old111111111","filename":"Show.S01E01.mkv"}]}"#,
        format!(r#"{{"time":"2026-11-21T10:00:00","box":"bedroom","play_time":"09:59:00","started":true,"start_s":2,"rebuffers":4,"stream_fp":"new222222222","stream_hash":"{h1}","stream_file":"Movie.2020.mkv","content_id":"tt2"}}"#),
        format!(r#"{{"time":"2026-11-21T00:01:00","box":"living","play_time":"23:59:30","started":false,"stream_fp":"bad333333333","stream_hash":"{h2}","stream_file":"dir/Ep.mkv"}}"#)));
    // The old fingerprint later seen next to a hash: the old play joins that file. A link test that failed after.
    write(dir, "links.jsonl", r#"{"time":"2026-11-21T12:00:00","content_id":"tt1:1:1","fp":"old111111111","filename":"Show.S01E01.mkv","stream_hash":"cccccccccccccccccccccccccccccccccccccccc","stream_file":"Show.S01E01.mkv","ok":true,"resolve_s":1.0}
{"time":"2026-11-21T13:00:00","fp":"lnk444444444","filename":"X.mkv","ok":true,"resolve_s":1.5}
{"time":"2026-11-21T14:00:00","fp":"lnk444444444","filename":"X.mkv","ok":false,"error":"timeout"}
"#);
    // Sound during the stalled play; the failed file works later through the Sorter.
    write(dir, "audio.jsonl", r#"{"time":"2026-11-21T10:05:00","box":"bedroom","play_started":"2026-11-21T09:58:00","sound":false}
{"time":"2026-11-21T10:06:00","box":"bedroom","play_started":"2026-11-21T09:58:00","sound":true}
"#);
    write(dir, "sorter-plays.jsonl", &format!("{{\"time\":\"2026-11-20T08:00:00-05:00\",\"hash\":\"{h2}\",\"file\":\"Ep.mkv\",\"ok\":true,\"link_s\":0.8}}\n"));
    let mut tr = files::FileTrack::new(dir);
    tr.now = || Local.with_ymd_and_hms(2026, 11, 22, 0, 0, 0).unwrap();
    let recs = tr.get();
    let got: HashMap<&str, &files::FileRecord> = recs.files.iter().map(|f| (f.key.as_str(), f)).collect();
    let show = got.get("cccccccccccccccccccccccccccccccccccccccc/Show.S01E01.mkv").expect("show");
    assert!(show.plays == 1 && show.links_ok == 1 && show.verdict == "proven" && show.start_median == 3.5, "old play should join the hash entry and be proven: {show:?}");
    let movie = got.get(format!("{h1}/Movie.2020.mkv").as_str()).expect("movie");
    assert!(movie.verdict == "stalls" && movie.stalled == 1 && movie.sound_plays == 1, "stalled play: {movie:?}");
    let ep = got.get(format!("{h2}/Ep.mkv").as_str()).expect("ep");
    assert!(ep.failed == 1 && ep.sorter_ok == 1 && ep.verdict == "failed", "failed after a good Sorter link: {ep:?}");
    let x = got.get("fp:lnk444444444").expect("x");
    assert!(x.verdict == "failed" && x.last_error == "timeout" && x.file == "X.mkv", "ok then failed link: {x:?}");
    let back: Value = serde_json::from_slice(&std::fs::read(dir.join("files.json")).unwrap()).unwrap();
    assert_eq!(back["files"].as_array().unwrap().len(), 4);
}

#[test]
fn file_verdict() {
    let o = |ok, play| files::Outcome { ok, play, stalled: false };
    let f = files::FileRecord { started: 1, outcomes: vec![o(false, true), o(true, true)], ..Default::default() };
    assert_eq!(files::verdict(&f), "proven", "failed then played fine");
    let f = files::FileRecord { links_ok: 1, outcomes: vec![o(true, false)], ..Default::default() };
    assert_eq!(files::verdict(&f), "untested", "one good link test alone");
}

// --- catalogtitles_test ---

#[test]
fn title_records() {
    let d = tempfile::tempdir().unwrap();
    let dir = d.path();
    write(dir, "plays.jsonl", &("\u{feff}".to_string() + r#"{"time":"2026-11-08T15:18:59","app":"com.stremio.one","title":"The Walking Dead, Chupacabra","started":false}
{"time":"2026-11-08T15:20:39","app":"com.stremio.one","content_id":"tt1520211:2:5","title":"The Walking Dead, Chupacabra","episode":"S02E05","started":true,"start_s":4}
{"time":"2026-11-21T15:21:23","app":"com.stremio.one","content_id":"tt1520211:2:11","title":"The Walking Dead, Judge, Jury, Executioner","started":true,"start_s":2,"rebuffers":1}
{"time":"2026-11-21T21:33:16","app":"com.stremio.one","content_id":"tt1520211:3:1","title":"The Walking Dead, Seed","started":false}
{"time":"2026-11-21T09:00:00","app":"com.stremio.one","content_id":"tt1520211","title":"The Walking Dead, A Special","started":true}
{"time":"2026-11-21T13:07:29","app":"com.stremio.one","content_id":"tt31193180","title":"Sinners","started":true}
{"time":"2026-11-10T06:39:12","app":"org.smarttube.stable","content_id":"tt2235759","title":"Some video","started":true}
"#));
    write(dir, "links.jsonl", r#"{"time":"2026-11-22T10:17:18","content_id":"tt0133093","filename":"The Matrix.mkv","ok":true,"resolve_s":6}
{"time":"2026-11-20T10:00:00","content_id":"tt1520211:2:12","filename":"TWD.S02E12.mkv","ok":false,"error":"timeout"}
"#);
    let c = Catalog::new("", dir, "test");
    {
        let mut m = movie(603, "1999-03-31", &[]);
        m.imdb = "tt0133093".into();
        m.title = "The Matrix".into();
        c.state.lock().unwrap().movies = HashMap::from([(603, m)]);
    }
    let all = c.title_records();
    let got: HashMap<&str, &titles::TitleRecord> = all.iter().map(|t| (t.id.as_str(), t)).collect();
    assert!(got.len() == 3 && !got.contains_key("tt2235759"), "want The Matrix, Sinners and The Walking Dead only: {:?}", got.keys());
    let m = got["tt0133093"];
    assert!(
        m.kind == "movie" && m.catalog_id == 603 && m.name == "The Matrix" && m.links.as_ref().is_some_and(|l| l.worked == 1) && m.updated == "2026-11-22T10:17:18",
        "catalog movie: {m:?}"
    );
    let s = got["tt31193180"];
    assert!(s.name == "Sinners" && s.catalog_id == 0 && s.plays.as_ref().is_some_and(|p| p.started == 1), "non-catalog movie: {s:?}");
    let w = got["tt1520211"];
    assert!(w.kind == "show" && w.name == "The Walking Dead" && w.episodes.len() == 4 && w.updated == "2026-11-21T21:33:16", "show: {w:?}");
    let e = &w.episodes[0];
    assert!(
        e.id == "tt1520211:2:5" && e.name == "Chupacabra" && e.plays.as_ref().is_some_and(|p| p.count == 2 && p.started == 1),
        "first episode (with the id-less play joined by title): {e:?}"
    );
    assert_eq!(w.episodes[1].name, "Judge, Jury, Executioner", "episode name with commas");
    assert!(w.plays.as_ref().is_some_and(|p| p.count == 1), "a play by the show's bare id (a special) stays the show's: {w:?}");
    let t = w.totals.as_ref().expect("totals");
    assert!(
        t.episodes == 4 && t.played == 2 && t.plays == 4 && t.started == 2 && t.link_tries == 1 && t.last_season == 2 && t.last_episode == 11,
        "totals: {t:?}"
    );
}

// --- catalogdevices_test ---

#[test]
fn device_records() {
    let d = tempfile::tempdir().unwrap();
    let dir = d.path();
    write(dir, "device-facts.json", &("\u{feff}".to_string() + r#"{"time":"2026-11-22T10:25:16","devices":[
 {"box":"bedroom","name":"Bedroom Onn box","ip":"192.168.1.242","video_hw":["av1","hevc"],"audio_hw":["ac3","eac3"],"audio_sw":["dts","truehd"],"tv_hdr":["hdr10","dolby-vision"]},
 {"box":"living","ip":"192.168.1.232","audio_out":"stereo PCM"},
 {"box":"firetv","name":"Fire TV","ip":"192.168.2.153","video_hw":["hevc"]}]}"#));
    write(dir, "plays.jsonl", r#"{"time":"2026-11-21T10:00:00","box":"bedroom","engine":"ExoPlayer","decoder":"hevc","started":true,"start_s":3,"rebuffers":0,"display":"3840x2160@23.976"}
{"time":"2026-11-21T11:00:00","box":"bedroom","engine":"ExoPlayer","decoder":"HEVC","started":true,"start_s":5,"rebuffers":4,"display":"3840x2160@23.976"}
{"time":"2026-11-21T12:00:00","box":"bedroom","play_time":"11:58:00","engine":"Android player","decoder":null,"started":false}
{"time":"2026-11-21T12:05:00","box":"bedroom","play_time":"11:58:00","engine":"Android player","started":false}
{"time":"2026-11-09T16:39:57","box":"living","app":"app.music","engine":"ExoPlayer, NEVER","started":false}
{"time":"2026-11-21T13:00:00","box":"living","app":"com.stremio.one","ip":"192.168.1.232","engine":"ExoPlayer","decoder":"vc1","started":false}
"#);
    write(dir, "audio.jsonl", r#"{"box":"living","hal_format":"DOLBY_DIGITAL_PLUS","to_tv":"Stereo_PCM"}
{"box":"bedroom","hal_format":"DOLBY_DIGITAL_PLUS","to_tv":"Stereo_PCM"}
{"box":"bedroom","hal_format":"PCM","to_tv":"Stereo_PCM"}
"#);
    let mut tr = devices::DeviceTrack::new(dir);
    tr.now = || Local.with_ymd_and_hms(2026, 11, 22, 0, 0, 0).unwrap();
    let recs = tr.get();
    let got: HashMap<&str, &devices::DeviceRecord> = recs.devices.iter().map(|d| (d.box_.as_str(), d)).collect();
    let b = got.get("bedroom").expect("bedroom");
    let s = &b.seen;
    assert!(s.plays == 3 && s.started == 2 && s.failed == 1 && s.stalled == 1 && s.start_median == 4.0, "bedroom seen: {s:?}");
    assert!(
        s.decoders.get("hevc").is_some_and(|t| t.started == 2)
            && s.engines.get("Android player").is_some_and(|t| t.failed == 1)
            && s.displays.get("3840x2160@23.976") == Some(&2),
        "bedroom tallies: {s:?}"
    );
    let c = &b.can_play;
    assert!(c.audio.len() == 4 && c.audio_to_tv == ["eac3"] && c.proven.len() == 1 && c.hdr.len() == 2, "bedroom can_play: {c:?}");
    let l = got.get("living").expect("living");
    assert!(
        l.ip == "192.168.1.232"
            && l.can_play.failed_only.len() == 1
            && l.seen.plays == 1
            && l.seen.apps.get("app.music") == Some(&1)
            && l.can_play.audio_out == "stereo PCM"
            && l.can_play.audio_to_tv.is_empty(),
        "living (stereo PCM, music snapshot left out): {l:?}"
    );
    let f = got.get("firetv").expect("firetv");
    assert!(f.seen.plays == 0 && f.can_play.video.len() == 1, "firetv (facts only): {f:?}");
    assert!(dir.join("devices.json").exists());
}

/// Reads a real catalog folder when FILES_DIR is set (not part of the normal run), as the Go *Real tests.
#[test]
fn records_real() {
    let Ok(dir) = std::env::var("FILES_DIR") else { return };
    let dir = Path::new(&dir);
    let files = files::build_file_records(dir, Local::now());
    let mut n: HashMap<&str, usize> = HashMap::new();
    for f in &files.files {
        *n.entry(f.verdict.as_str()).or_default() += 1;
    }
    println!("{} files: {n:?}", files.files.len());
    for d in devices::build_device_records(dir, Local::now()).devices {
        println!("{} {}: plays {} started {}; proven {:?} failed-only {:?}", d.box_, d.ip, d.seen.plays, d.seen.started, d.can_play.proven, d.can_play.failed_only);
    }
    for t in Catalog::new("", dir, "test").title_records() {
        println!("{} {} {:?} updated {} eps {}", t.id, t.kind, t.name, t.updated, t.episodes.len());
    }
}

#[allow(dead_code)]
fn _unused(_: Body) {}

//! A Stremio add-on over the catalog (catalog/), only for trying the rows out at home before the TV app
//! reads them itself. It's never public: the guard (access.rs) answers it only on the home network (and
//! WireGuard), so the link needs no key. Install link:
//! https://<https_domain>:<https_port>/stremio/manifest.json (Stremio wants HTTPS with a real certificate).
//!
//! Movies with an IMDb id are sent as tt ids, so Stremio's own add-ons find their streams; the rest as
//! tmdb:<id>, whose details come from meta below.
//!
//! Each catalog and meta request is logged (stremio_catalog ip= row= skip=, stremio_meta ip= id=) in the
//! hub log, /share/media-hub/diagnostics/hub/<day>.log, so Playback report can match a box's play to the
//! row it was opened from. Meta is declared only for tmdb:, so tt movies' details come from Cinemeta and
//! opening one isn't logged here.

use std::collections::BTreeMap;
use std::sync::LazyLock;

use axum::extract::{Path as UrlPath, Request, State};
use axum::http::{HeaderValue, header};
use axum::response::Response;
use regex::Regex;
use serde::Serialize;
use serde_json::{Value, json};

use crate::catalog::Movie;

pub(crate) const PAGE: usize = 100;

/// Stremio refuses a manifest whose version isn't x.y.z.
static SEMVER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\d+\.\d+\.\d+$").unwrap());

fn ip_of(req: &Request) -> String {
    crate::access::conn_of(req).ip().to_string()
}

/// GET /stremio/manifest.json
pub async fn manifest(State(app): State<crate::App>) -> Response {
    let v = if SEMVER.is_match(crate::VERSION) { crate::VERSION } else { "0.0.0" };
    #[derive(Serialize)]
    struct Extra {
        name: &'static str,
    }
    #[derive(Serialize)]
    struct CatalogOut {
        #[serde(rename = "type")]
        kind: &'static str,
        id: String,
        name: String,
        extra: Vec<Extra>,
    }
    let mut catalogs = Vec::new();
    if app.catalog.on() {
        for row in app.catalog.row_names() {
            catalogs.push(CatalogOut { kind: "movie", id: row.id, name: row.name, extra: vec![Extra { name: "skip" }] });
        }
    }
    // Go wrote this from a map: keys in sorted order.
    #[derive(Serialize)]
    #[serde(rename_all = "camelCase")]
    struct Out {
        behavior_hints: Value,
        catalogs: Vec<CatalogOut>,
        description: &'static str,
        id: &'static str,
        name: &'static str,
        resources: Value,
        types: [&'static str; 1],
        version: &'static str,
    }
    stremio_json(&Out {
        behavior_hints: json!({"configurable": false}),
        catalogs,
        description: "The Media Hub catalog's movie rows (home only, for testing).",
        id: "lan.mediahub.catalog",
        name: "Media Hub Movies",
        resources: json!(["catalog", {"idPrefixes": ["tmdb:"], "name": "meta", "types": ["movie"]}]),
        types: ["movie"],
        version: v,
    })
}

/// /stremio/catalog/movie/<row>.json or /stremio/catalog/movie/<row>/skip=<n>.json
pub async fn catalog_row(State(app): State<crate::App>, UrlPath(rest): UrlPath<String>, req: Request) -> Response {
    let rest = rest.strip_suffix(".json").unwrap_or(&rest);
    let (id, extra) = rest.split_once('/').unwrap_or((rest, ""));
    let mut skip: i64 = 0;
    for part in extra.split('&') {
        if let Some(v) = part.strip_prefix("skip=") {
            skip = v.parse().unwrap_or(0);
        }
    }
    crate::event!("stremio_catalog", "ip" => ip_of(&req), "row" => id, "skip" => skip);
    let mut metas = Vec::new();
    if let Some(row) = app.catalog.row(id)
        && skip >= 0
        && (skip as usize) < row.movies.len()
    {
        let skip = skip as usize;
        for m in &row.movies[skip..row.movies.len().min(skip + PAGE)] {
            metas.push(meta_of(m, false));
        }
    }
    stremio_json(&json!({ "metas": metas }))
}

/// Details of a tmdb:<id> movie (tt ids are Cinemeta's).
pub async fn meta(State(app): State<crate::App>, UrlPath(rest): UrlPath<String>, req: Request) -> Response {
    let rest = rest.strip_suffix(".json").unwrap_or(&rest).to_string();
    let id = rest.strip_prefix("tmdb:").unwrap_or(&rest).parse::<i64>();
    let m = id.as_ref().ok().and_then(|id| app.catalog.movie(*id));
    crate::event!("stremio_meta", "ip" => ip_of(&req), "id" => rest.as_str());
    match m {
        Some(m) if rest.starts_with("tmdb:") => stremio_json(&json!({ "meta": meta_of(&m, true) })),
        _ => {
            let mut r = crate::hub::not_found();
            r.headers_mut().insert(header::ACCESS_CONTROL_ALLOW_ORIGIN, HeaderValue::from_static("*"));
            r
        }
    }
}

/// A movie as Stremio reads it (keys sorted, as Go's map wrote them).
pub(crate) fn meta_of(m: &Movie, full: bool) -> BTreeMap<&'static str, Value> {
    let mut out = BTreeMap::new();
    out.insert("id", json!(m.stream_id()));
    out.insert("type", json!("movie"));
    out.insert("name", json!(m.title));
    out.insert("description", json!(m.overview));
    out.insert("genres", if m.tags.is_empty() { Value::Null } else { json!(m.tags) });
    if !m.poster.is_empty() {
        out.insert("poster", json!(format!("https://image.tmdb.org/t/p/w500{}", m.poster)));
    }
    if !m.backdrop.is_empty() {
        out.insert("background", json!(format!("https://image.tmdb.org/t/p/w1280{}", m.backdrop)));
    }
    let y = m.year();
    if y > 0 {
        out.insert("releaseInfo", json!(y.to_string()));
    }
    if m.imdb_rating > 0.0 {
        out.insert("imdbRating", json!(format!("{:.1}", m.imdb_rating)));
    } else if m.rating > 0.0 {
        out.insert("imdbRating", json!(format!("{:.1}", m.rating))); // TMDB's, until IMDb's is known
    }
    if full {
        if m.oscar_wins == 1 {
            out.insert("awards", json!("Won an Academy Award"));
        } else if m.oscar_wins > 1 {
            out.insert("awards", json!(format!("Won {} Academy Awards", m.oscar_wins)));
        } else if m.oscar_noms > 0 {
            out.insert("awards", json!("Academy Award nominee"));
        }
        if m.runtime > 0 {
            out.insert("runtime", json!(format!("{} min", m.runtime)));
        }
        if !m.released.is_empty() {
            out.insert("released", json!(format!("{}T00:00:00.000Z", m.released)));
        }
    }
    out
}

fn stremio_json<T: Serialize + ?Sized>(v: &T) -> Response {
    let mut r = crate::hub::json(v);
    let h = r.headers_mut();
    h.insert(header::ACCESS_CONTROL_ALLOW_ORIGIN, HeaderValue::from_static("*"));
    h.insert(header::CACHE_CONTROL, HeaderValue::from_static("max-age=3600"));
    r
}

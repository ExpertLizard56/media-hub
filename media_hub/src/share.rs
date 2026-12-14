//! Handing a box's provider login to another of the person's devices: the box that has it locks it with a
//! short code it shows on screen and leaves it here; the other device, given the code, takes it once. The
//! hub holds it locked, in memory only, for 10 minutes, keyed by a hash of the code: it never sees the
//! code, so it can't read what it holds.
//!
//! - PUT /share/{id}: the locked login (id = SHA-256 of the code, in hex)
//! - GET /share/{id}: takes it, once: it's gone after
//!
//! Behind the same guard as everything else (access.rs): home network, or a hub key over TLS.

use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use axum::body::Bytes;
use axum::extract::{Path, Request, State};
use axum::http::{HeaderValue, StatusCode, header};
use axum::response::{IntoResponse, Response};

use crate::access::conn_of;
use crate::hub::{error, not_found};

const LIFETIME: Duration = Duration::from_secs(600);
const MAX_BYTES: usize = 4 << 10;
const HELD: usize = 20;

#[derive(Default)]
pub struct Shares {
    held: Mutex<HashMap<String, (Bytes, Instant)>>,
}

impl Shares {
    fn drop_expired(held: &mut HashMap<String, (Bytes, Instant)>) {
        let now = Instant::now();
        held.retain(|_, (_, expires)| now <= *expires);
    }
}

fn valid(id: &str) -> bool {
    id.len() == 64 && id.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

fn box_label(app: &crate::App, req: &Request) -> String {
    let host = conn_of(req).ip().to_string();
    app.boxes.label_for(&host).unwrap_or(host)
}

pub async fn put(State(app): State<crate::App>, Path(id): Path<String>, req: Request) -> Response {
    if !valid(&id) {
        return error(StatusCode::BAD_REQUEST, "bad id");
    }
    let label = box_label(&app, &req);
    let body = match axum::body::to_bytes(req.into_body(), MAX_BYTES + 1).await {
        Ok(b) if !b.is_empty() && b.len() <= MAX_BYTES => b,
        _ => return error(StatusCode::BAD_REQUEST, "bad body"),
    };
    {
        let mut held = app.shares.held.lock().unwrap();
        Shares::drop_expired(&mut held);
        if held.len() >= HELD {
            return error(StatusCode::TOO_MANY_REQUESTS, "too many waiting");
        }
        held.insert(id, (body, Instant::now() + LIFETIME));
    }
    crate::event!("login_share_offered", "box" => label);
    StatusCode::NO_CONTENT.into_response()
}

pub async fn take(State(app): State<crate::App>, Path(id): Path<String>, req: Request) -> Response {
    let found = {
        let mut held = app.shares.held.lock().unwrap();
        Shares::drop_expired(&mut held);
        held.remove(&id)
    };
    let label = box_label(&app, &req);
    match found {
        None => {
            crate::event!("login_share_missed", "from" => label);
            not_found()
        }
        Some((locked, _)) => {
            crate::event!("login_share_taken", "by" => label);
            (
                [
                    (header::CONTENT_TYPE, HeaderValue::from_static("application/octet-stream")),
                    (header::CACHE_CONTROL, HeaderValue::from_static("no-store")),
                ],
                locked,
            )
                .into_response()
        }
    }
}

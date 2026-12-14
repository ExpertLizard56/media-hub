//! Phone notices and the home's internet address.
//!
//! - Notices go to ntfy (NTFY_URL: the topic's URL; POST the message with a Title header). While
//!   <share>/phone-quiet-until.txt holds an RFC 3339 time with a zone still to come, none are sent (logged
//!   instead). A failure to notify is logged, never fatal.
//! - Every 15 minutes the hub looks up the home's internet address (ipify, then icanhazip) and keeps it in
//!   public-address.txt; a change is logged and noticed, since the router's dynamic DNS should follow it.

use std::net::IpAddr;
use std::path::Path;
use std::time::Duration;

use chrono::{DateTime, FixedOffset, Utc};

use crate::hub::{Shared, parse_time, rfc3339};

const ADDRESS_EVERY: Duration = Duration::from_secs(15 * 60);
const ADDRESS_SERVICES: [&str; 2] = ["https://api.ipify.org", "https://icanhazip.com"];

/// Until when phones are quiet, if they are now.
pub fn phones_quiet(share: &Path, now: DateTime<Utc>) -> Option<DateTime<FixedOffset>> {
    let text = std::fs::read_to_string(share.join("phone-quiet-until.txt")).ok()?;
    let until = parse_time(&text)?;
    (until > now).then_some(until)
}

pub async fn notify_phone(hub: &Shared, title: &str, message: &str) {
    let topic = std::env::var("NTFY_URL").unwrap_or_default().trim().to_string();
    if topic.is_empty() {
        crate::event!("notify_failed", "error" => "no NTFY_URL");
        return;
    }
    if let Some(until) = phones_quiet(&hub.paths.share, Utc::now()) {
        crate::event!("notify_quiet", "title" => title, "until" => rfc3339(&until));
        return;
    }
    match notify_ntfy(&hub.http, &topic, title, message).await {
        Err(e) => crate::event!("notify_failed", "error" => e),
        Ok(()) => crate::event!("notified", "title" => title, "via" => "ntfy"),
    }
}

/// Posts one notice to an ntfy topic URL: the message as the body, the title as a header.
pub async fn notify_ntfy(http: &reqwest::Client, topic: &str, title: &str, message: &str) -> Result<(), String> {
    match http.post(topic).header("Title", title).body(message.to_string()).send().await {
        Ok(resp) if resp.status().as_u16() < 300 => Ok(()),
        Ok(resp) => Err(format!("ntfy: {}", resp.status())),
        Err(e) => Err(e.without_url().to_string()),
    }
}

async fn look_up_address(hub: &Shared) -> Option<String> {
    for service in ADDRESS_SERVICES {
        let Ok(resp) = hub.http.get(service).send().await else { continue };
        if !resp.status().is_success() {
            continue;
        }
        let Ok(body) = resp.bytes().await else { continue };
        let text = String::from_utf8_lossy(&body[..body.len().min(64)]).trim().to_string();
        if let Ok(ip) = text.parse::<IpAddr>() {
            return Some(ip.to_string());
        }
    }
    None
}

pub async fn watch_public_address(hub: Shared) {
    let file = hub.paths.root.join("public-address.txt");
    let mut last = std::fs::read_to_string(&file).map(|s| s.trim().to_string()).unwrap_or_default();
    loop {
        if let Some(address) = look_up_address(&hub).await
            && address != last
        {
            crate::event!("public_address", "address" => address.as_str(), "was" => last.as_str());
            if !last.is_empty() {
                notify_phone(
                    &hub,
                    "Home internet address changed",
                    &format!(
                        "It's now {address} (was {last}). The router's dynamic DNS should point the hub's name at it within 5 minutes; if devices away from home can't connect after that, check the router's dynamic DNS."
                    ),
                )
                .await;
            }
            if let Err(e) = std::fs::write(&file, format!("{address}\n")) {
                crate::event!("public_address_save_failed", "error" => e.to_string());
            }
            last = address;
        }
        tokio::time::sleep(ADDRESS_EVERY).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn quiet_until() {
        let d = tempfile::tempdir().unwrap();
        let now = Utc::now();
        assert!(phones_quiet(d.path(), now).is_none());
        let later = (now + chrono::Duration::hours(1)).to_rfc3339();
        std::fs::write(d.path().join("phone-quiet-until.txt"), format!("{later}\n")).unwrap();
        assert!(phones_quiet(d.path(), now).is_some());
        std::fs::write(d.path().join("phone-quiet-until.txt"), "2020-01-01T00:00:00Z").unwrap();
        assert!(phones_quiet(d.path(), now).is_none());
        std::fs::write(d.path().join("phone-quiet-until.txt"), "2099-01-01T00:00:00").unwrap();
        assert!(phones_quiet(d.path(), now).is_none(), "no zone = not quiet");
    }

    #[tokio::test]
    async fn ntfy_posts() {
        use axum::http::{HeaderMap, StatusCode, Uri};
        use std::sync::{Arc, Mutex};
        let got: Arc<Mutex<(String, String, String)>> = Default::default();
        let g = got.clone();
        let ok = axum::Router::new().fallback(move |uri: Uri, h: HeaderMap, body: String| {
            let g = g.clone();
            async move {
                let title = h.get("title").and_then(|v| v.to_str().ok()).unwrap_or("").to_string();
                *g.lock().unwrap() = (title, body, uri.path().to_string());
            }
        });
        let serve = async |r: axum::Router| {
            let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let a = l.local_addr().unwrap();
            tokio::spawn(async move { axum::serve(l, r).await.unwrap() });
            format!("http://{a}")
        };
        let http = reqwest::Client::new();
        let url = serve(ok).await;
        notify_ntfy(&http, &format!("{url}/home"), "Hub", "New address").await.unwrap();
        assert_eq!(*got.lock().unwrap(), ("Hub".to_string(), "New address".to_string(), "/home".to_string()));
        let fail = serve(axum::Router::new().fallback(|| async { StatusCode::FORBIDDEN })).await;
        assert!(notify_ntfy(&http, &format!("{fail}/home"), "t", "m").await.is_err(), "want an error for 403");
    }
}

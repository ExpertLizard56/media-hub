//! The home's internet address.
//!
//! Every 15 minutes the hub looks up the home's internet address (ipify, then icanhazip) and keeps it in
//! public-address.txt; a change goes in the log (`public_address`), since the router's dynamic DNS should
//! follow it.

use std::net::IpAddr;
use std::time::Duration;

use crate::hub::Shared;

const ADDRESS_EVERY: Duration = Duration::from_secs(15 * 60);
const ADDRESS_SERVICES: [&str; 2] = ["https://api.ipify.org", "https://icanhazip.com"];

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
            if let Err(e) = std::fs::write(&file, format!("{address}\n")) {
                crate::event!("public_address_save_failed", "error" => e.to_string());
            }
            last = address;
        }
        tokio::time::sleep(ADDRESS_EVERY).await;
    }
}

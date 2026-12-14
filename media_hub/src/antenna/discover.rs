//! Finding the HDHomeRun on the home network, the way SiliconDust's own apps do: a discovery request
//! broadcast to UDP port 65001, which every HDHomeRun answers. (SiliconDust's cloud directory lists
//! nothing for a plain network.) It needs the hub on the host network, so the broadcast reaches the LAN.

use std::net::{Ipv4Addr, SocketAddr};
use std::time::{Duration, Instant};

const PORT: u16 = 65001;
const REQUEST: u16 = 0x0002;
const REPLY: u16 = 0x0003;
const TAG_DEVICE_TYPE: u8 = 0x01;
const TAG_DEVICE_ID: u8 = 0x02;
const TAG_BASE_URL: u8 = 0x2A;
const WILDCARD: u32 = 0xFFFF_FFFF;

/// Broadcasts a discovery request and returns the first HDHomeRun's base URL.
pub async fn discover_tuner() -> Result<String, String> {
    let sock = tokio::net::UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)).await.map_err(|e| e.to_string())?;
    sock.set_broadcast(true).map_err(|e| e.to_string())?;
    let request = discovery_packet();
    let target = SocketAddr::from((Ipv4Addr::BROADCAST, PORT));
    let deadline = Instant::now() + Duration::from_secs(3);
    let mut buf = [0u8; 2048];
    for _ in 0..3 {
        if Instant::now() >= deadline {
            break;
        }
        sock.send_to(&request, target).await.map_err(|e| format!("broadcast: {e}"))?;
        let until = tokio::time::Instant::now() + Duration::from_secs(1);
        // Read answers for a second, then send again.
        while let Ok(Ok((n, from))) = tokio::time::timeout_at(until, sock.recv_from(&mut buf)).await {
            if let Some(base) = parse_reply(&buf[..n], from) {
                return Ok(base);
            }
        }
    }
    Err("no HDHomeRun answered on the home network".into())
}

/// Asks every device of every type to answer.
pub fn discovery_packet() -> Vec<u8> {
    let mut payload = Vec::new();
    for tag in [TAG_DEVICE_TYPE, TAG_DEVICE_ID] {
        payload.push(tag);
        payload.push(4);
        payload.extend(WILDCARD.to_be_bytes());
    }
    frame(REQUEST, &payload)
}

/// Type and payload length (big-endian), the payload, then a CRC-32 of all that (little-endian).
pub fn frame(kind: u16, payload: &[u8]) -> Vec<u8> {
    let mut p = Vec::with_capacity(payload.len() + 8);
    p.extend(kind.to_be_bytes());
    p.extend((payload.len() as u16).to_be_bytes());
    p.extend_from_slice(payload);
    let crc = crc32fast::hash(&p);
    p.extend(crc.to_le_bytes());
    p
}

/// A device's answer: its base URL if it gives one, else its address.
pub fn parse_reply(packet: &[u8], from: SocketAddr) -> Option<String> {
    if packet.len() < 8 || u16::from_be_bytes([packet[0], packet[1]]) != REPLY {
        return None;
    }
    let length = u16::from_be_bytes([packet[2], packet[3]]) as usize;
    if packet.len() < 4 + length + 4 {
        return None;
    }
    let crc = u32::from_le_bytes(packet[4 + length..8 + length].try_into().ok()?);
    if crc32fast::hash(&packet[..4 + length]) != crc {
        return None;
    }
    let mut payload = &packet[4..4 + length];
    while payload.len() >= 2 {
        let tag = payload[0];
        let mut size = payload[1] as usize;
        let mut offset = 2;
        if size & 0x80 != 0 {
            // two-byte length
            if payload.len() < 3 {
                break;
            }
            size = (size & 0x7F) | ((payload[2] as usize) << 7);
            offset = 3;
        }
        if payload.len() < offset + size {
            break;
        }
        if tag == TAG_BASE_URL {
            return Some(String::from_utf8_lossy(&payload[offset..offset + size]).into_owned());
        }
        payload = &payload[offset + size..];
    }
    Some(format!("http://{}", from.ip()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn request_and_reply() {
        let p = discovery_packet();
        assert_eq!(&p[..4], &[0, 2, 0, 12]);
        assert_eq!(p.len(), 4 + 12 + 4);
        let from: SocketAddr = "192.168.1.141:65001".parse().unwrap();
        let url = b"http://192.168.1.141:80";
        let mut payload = vec![TAG_DEVICE_ID, 4, 1, 2, 3, 4, TAG_BASE_URL, url.len() as u8];
        payload.extend_from_slice(url);
        assert_eq!(parse_reply(&frame(REPLY, &payload), from).unwrap(), "http://192.168.1.141:80");
        assert_eq!(parse_reply(&frame(REPLY, &[TAG_DEVICE_ID, 4, 1, 2, 3, 4]), from).unwrap(), "http://192.168.1.141");
        let mut bad = frame(REPLY, &payload);
        bad[6] ^= 1;
        assert!(parse_reply(&bad, from).is_none(), "bad checksum");
        assert!(parse_reply(&p, from).is_none(), "a request, not a reply");
    }
}

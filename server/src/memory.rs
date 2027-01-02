//! The hub's own memory, in its log every 15 minutes (hub_memory), so "how lean is it" is measured, not
//! guessed:
//!
//! - rss_mb: what the hub's process holds (/proc/self/status VmRSS); threads: its threads.
//! - cg_anon_mb / cg_file_mb: the container as Linux counts it. cg_file is files the hub has read or
//!   served, cached by Linux; counted against the container but given back whenever anything needs it.
//!
//! After ffmpeg reads a file in bulk (a waveform, a small copy) the hub tells Linux it's done with it
//! (drop_cache), so reading a whole library doesn't leave its cache on the hub's account.

use std::path::Path;
use std::time::Duration;

const EVERY: Duration = Duration::from_secs(15 * 60);

pub async fn log_forever() {
    loop {
        log("periodic");
        tokio::time::sleep(EVERY).await;
    }
}

pub fn log(why: &str) {
    let status = std::fs::read_to_string("/proc/self/status").unwrap_or_default();
    let field = |name: &str| -> Option<u64> {
        status
            .lines()
            .find_map(|l| l.strip_prefix(name))
            .and_then(|v| v.split_whitespace().next())
            .and_then(|n| n.parse().ok())
    };
    let rss = field("VmRSS:").map(|kb| mb(kb * 1024));
    let threads = field("Threads:");
    let stat = std::fs::read_to_string("/sys/fs/cgroup/memory.stat").unwrap_or_default();
    let cg = |name: &str| -> Option<String> {
        stat.lines()
            .find_map(|l| l.strip_prefix(name).and_then(|r| r.strip_prefix(' ')))
            .and_then(|n| n.trim().parse::<u64>().ok())
            .map(mb)
    };
    crate::event!(
        "hub_memory",
        "why" => why,
        "rss_mb" => rss,
        "threads" => threads,
        "cg_anon_mb" => cg("anon"),
        "cg_file_mb" => cg("file"),
    );
}

fn mb(bytes: u64) -> String {
    format!("{:.1}", bytes as f64 / (1u64 << 20) as f64)
}

/// Tells Linux the hub is done with a file it read in bulk; harmless if it fails.
pub fn drop_cache(path: &Path) {
    #[cfg(target_os = "linux")]
    {
        use std::os::fd::AsRawFd;
        if let Ok(f) = std::fs::File::open(path) {
            unsafe {
                libc::posix_fadvise(f.as_raw_fd(), 0, 0, libc::POSIX_FADV_DONTNEED);
            }
        }
    }
    #[cfg(not(target_os = "linux"))]
    let _ = path;
}

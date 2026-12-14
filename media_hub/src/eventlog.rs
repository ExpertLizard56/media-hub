//! The hub's own diagnostics, kept next to the boxes' (diagnostics/hub/<day>.log, pruned with them) in the
//! same line format, so both read the same way and line up by time:
//!
//! ```text
//! 2026-09-30T04:24:16.022875Z stream_errors channel=16.15 lost=21 signal_quality=49
//! ```
//!
//! Other processes read these lines (the Recorder and the PC's Playback report grep `stremio_`), so the
//! format is fixed: the time (RFC 3339, UTC, decimals as needed), the event's name, then key=value pairs;
//! a value with a space, tab, newline or quote is quoted, with its quotes escaped and newlines made spaces.

use std::path::PathBuf;
use std::sync::Mutex;

use chrono::Utc;

use crate::hub::{append_file, rfc3339_nano};

static DIR: Mutex<Option<PathBuf>> = Mutex::new(None);

/// Where the hub log goes; nothing is written to a file before this is called (tests leave it unset).
pub fn set_dir(dir: PathBuf) {
    *DIR.lock().unwrap() = Some(dir);
}

/// One field's value as the line shows it.
pub fn quote(text: &str) -> String {
    if text.contains([' ', '\t', '\n', '"']) {
        format!("\"{}\"", text.replace('"', "\\\"").replace('\n', " "))
    } else {
        text.to_string()
    }
}

/// The line for an event (without its time): name, then each field whose value is Some.
pub fn format(name: &str, fields: &[(&str, Option<String>)]) -> String {
    let mut line = name.to_string();
    for (k, v) in fields {
        if let Some(v) = v {
            line.push(' ');
            line.push_str(k);
            line.push('=');
            line.push_str(&quote(v));
        }
    }
    line
}

/// Writes one event: to the container's log and to today's (UTC) file.
pub fn write(name: &str, fields: &[(&str, Option<String>)]) {
    let now = Utc::now();
    let body = format(name, fields);
    crate::logf(&body);
    let guard = DIR.lock().unwrap();
    let Some(dir) = guard.as_ref() else { return };
    if let Err(e) = std::fs::create_dir_all(dir) {
        crate::logf(&format!("hub log: {e}"));
        return;
    }
    let line = format!("{} {body}\n", rfc3339_nano(&now));
    let file = dir.join(format!("{}.log", now.format("%Y-%m-%d")));
    if let Err(e) = append_file(&file, &line) {
        crate::logf(&format!("hub log: {e}"));
    }
}

/// A value for a field: anything shown with Display; an Option leaves the field out when None.
pub trait Field {
    fn field(&self) -> Option<String>;
}

macro_rules! display_field {
    ($($t:ty),*) => {$(
        impl Field for $t {
            fn field(&self) -> Option<String> { Some(self.to_string()) }
        }
    )*};
}
display_field!(str, String, bool, i32, i64, u8, u16, u32, u64, usize, isize, char, crate::hub::GoTime, std::io::Error, serde_json::Error);

impl Field for f64 {
    fn field(&self) -> Option<String> {
        Some(crate::hub::go_float(*self))
    }
}
impl Field for f32 {
    fn field(&self) -> Option<String> {
        Some(crate::hub::go_float(*self as f64))
    }
}
impl Field for std::time::Duration {
    fn field(&self) -> Option<String> {
        Some(crate::hub::go_duration(*self))
    }
}
impl<T: Field + ?Sized> Field for &T {
    fn field(&self) -> Option<String> {
        (**self).field()
    }
}
impl<T: Field> Field for Option<T> {
    fn field(&self) -> Option<String> {
        self.as_ref().and_then(|v| v.field())
    }
}
impl Field for std::net::IpAddr {
    fn field(&self) -> Option<String> {
        Some(self.to_string())
    }
}

/// `event!("tuned", "channel" => ch, "tuner" => n)`: one line in the hub log.
#[macro_export]
macro_rules! event {
    ($name:expr $(, $k:expr => $v:expr)* $(,)?) => {
        $crate::eventlog::write($name, &[$(($k, $crate::eventlog::Field::field(&$v))),*])
    };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lines_like_go() {
        let none: Option<String> = None;
        let fields = [
            ("channel", "16.15".field()),
            ("lost", 21u32.field()),
            ("name", "Living Room \"TV\"".field()),
            ("gone", none.field()),
            ("ok", true.field()),
            ("took", std::time::Duration::from_millis(1500).field()),
        ];
        assert_eq!(
            format("stream_errors", &fields),
            r#"stream_errors channel=16.15 lost=21 name="Living Room \"TV\"" ok=true took=1.5s"#
        );
    }
}

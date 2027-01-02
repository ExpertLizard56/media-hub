//! What goes back to Kotlin: records, one a line, fields split by tabs, the first field saying
//! what the record is. Tabs, line breaks and backslashes inside a field are escaped (\t \n \r \\).
//!
//! - `C` a channel: id, source, name, number, group, logo, stream, guide id, network, country, number label
//! - `G` a channel the guide answered for (it gets a list, even an empty one): channel id
//! - `P` a programme: channel id, start, end (epoch seconds), title, description, episode
//! - anything else: per call (counts for the log)

#![cfg_attr(not(feature = "tv"), allow(dead_code))]

use std::fmt::Write;

#[derive(Default)]
pub struct Out(pub String);

impl Out {
    pub fn record(&mut self, kind: &str, fields: &[&str]) {
        self.0.push_str(kind);
        for f in fields {
            self.0.push('\t');
            escape(&mut self.0, f);
        }
        self.0.push('\n');
    }

    pub fn channel(&mut self, c: &Channel) {
        let number = c.number.map(|n| n.to_string()).unwrap_or_default();
        let o = |s: &Option<String>| s.clone().unwrap_or_default();
        self.record(
            "C",
            &[
                &c.id,
                c.source,
                &c.name,
                &number,
                &o(&c.group),
                &o(&c.logo),
                &c.stream,
                &o(&c.guide_id),
                &o(&c.network),
                &o(&c.country),
                &o(&c.number_label),
            ],
        );
    }

    pub fn guide_for(&mut self, channel_id: &str) {
        self.record("G", &[channel_id]);
    }

    pub fn programme(&mut self, p: &Programme) {
        let mut start = String::new();
        let mut end = String::new();
        let _ = write!(start, "{}", p.start);
        let _ = write!(end, "{}", p.end);
        self.record(
            "P",
            &[
                &p.channel_id,
                &start,
                &end,
                &p.title,
                p.description.as_deref().unwrap_or(""),
                p.episode.as_deref().unwrap_or(""),
            ],
        );
    }

    /// Each channel in `ids` with its programmes, by start.
    pub fn guide(
        &mut self,
        ids: &[String],
        by_channel: &mut std::collections::HashMap<String, Vec<Programme>>,
    ) {
        for id in ids {
            self.guide_for(id);
            if let Some(list) = by_channel.get_mut(id) {
                list.sort_by_key(|p| p.start);
                for p in list.iter() {
                    self.programme(p);
                }
            }
        }
    }
}

fn escape(to: &mut String, s: &str) {
    if !s.contains(['\t', '\n', '\r', '\\']) {
        to.push_str(s);
        return;
    }
    for ch in s.chars() {
        match ch {
            '\t' => to.push_str("\\t"),
            '\n' => to.push_str("\\n"),
            '\r' => to.push_str("\\r"),
            '\\' => to.push_str("\\\\"),
            c => to.push(c),
        }
    }
}

/// One channel, as the app's Kotlin `Channel` has it.
#[derive(Clone, Debug, Default)]
pub struct Channel {
    pub id: String,
    pub source: &'static str,
    pub name: String,
    pub number: Option<i64>,
    pub group: Option<String>,
    pub logo: Option<String>,
    pub stream: String,
    pub guide_id: Option<String>,
    pub network: Option<String>,
    pub country: Option<String>,
    pub number_label: Option<String>,
}

#[derive(Clone, Debug)]
pub struct Programme {
    pub channel_id: String,
    pub title: String,
    pub start: i64,
    pub end: i64,
    pub description: Option<String>,
    pub episode: Option<String>,
}

/// An episode as every source gives it: "S14 E7 · Title", "S14 E7", or the title alone; None if nothing.
pub fn episode_label(
    season: Option<i64>,
    number: Option<i64>,
    title: Option<&str>,
) -> Option<String> {
    let code = match (season, number) {
        (Some(s), Some(n)) => Some(format!("S{s} E{n}")),
        _ => None,
    };
    let title = title.map(str::trim).filter(|t| !t.is_empty());
    match (code, title) {
        (Some(c), Some(t)) => Some(format!("{c} · {t}")),
        (Some(c), None) => Some(c),
        (None, Some(t)) => Some(t.to_string()),
        (None, None) => None,
    }
}

/// Text that's there: trimmed, None if empty.
pub fn there(s: &str) -> Option<String> {
    let t = s.trim();
    (!t.is_empty()).then(|| t.to_string())
}

/// "guide id<TAB>channel id" lines, as Kotlin sends which channels it wants a guide for.
pub fn wanted(text: &str) -> Vec<(String, String)> {
    text.lines()
        .filter_map(|l| l.split_once('\t'))
        .map(|(g, c)| (g.to_string(), c.to_string()))
        .collect()
}

/// Seconds since 1970 for a date and time in UTC; None if it isn't one.
pub fn epoch(year: i64, month: i64, day: i64, hour: i64, minute: i64, second: i64) -> Option<i64> {
    if !(1..=12).contains(&month)
        || day < 1
        || hour > 23
        || minute > 59
        || second > 59
        || hour < 0
        || minute < 0
        || second < 0
    {
        return None;
    }
    let leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0;
    let days_in = [
        31,
        if leap { 29 } else { 28 },
        31,
        30,
        31,
        30,
        31,
        31,
        30,
        31,
        30,
        31,
    ];
    if day > days_in[(month - 1) as usize] {
        return None;
    }
    // Days from civil (Howard Hinnant).
    let y = if month <= 2 { year - 1 } else { year };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let mp = (month + 9) % 12;
    let doy = (153 * mp + 2) / 5 + day - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146_097 + doe - 719_468;
    Some(days * 86_400 + hour * 3600 + minute * 60 + second)
}

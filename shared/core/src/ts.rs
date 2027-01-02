//! The live-stream half of timeshift: each channel's MPEG-TS stream, as it arrives, joined back up
//! after its connection drops ([Rejoiner]) and indexed by keyframe ([Indexer]), so the recording
//! reads as one unbroken stream that can be skipped through. [Recorder] does both in one pass over
//! each read and hands back the bytes to write in one piece (Kotlin wrote them a packet at a time,
//! copying each packet again for the indexer).

pub const PACKET: usize = 188;
const SYNC: u8 = 0x47;
const PTS_MASK: i64 = (1 << 33) - 1;
const TYPE_H264: i32 = 0x1B;
const TYPE_H265: i32 = 0x24;

fn video_type(t: i32) -> bool {
    matches!(t, 0x01 | 0x02 | TYPE_H264 | TYPE_H265) // MPEG-1/2 video, H.264, H.265
}

fn u16_at(p: &[u8], i: usize) -> usize {
    ((p[i] as usize) << 8) | p[i + 1] as usize
}

fn pid(p: &[u8]) -> usize {
    ((p[1] as usize & 0x1F) << 8) | p[2] as usize
}

fn starts_unit(p: &[u8]) -> bool {
    p[1] & 0x40 != 0
}

fn control(p: &[u8]) -> u8 {
    (p[3] >> 4) & 3
}

/// Where the packet's payload starts, if it has one.
fn payload(p: &[u8]) -> Option<usize> {
    let c = control(p);
    if c & 1 == 0 {
        return None;
    }
    let start = if c & 2 != 0 { 5 + p[4] as usize } else { 4 };
    (start < PACKET).then_some(start)
}

/// The broadcaster's own "a picture that can be decoded alone starts here" flag.
fn random_access(p: &[u8]) -> bool {
    control(p) & 2 != 0 && p[4] > 0 && p[5] & 0x40 != 0
}

/// Where the PES header's PTS is, if this payload starts a PES with one.
fn pts_at(p: &[u8], payload: usize) -> Option<usize> {
    let pes =
        payload + 14 <= PACKET && p[payload] == 0 && p[payload + 1] == 0 && p[payload + 2] == 1;
    (pes && p[payload + 7] & 0x80 != 0).then_some(payload + 9)
}

/// Where the PES header's DTS is, if it has one.
fn dts_at(p: &[u8], payload: usize) -> Option<usize> {
    (payload + 19 <= PACKET && p[payload + 7] & 0xC0 == 0xC0).then_some(payload + 14)
}

fn read_ts(p: &[u8], i: usize) -> i64 {
    (((p[i] as i64 >> 1) & 7) << 30)
        | ((p[i + 1] as i64) << 22)
        | ((p[i + 2] as i64 >> 1) << 15)
        | ((p[i + 3] as i64) << 7)
        | (p[i + 4] as i64 >> 1)
}

/// Writes a PTS or DTS back in place, keeping its 4-bit prefix and marker bits.
fn write_ts(p: &mut [u8], i: usize, value: i64) {
    let v = value & PTS_MASK;
    p[i] = (p[i] & 0xF0) | ((v >> 29) as u8 & 0x0E) | 1;
    p[i + 1] = (v >> 22) as u8;
    p[i + 2] = ((v >> 14) as u8 & 0xFE) | 1;
    p[i + 3] = (v >> 7) as u8;
    p[i + 4] = ((v << 1) as u8 & 0xFE) | 1;
}

/// Where the adaptation field's PCR is, if it carries one.
fn pcr_at(p: &[u8]) -> Option<usize> {
    (control(p) & 2 != 0 && p[4] >= 7 && p[5] & 0x10 != 0).then_some(6)
}

fn read_pcr(p: &[u8], i: usize) -> i64 {
    ((p[i] as i64) << 25)
        | ((p[i + 1] as i64) << 17)
        | ((p[i + 2] as i64) << 9)
        | ((p[i + 3] as i64) << 1)
        | (p[i + 4] as i64 >> 7)
}

fn write_pcr(p: &mut [u8], i: usize, value: i64) {
    let v = value & PTS_MASK;
    p[i] = (v >> 25) as u8;
    p[i + 1] = (v >> 17) as u8;
    p[i + 2] = (v >> 9) as u8;
    p[i + 3] = (v >> 1) as u8;
    p[i + 4] = (((v & 1) as u8) << 7) | (p[i + 4] & 0x7F);
}

/// `a` − `b` on the 33-bit clock, the short way round: negative if `a` is earlier.
fn clock_diff(a: i64, b: i64) -> i64 {
    let d = (a - b) & PTS_MASK;
    if d >= 1 << 32 { d - (1 << 33) } else { d }
}

/// Whether the video data from `from` begins a picture that can be decoded alone.
fn starts_picture(p: &[u8], from: usize, kind: i32) -> bool {
    let mut i = from;
    while i + 4 < PACKET {
        if p[i] == 0 && p[i + 1] == 0 && p[i + 2] == 1 {
            let code = p[i + 3];
            let yes = match kind {
                TYPE_H264 => code & 0x1F == 5 || code & 0x1F == 7,
                TYPE_H265 => (16..=21).contains(&((code >> 1) & 0x3F)) || (code >> 1) & 0x3F == 32,
                // MPEG-2: a sequence header, or a picture header saying it's an I picture.
                _ => code == 0xB3 || (code == 0 && i + 5 < PACKET && (p[i + 5] >> 3) & 7 == 1),
            };
            if yes {
                return true;
            }
            i += 3;
        } else {
            i += 1;
        }
    }
    false
}

/// A video keyframe's PTS, if this packet starts one.
fn keyframe_pts(p: &[u8], video_pid: Option<usize>, kind: i32) -> Option<i64> {
    if Some(pid(p)) != video_pid || !starts_unit(p) {
        return None;
    }
    let pl = payload(p)?;
    let at = pts_at(p, pl)?;
    let data = pl + 9 + p[pl + 8] as usize;
    (random_access(p) || starts_picture(p, data, kind)).then(|| read_ts(p, at))
}

/// Follows the stream's program tables (PAT, PMT) to know its PIDs and which one is the video.
#[derive(Default)]
struct ProgramMap {
    pmt_pid: Option<usize>,
    video_pid: Option<usize>,
    video_type: i32,
    elementary: Vec<usize>,
}

impl ProgramMap {
    /// Reads the packet if it's a table; true if it was.
    fn read(&mut self, p: &[u8]) -> bool {
        let id = pid(p);
        if id != 0 && Some(id) != self.pmt_pid {
            return false;
        }
        let Some(pl) = payload(p).filter(|_| starts_unit(p)) else {
            return true;
        };
        if id == 0 {
            self.pat(p, pl)
        } else {
            self.pmt(p, pl)
        }
        true
    }

    fn pat(&mut self, p: &[u8], pl: usize) {
        let section = pl + 1 + p[pl] as usize;
        if section + 8 > PACKET || p[section] != 0 {
            return;
        }
        let end = (section + 3 + (u16_at(p, section + 1) & 0xFFF))
            .saturating_sub(4)
            .min(PACKET);
        let mut i = section + 8;
        while i + 4 <= end {
            if u16_at(p, i) != 0 {
                self.pmt_pid = Some(u16_at(p, i + 2) & 0x1FFF);
                return;
            }
            i += 4;
        }
    }

    fn pmt(&mut self, p: &[u8], pl: usize) {
        let section = pl + 1 + p[pl] as usize;
        if section + 12 > PACKET || p[section] != 2 {
            return;
        }
        let end = (section + 3 + (u16_at(p, section + 1) & 0xFFF))
            .saturating_sub(4)
            .min(PACKET);
        let mut i = section + 12 + (u16_at(p, section + 10) & 0xFFF);
        self.elementary.clear();
        while i + 5 <= end {
            let kind = p[i] as i32;
            let id = u16_at(p, i + 1) & 0x1FFF;
            self.elementary.push(id);
            if self.video_pid.is_none() && video_type(kind) {
                self.video_pid = Some(id);
                self.video_type = kind;
            }
            i += 5 + (u16_at(p, i + 3) & 0xFFF);
        }
    }
}

/// Finds where playback can start: each video keyframe, with its byte position and its time, on
/// the player's own timeline (microseconds from the first timestamp in the stream, as media3's TS
/// extractor counts them). Fed whole packets only (what the [Rejoiner] passes on).
#[derive(Default)]
pub struct Indexer {
    programs: ProgramMap,
    base_pts: Option<i64>,
    /// The latest video time seen: the live edge of the recording; -1 before one.
    pub latest_us: i64,
}

impl Indexer {
    fn packet(&mut self, p: &[u8], offset: i64, keyframes: &mut Vec<i64>) {
        if self.programs.read(p) {
            return;
        }
        let id = pid(p);
        if !self.programs.elementary.contains(&id) || !starts_unit(p) {
            return;
        }
        let Some(pl) = payload(p) else { return };
        let Some(at) = pts_at(p, pl) else { return };
        let pts = read_ts(p, at);
        // The extractor counts from the first timestamp it meets, on any stream.
        let base = *self.base_pts.get_or_insert(pts);
        if Some(id) != self.programs.video_pid {
            return;
        }
        let time_us = ((pts - base) & PTS_MASK) * 100 / 9;
        self.latest_us = time_us;
        let data = pl + 9 + p[pl + 8] as usize;
        if random_access(p) || starts_picture(p, data, self.programs.video_type) {
            keyframes.push(offset);
            keyframes.push(time_us);
        }
    }
}

/// How a reconnection was joined up.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum How {
    /// The stream's clock carried on: kept as sent.
    Continued,
    /// The start was sent again: dropped up to the first new keyframe.
    OverlapDropped,
    /// The clock restarted: timestamps moved to carry on.
    Retimed,
    /// No keyframe turned up: kept as sent from then on.
    GaveUp,
}

impl How {
    pub fn name(self) -> &'static str {
        match self {
            How::Continued => "continued",
            How::OverlapDropped => "overlap_dropped",
            How::Retimed => "retimed",
            How::GaveUp => "gave_up",
        }
    }
}

/// One frame at 25 fps, on the 90 kHz clock: the least a rejoin moves on by.
const FRAME_TICKS: i64 = 3_600;
/// How much later than the time the connection was down still counts as the clock carrying on.
const CONTINUE_SLACK_TICKS: i64 = 30 * 90_000;
/// A stretch sent again up to this long is dropped; longer, the stream is retimed (no long wait).
const OVERLAP_TICKS: i64 = 20 * 90_000;
/// Dropping more than this before carrying on is reported as an overlap.
const OVERLAP_REPORT_BYTES: i64 = 64 * 1024;
/// No keyframe in this much: carry on as sent.
const GIVE_UP_BYTES: i64 = 16 * 1024 * 1024;

/// Joins a channel's stream back up after its connection drops and is made again (Oct 4).
/// Providers end a connection every few minutes, and the next one doesn't follow on: some send
/// the last stretch again, some restart the clock. So after a reconnection nothing is kept until
/// the next video keyframe after what's recorded: kept as is if the clock carried on, a short
/// stretch sent again dropped, else every timestamp moved on to carry on from the last picture,
/// as much later as the connection was down. Only whole packets are passed on.
#[derive(Default)]
pub struct Rejoiner {
    programs: ProgramMap,
    /// The latest video timestamp passed on (after retiming), on the 90 kHz clock.
    last_video_pts: Option<i64>,
    /// Added to every timestamp passed on.
    shift: i64,
    rejoining: bool,
    gap_ticks: i64,
    dropped: i64,
}

impl Rejoiner {
    /// Whether to keep the packet (retimed in place if need be); a finished rejoin goes in `rejoins`.
    fn packet(&mut self, p: &mut [u8], rejoins: &mut Vec<(How, i64, i64)>) -> bool {
        // Tables are always kept: the new connection's are needed to read what follows them.
        if self.programs.read(p) {
            return true;
        }
        if self.rejoining && !self.rejoin_at(p, rejoins) {
            self.dropped += PACKET as i64;
            if self.dropped > GIVE_UP_BYTES {
                self.finish(How::GaveUp, 0, 0, rejoins);
            }
            return false;
        }
        if self.shift != 0 {
            self.retime(p);
        }
        if Some(pid(p)) == self.programs.video_pid
            && starts_unit(p)
            && let Some(at) = payload(p).and_then(|pl| pts_at(p, pl))
        {
            self.last_video_pts = Some(read_ts(p, at));
        }
        true
    }

    fn rejoin_at(&mut self, p: &[u8], rejoins: &mut Vec<(How, i64, i64)>) -> bool {
        let Some(pts) = keyframe_pts(p, self.programs.video_pid, self.programs.video_type) else {
            return false;
        };
        let last = self.last_video_pts.unwrap_or(0);
        let after = clock_diff(pts, last); // how much later than the last recorded picture
        if after > 0 && after <= self.gap_ticks + CONTINUE_SLACK_TICKS {
            self.finish(How::Continued, 0, after, rejoins)
        } else if after <= 0 && after > -OVERLAP_TICKS {
            false // a short stretch sent again: wait for a keyframe past it
        } else {
            let shift = clock_diff(last + self.gap_ticks.max(FRAME_TICKS), pts);
            self.finish(How::Retimed, shift, self.gap_ticks, rejoins)
        }
    }

    fn finish(
        &mut self,
        how: How,
        shift: i64,
        jump_ticks: i64,
        rejoins: &mut Vec<(How, i64, i64)>,
    ) -> bool {
        self.rejoining = false;
        self.shift = (self.shift + shift) & PTS_MASK;
        let how = if how == How::Continued && self.dropped > OVERLAP_REPORT_BYTES {
            How::OverlapDropped
        } else {
            how
        };
        rejoins.push((how, jump_ticks / 90, self.dropped));
        true
    }

    /// Moves the packet's PCR and PES timestamps by the shift.
    fn retime(&self, p: &mut [u8]) {
        if let Some(at) = pcr_at(p) {
            let v = read_pcr(p, at) + self.shift;
            write_pcr(p, at, v);
        }
        if !starts_unit(p) {
            return;
        }
        let Some(pl) = payload(p) else { return };
        let Some(at) = pts_at(p, pl) else { return };
        let v = read_ts(p, at) + self.shift;
        write_ts(p, at, v);
        if let Some(d) = dts_at(p, pl) {
            let v = read_ts(p, d) + self.shift;
            write_ts(p, d, v);
        }
    }
}

/// One channel's recording: what comes off the connection goes in, the bytes to record (whole
/// packets, joined up) come out, with the keyframes and rejoins found along the way.
pub struct Recorder {
    rejoiner: Rejoiner,
    pub indexer: Indexer,
    /// A packet split across two reads.
    partial: Vec<u8>,
    /// Bytes passed on so far: where the next one goes in the recording.
    pub written: i64,
    /// Keyframes found and not yet collected: offset, time (µs), offset, time, …
    pub keyframes: Vec<i64>,
    /// Rejoins finished and not yet collected: how, jump (ms), bytes dropped.
    pub rejoins: Vec<(How, i64, i64)>,
}

impl Default for Recorder {
    fn default() -> Self {
        Recorder {
            rejoiner: Rejoiner::default(),
            indexer: Indexer {
                latest_us: -1,
                ..Default::default()
            },
            partial: Vec::with_capacity(PACKET),
            written: 0,
            keyframes: Vec::new(),
            rejoins: Vec::new(),
        }
    }
}

impl Recorder {
    /// The connection was made again, `gap_ms` after the last bytes came: what follows is a new response.
    pub fn reconnected(&mut self, gap_ms: i64) {
        self.partial.clear(); // a packet the old connection cut off
        let r = &mut self.rejoiner;
        if r.last_video_pts.is_none() {
            return; // nothing recorded yet: nothing to join up with
        }
        r.rejoining = true;
        r.gap_ticks = gap_ms.max(0) * 90;
        r.dropped = 0;
    }

    /// Takes the next read off the connection; returns the bytes to record, in order (into `out`, cleared first).
    pub fn feed(&mut self, data: &[u8], out: &mut Vec<u8>) {
        out.clear();
        let mut i = 0;
        if !self.partial.is_empty() {
            let take = (PACKET - self.partial.len()).min(data.len());
            self.partial.extend_from_slice(&data[..take]);
            i = take;
            if self.partial.len() < PACKET {
                return;
            }
            let mut p = [0u8; PACKET];
            p.copy_from_slice(&self.partial);
            self.partial.clear();
            self.packet(&mut p, out);
        }
        // Whole packets; out-of-step bytes are skipped to the next sync byte.
        while i < data.len() {
            if data[i] != SYNC {
                i += 1;
                continue;
            }
            if i + PACKET > data.len() {
                self.partial.extend_from_slice(&data[i..]);
                return;
            }
            let mut p = [0u8; PACKET];
            p.copy_from_slice(&data[i..i + PACKET]);
            self.packet(&mut p, out);
            i += PACKET;
        }
    }

    fn packet(&mut self, p: &mut [u8; PACKET], out: &mut Vec<u8>) {
        if !self.rejoiner.packet(p, &mut self.rejoins) {
            return;
        }
        let offset = self.written + out.len() as i64;
        self.indexer.packet(p, offset, &mut self.keyframes);
        out.extend_from_slice(p);
    }

    /// Bytes recorded once `out` is written.
    pub fn wrote(&mut self, n: usize) {
        self.written += n as i64;
    }
}

//! Checks the MPEG-TS coming off the tuner as it's passed on: every 188-byte packet carries a 4-bit
//! counter per stream (PID), so a gap in it is a lost packet, and the tuner marks packets it couldn't
//! correct (transport error indicator). Weak reception shows up here before anyone hears it: the audio
//! skips while the picture holds up.

use std::collections::HashMap;

const PACKET: usize = 188;
const SYNC: u8 = 0x47;
const NULL_PID: u16 = 0x1FFF;

#[derive(Debug, Default)]
pub struct TsStats {
    pub packets: i64,
    /// Continuity-counter gaps.
    pub lost: i64,
    /// Packets the tuner flagged as uncorrectable.
    pub corrupt: i64,
    /// Times the 0x47 sync byte went missing and had to be found again.
    pub sync_losses: i64,
    pub lost_by_pid: HashMap<u16, i64>,
    counter: HashMap<u16, u8>,
    partial: Vec<u8>,
    out_of_step: bool,
}

/// The totals at one moment; the difference between two says what happened between.
#[derive(Debug, Default, Clone, Copy, PartialEq)]
pub struct TsCounts {
    pub packets: i64,
    pub lost: i64,
    pub corrupt: i64,
    pub sync_losses: i64,
}

impl TsCounts {
    pub fn minus(self, o: TsCounts) -> TsCounts {
        TsCounts {
            packets: self.packets - o.packets,
            lost: self.lost - o.lost,
            corrupt: self.corrupt - o.corrupt,
            sync_losses: self.sync_losses - o.sync_losses,
        }
    }
    pub fn troubled(&self) -> bool {
        self.lost > 0 || self.corrupt > 0 || self.sync_losses > 0
    }
}

impl TsStats {
    pub fn counts(&self) -> TsCounts {
        TsCounts { packets: self.packets, lost: self.lost, corrupt: self.corrupt, sync_losses: self.sync_losses }
    }

    /// Checks one chunk of the stream, carrying a packet split across chunks over to the next.
    pub fn add(&mut self, chunk: &[u8]) {
        let joined;
        let data: &[u8] = if self.partial.is_empty() {
            chunk
        } else {
            let mut d = std::mem::take(&mut self.partial);
            d.extend_from_slice(chunk);
            joined = d;
            &joined
        };
        let mut i = 0;
        while i + PACKET <= data.len() {
            if data[i] != SYNC {
                // Out of step: find the next sync byte that's followed by another one a packet later.
                if !self.out_of_step {
                    self.out_of_step = true;
                    self.sync_losses += 1;
                }
                let mut j = i + 1;
                while j + PACKET < data.len() && !(data[j] == SYNC && data[j + PACKET] == SYNC) {
                    j += 1;
                }
                i = j;
                if j + PACKET >= data.len() {
                    break; // not in this chunk: carry the rest over and keep looking
                }
                continue;
            }
            self.out_of_step = false;
            self.packet(&data[i..i + PACKET]);
            i += PACKET;
        }
        if i < data.len() {
            self.partial = data[i..].to_vec();
        }
    }

    fn packet(&mut self, p: &[u8]) {
        self.packets += 1;
        let pid = (u16::from(p[1] & 0x1F) << 8) | u16::from(p[2]);
        if pid == NULL_PID {
            return;
        }
        if p[1] & 0x80 != 0 {
            self.corrupt += 1;
        }
        let has_payload = p[3] & 0x10 != 0;
        // The adaptation field says the gap is on purpose.
        let discontinuity = p[3] & 0x20 != 0 && p[4] > 0 && p[5] & 0x80 != 0;
        let cc = p[3] & 0x0F;
        if !has_payload {
            return; // the counter only moves with a payload
        }
        if let Some(&last) = self.counter.get(&pid)
            && !discontinuity
            && cc != (last.wrapping_add(1)) & 0x0F
            && cc != last
        {
            let mut missing = i64::from(cc.wrapping_sub(last).wrapping_sub(1) & 0x0F);
            if missing == 0 {
                missing = 1;
            }
            self.lost += missing;
            *self.lost_by_pid.entry(pid).or_default() += missing;
        }
        self.counter.insert(pid, cc);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn packet(pid: u16, cc: u8) -> Vec<u8> {
        let mut p = vec![0xFFu8; PACKET];
        p[0] = SYNC;
        p[1] = (pid >> 8) as u8 & 0x1F;
        p[2] = pid as u8;
        p[3] = 0x10 | (cc & 0x0F);
        p
    }

    #[test]
    fn counts_gaps_and_splits() {
        let mut s = TsStats::default();
        let mut data = Vec::new();
        for cc in [0u8, 1, 2, 5, 6] {
            data.extend(packet(0x100, cc));
        }
        // Split mid-packet across two chunks.
        s.add(&data[..300]);
        s.add(&data[300..]);
        assert_eq!(s.packets, 5);
        assert_eq!(s.lost, 2);
        assert_eq!(s.lost_by_pid[&0x100], 2);
        // A wrap from 15 to 0 is no loss; garbage in between is one sync loss.
        let mut t = TsStats::default();
        let mut d = packet(0x101, 15);
        d.extend([1u8, 2, 3]);
        d.extend(packet(0x101, 0));
        d.extend(packet(0x101, 1));
        t.add(&d);
        assert_eq!((t.lost, t.sync_losses), (0, 1));
        let c = t.counts();
        assert!(c.troubled());
        assert!(!c.minus(c).troubled());
    }
}

//! Reading what a music file says about itself: title, artist, album, track number, length, and where
//! its cover picture is. MP3 (ID3v2 tags), WAV (RIFF LIST/INFO or an embedded ID3 chunk) and FLAC
//! (Vorbis comments). Anything a file doesn't say is left empty for the library to fill in from the
//! folder and file names (music::names_from_path). Only the start of a file is read, never the audio.

use std::io;

/// What a file says about itself. Zero values mean "not said".
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Tags {
    pub title: String,
    pub artist: String,
    pub album_artist: String,
    pub album: String,
    pub track: i64,
    pub disc: i64,
    pub year: i64,
    pub duration_ms: i64,
    /// The embedded cover picture, if any: where it is in the file, and its type.
    pub art_offset: i64,
    pub art_length: i64,
    pub art_mime: String,
}

/// How much of a file is read for tags: covers can be large, audio never is read.
pub const HEAD_LIMIT: i64 = 16 << 20;

/// Reading at a place, as Go's io.ReaderAt: a file, or bytes in a test.
pub trait At {
    /// Reads what it can at `off` (0 at the end).
    fn read_at(&self, buf: &mut [u8], off: u64) -> io::Result<usize>;
}

impl At for [u8] {
    fn read_at(&self, buf: &mut [u8], off: u64) -> io::Result<usize> {
        let off = off as usize;
        if off >= self.len() {
            return Ok(0);
        }
        let n = buf.len().min(self.len() - off);
        buf[..n].copy_from_slice(&self[off..off + n]);
        Ok(n)
    }
}

impl At for Vec<u8> {
    fn read_at(&self, buf: &mut [u8], off: u64) -> io::Result<usize> {
        self.as_slice().read_at(buf, off)
    }
}

impl At for std::fs::File {
    fn read_at(&self, buf: &mut [u8], off: u64) -> io::Result<usize> {
        #[cfg(unix)]
        {
            std::os::unix::fs::FileExt::read_at(self, buf, off)
        }
        #[cfg(windows)]
        {
            std::os::windows::fs::FileExt::seek_read(self, buf, off)
        }
    }
}

/// A part of a reader, as Go's io.SectionReader: reads past its end come up short.
struct Section<'a> {
    inner: &'a dyn At,
    base: i64,
    len: i64,
}

impl At for Section<'_> {
    fn read_at(&self, buf: &mut [u8], off: u64) -> io::Result<usize> {
        let off = off as i64;
        if off >= self.len {
            return Ok(0);
        }
        let n = (buf.len() as i64).min(self.len - off) as usize;
        self.inner.read_at(&mut buf[..n], (self.base + off) as u64)
    }
}

/// Fills buf from off; false if the reader ran out first (Go's ReadAt error).
fn full(r: &dyn At, buf: &mut [u8], off: i64) -> bool {
    if off < 0 {
        return false;
    }
    let mut done = 0;
    while done < buf.len() {
        match r.read_at(&mut buf[done..], off as u64 + done as u64) {
            Ok(0) | Err(_) => return false,
            Ok(n) => done += n,
        }
    }
    true
}

/// Reads what there is, up to buf's length.
fn some(r: &dyn At, buf: &mut [u8], off: i64) -> usize {
    let mut done = 0;
    while done < buf.len() {
        match r.read_at(&mut buf[done..], off as u64 + done as u64) {
            Ok(0) | Err(_) => break,
            Ok(n) => done += n,
        }
    }
    done
}

pub fn read_tags(r: &dyn At, size: i64, format: &str) -> Result<Tags, String> {
    match format {
        "mp3" => read_mp3(r, size),
        "wav" => read_wav(r, size),
        "flac" => read_flac(r, size),
        _ => Ok(Tags::default()),
    }
}

fn be32(b: &[u8]) -> u32 {
    u32::from_be_bytes([b[0], b[1], b[2], b[3]])
}
fn le32(b: &[u8]) -> u32 {
    u32::from_le_bytes([b[0], b[1], b[2], b[3]])
}

// ---- MP3 ----

fn read_mp3(r: &dyn At, size: i64) -> Result<Tags, String> {
    let mut t = Tags::default();
    let mut audio_start = 0;
    let mut head = [0u8; 10];
    if !full(r, &mut head, 0) {
        return Err("EOF".into());
    }
    if &head[..3] == b"ID3" {
        let tag_size = syncsafe(&head[6..10]) + 10;
        let section = Section { inner: r, base: 0, len: tag_size.min(HEAD_LIMIT) };
        read_id3(&section, 0, &mut t)?;
        audio_start = tag_size;
    }
    if t.duration_ms == 0 {
        t.duration_ms = mp3_duration(r, audio_start, size);
    }
    Ok(t)
}

/// Reads an ID3v2 tag at the start of r; base is where r starts in the file (for the cover).
fn read_id3(r: &dyn At, base: i64, t: &mut Tags) -> Result<(), String> {
    let mut head = [0u8; 10];
    if !full(r, &mut head, 0) {
        return Err("EOF".into());
    }
    if &head[..3] != b"ID3" {
        return Err("not an ID3 tag".into());
    }
    let major = head[3];
    let flags = head[5];
    let end = syncsafe(&head[6..10]) + 10;
    let mut pos: i64 = 10;
    if flags & 0x40 != 0 {
        // extended header: skip it
        let mut ext = [0u8; 4];
        if !full(r, &mut ext, pos) {
            return Err("EOF".into());
        }
        if major == 4 {
            pos += syncsafe(&ext);
        } else {
            pos += be32(&ext) as i64 + 4;
        }
    }
    let id_len = if major == 2 { 3 } else { 4 };
    let head_len: i64 = if major == 2 { 6 } else { 10 };
    let mut frame = [0u8; 10];
    while pos + head_len <= end {
        if !full(r, &mut frame[..head_len as usize], pos) {
            return Ok(()); // a tag cut short still gives what it had
        }
        if frame[0] == 0 {
            break; // padding
        }
        let mut id = String::from_utf8_lossy(&frame[..id_len]).to_string();
        let length: i64 = match major {
            2 => (frame[3] as i64) << 16 | (frame[4] as i64) << 8 | frame[5] as i64,
            4 => syncsafe(&frame[4..8]),
            _ => be32(&frame[4..8]) as i64,
        };
        let body = pos + head_len;
        if length <= 0 || body + length > end {
            break;
        }
        if major == 2 {
            id = match id.as_str() {
                "TT2" => "TIT2",
                "TP1" => "TPE1",
                "TP2" => "TPE2",
                "TAL" => "TALB",
                "TRK" => "TRCK",
                "TPA" => "TPOS",
                "TYE" => "TYER",
                "PIC" => "PIC",
                _ => "",
            }
            .to_string();
        }
        match id.as_str() {
            "TIT2" | "TPE1" | "TPE2" | "TALB" | "TRCK" | "TPOS" | "TYER" | "TDRC" => {
                let mut data = vec![0u8; length.min(4096) as usize];
                if full(r, &mut data, body) {
                    set_id3_text(t, &id, &id3_text(&data));
                }
            }
            "APIC" | "PIC" if t.art_length == 0 => read_id3_picture(r, base, body, length, major == 2, t),
            _ => {}
        }
        pos = body + length;
    }
    Ok(())
}

fn set_id3_text(t: &mut Tags, id: &str, value: &str) {
    let value = value.trim();
    if value.is_empty() {
        return;
    }
    match id {
        "TIT2" => t.title = value.to_string(),
        "TPE1" => t.artist = value.to_string(),
        "TPE2" => t.album_artist = value.to_string(),
        "TALB" => t.album = value.to_string(),
        "TRCK" => t.track = leading_number(value),
        "TPOS" => t.disc = leading_number(value),
        "TYER" | "TDRC" => t.year = leading_number(value),
        _ => {}
    }
}

/// Decodes a text frame: its first byte names the encoding. Several values (v2.4 separates them with a
/// zero) are joined with " / ".
fn id3_text(data: &[u8]) -> String {
    if data.is_empty() {
        return String::new();
    }
    let (enc, mut body) = (data[0], &data[1..]);
    let text = match enc {
        1 | 2 => {
            let mut big_endian = enc == 2;
            if body.len() >= 2 && body[0] == 0xFE && body[1] == 0xFF {
                big_endian = true;
                body = &body[2..];
            } else if body.len() >= 2 && body[0] == 0xFF && body[1] == 0xFE {
                big_endian = false;
                body = &body[2..];
            }
            let units: Vec<u16> = body
                .as_chunks::<2>()
                .0
                .iter()
                .map(|c| if big_endian { u16::from_be_bytes([c[0], c[1]]) } else { u16::from_le_bytes([c[0], c[1]]) })
                .collect();
            String::from_utf16_lossy(&units)
        }
        3 => String::from_utf8_lossy(body).to_string(),
        _ => latin1(body),
    };
    text.split('\0')
        .map(|p| p.strip_prefix('\u{feff}').unwrap_or(p))
        .filter(|p| !p.is_empty())
        .collect::<Vec<_>>()
        .join(" / ")
}

/// Notes where an attached picture's image is: the first one wins (usually the front cover).
fn read_id3_picture(r: &dyn At, base: i64, body: i64, length: i64, v22: bool, t: &mut Tags) {
    let mut data = vec![0u8; length.min(512) as usize];
    if !full(r, &mut data, body) || data.len() < 4 {
        return;
    }
    let enc = data[0];
    let mut i: usize;
    let mut mime;
    if v22 {
        // a three-letter format instead of a MIME type
        if data.len() < 5 {
            return;
        }
        mime = format!("image/{}", String::from_utf8_lossy(&data[1..4]).trim().to_lowercase());
        if mime == "image/jpg" {
            mime = "image/jpeg".into();
        }
        i = 4;
    } else {
        let Some(end) = data[1..].iter().position(|&b| b == 0) else { return };
        mime = String::from_utf8_lossy(&data[1..1 + end]).to_lowercase();
        i = 1 + end + 1;
    }
    i += 1; // picture type
    // The description, ended by a zero (two zeros, aligned, in UTF-16).
    if enc == 1 || enc == 2 {
        while i + 1 < data.len() && !(data[i] == 0 && data[i + 1] == 0) {
            i += 2;
        }
        i += 2;
    } else {
        let from = i.min(data.len());
        let Some(end) = data[from..].iter().position(|&b| b == 0) else { return };
        i += end + 1;
    }
    if i as i64 >= length {
        return;
    }
    if mime.is_empty() || !mime.starts_with("image/") {
        mime = "image/jpeg".into();
    }
    t.art_offset = base + body + i as i64;
    t.art_length = length - i as i64;
    t.art_mime = mime;
}

/// From a Xing/Info header (variable bitrate) if the first frame has one, otherwise from the first
/// frame's bitrate and the file's size (constant bitrate).
fn mp3_duration(r: &dyn At, start: i64, size: i64) -> i64 {
    let mut buf = vec![0u8; 4096];
    let n = some(r, &mut buf, start);
    buf.truncate(n);
    const BITRATES: [[i64; 15]; 2] = [
        [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160],
        [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320],
    ];
    const RATES: [i64; 3] = [44100, 48000, 32000];
    let mut i = 0;
    while i + 4 <= buf.len() {
        if buf[i] != 0xFF || buf[i + 1] & 0xE0 != 0xE0 {
            i += 1;
            continue;
        }
        let version = (buf[i + 1] >> 3) & 3; // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
        let layer = (buf[i + 1] >> 1) & 3; // 1 = Layer III
        let bitrate_index = (buf[i + 2] >> 4) as usize;
        let rate_index = ((buf[i + 2] >> 2) & 3) as usize;
        if version == 1 || layer != 1 || bitrate_index == 0 || bitrate_index == 15 || rate_index == 3 {
            i += 1;
            continue;
        }
        let mpeg1 = version == 3;
        let mut sample_rate = RATES[rate_index];
        let mut samples_per_frame = 1152;
        let mut table = 1;
        if !mpeg1 {
            table = 0;
            samples_per_frame = 576;
            sample_rate /= if version == 2 { 2 } else { 4 };
        }
        // Xing/Info: the frame count, after the side information.
        let mono = buf[i + 3] >> 6 == 3;
        let side_info = match (mpeg1, mono) {
            (true, true) => 17,
            (false, true) => 9,
            (false, false) => 17,
            (true, false) => 32,
        };
        let x = i + 4 + side_info;
        if x + 12 <= buf.len() && (&buf[x..x + 4] == b"Xing" || &buf[x..x + 4] == b"Info") && buf[x + 7] & 1 != 0 {
            let frames = be32(&buf[x + 8..]) as i64;
            return frames * samples_per_frame * 1000 / sample_rate;
        }
        let kbps = BITRATES[table][bitrate_index];
        return (size - start - i as i64) * 8 / kbps;
    }
    0
}

// ---- WAV ----

fn read_wav(r: &dyn At, size: i64) -> Result<Tags, String> {
    let mut t = Tags::default();
    let mut head = [0u8; 12];
    if !full(r, &mut head, 0) {
        return Err("EOF".into());
    }
    if &head[..4] != b"RIFF" || &head[8..12] != b"WAVE" {
        return Err("not a WAV file".into());
    }
    let (mut byte_rate, mut data_size) = (0i64, 0i64);
    let mut pos: i64 = 12;
    let mut chunk = [0u8; 8];
    while pos + 8 <= size {
        if !full(r, &mut chunk, pos) {
            break;
        }
        let length = le32(&chunk[4..]) as i64;
        let body = pos + 8;
        match &chunk[..4] {
            b"fmt " => {
                let mut f = [0u8; 16];
                if full(r, &mut f, body) {
                    byte_rate = le32(&f[8..12]) as i64;
                }
            }
            b"data" => data_size = length.min(size - body),
            b"LIST" => {
                if length <= HEAD_LIMIT {
                    let mut list = vec![0u8; length as usize];
                    if full(r, &mut list, body) {
                        read_riff_info(&list, &mut t);
                    }
                }
            }
            b"id3 " | b"ID3 " => {
                // A tag that can't be read leaves what the other chunks said as it is.
                let section = Section { inner: r, base: body, len: length.min(HEAD_LIMIT) };
                let _ = read_id3(&section, body, &mut t);
            }
            _ => {}
        }
        pos = body + length + (length & 1);
    }
    if byte_rate > 0 {
        t.duration_ms = data_size * 1000 / byte_rate;
    }
    Ok(t)
}

/// A LIST chunk of type INFO: INAM title, IART artist, IPRD album, ITRK track.
fn read_riff_info(list: &[u8], t: &mut Tags) {
    if list.len() < 4 || &list[..4] != b"INFO" {
        return;
    }
    let mut i = 4;
    while i + 8 <= list.len() {
        let id = &list[i..i + 4];
        let length = le32(&list[i + 4..]) as usize;
        if i + 8 + length > list.len() {
            return;
        }
        let raw = String::from_utf8_lossy(&list[i + 8..i + 8 + length]).to_string();
        let value = raw.trim_end_matches('\0').trim();
        if !value.is_empty() {
            match id {
                b"INAM" => t.title = value.to_string(),
                b"IART" => t.artist = value.to_string(),
                b"IPRD" => t.album = value.to_string(),
                b"ITRK" | b"IPRT" => t.track = leading_number(value),
                b"ICRD" => t.year = leading_number(value),
                _ => {}
            }
        }
        i += 8 + length + (length & 1);
    }
}

// ---- FLAC ----

fn read_flac(r: &dyn At, size: i64) -> Result<Tags, String> {
    let mut t = Tags::default();
    let mut head = [0u8; 4];
    if !full(r, &mut head, 0) {
        return Err("EOF".into());
    }
    if &head != b"fLaC" {
        return Err("not a FLAC file".into());
    }
    let mut pos: i64 = 4;
    let mut block = [0u8; 4];
    while pos + 4 <= size.min(HEAD_LIMIT) {
        if !full(r, &mut block, pos) {
            break;
        }
        let last = block[0] & 0x80 != 0;
        let kind = block[0] & 0x7F;
        let length = (block[1] as i64) << 16 | (block[2] as i64) << 8 | block[3] as i64;
        let body = pos + 4;
        match kind {
            0 => {
                // STREAMINFO: sample rate and total samples
                let mut info = [0u8; 18];
                if full(r, &mut info, body) {
                    let rate = (info[10] as i64) << 12 | (info[11] as i64) << 4 | (info[12] as i64) >> 4;
                    let samples = ((info[13] & 0x0F) as i64) << 32 | be32(&info[14..18]) as i64;
                    if rate > 0 {
                        t.duration_ms = samples * 1000 / rate;
                    }
                }
            }
            4 => {
                // VORBIS_COMMENT
                if length <= HEAD_LIMIT {
                    let mut data = vec![0u8; length as usize];
                    if full(r, &mut data, body) {
                        read_vorbis_comments(&data, &mut t);
                    }
                }
            }
            6 => {
                // PICTURE
                if t.art_length == 0 {
                    read_flac_picture(r, body, length, &mut t);
                }
            }
            _ => {}
        }
        if last {
            break;
        }
        pos = body + length;
    }
    Ok(t)
}

fn read_vorbis_comments(data: &[u8], t: &mut Tags) {
    if data.len() < 8 {
        return;
    }
    let vendor = le32(data) as usize;
    let mut i = 4usize.saturating_add(vendor);
    if i.saturating_add(4) > data.len() {
        return;
    }
    let count = le32(&data[i..]) as usize;
    i += 4;
    let mut n = 0;
    while n < count && i + 4 <= data.len() {
        n += 1;
        let length = le32(&data[i..]) as usize;
        i += 4;
        if i.saturating_add(length) > data.len() {
            return;
        }
        let comment = String::from_utf8_lossy(&data[i..i + length]).to_string();
        i += length;
        let Some((key, value)) = comment.split_once('=') else { continue };
        let value = value.trim();
        if value.is_empty() {
            continue;
        }
        match key.to_uppercase().as_str() {
            "TITLE" => t.title = value.to_string(),
            "ARTIST" => {
                if t.artist.is_empty() {
                    t.artist = value.to_string();
                } else {
                    t.artist = format!("{} / {value}", t.artist);
                }
            }
            "ALBUMARTIST" | "ALBUM ARTIST" => t.album_artist = value.to_string(),
            "ALBUM" => t.album = value.to_string(),
            "TRACKNUMBER" => t.track = leading_number(value),
            "DISCNUMBER" => t.disc = leading_number(value),
            "DATE" | "YEAR" => t.year = leading_number(value),
            _ => {}
        }
    }
}

fn read_flac_picture(r: &dyn At, body: i64, length: i64, t: &mut Tags) {
    let mut head = vec![0u8; length.min(4096) as usize];
    if !full(r, &mut head, body) || head.len() < 8 {
        return;
    }
    let mut i = 4usize; // picture type
    let mime_len = be32(&head[i..]) as usize;
    i += 4;
    if i.saturating_add(mime_len).saturating_add(4) > head.len() {
        return;
    }
    let mut mime = String::from_utf8_lossy(&head[i..i + mime_len]).to_lowercase();
    i += mime_len;
    let desc_len = be32(&head[i..]) as usize;
    i = i.saturating_add(4 + desc_len + 16); // description, width, height, depth, colours
    if i.saturating_add(4) > head.len() {
        return;
    }
    let data_len = be32(&head[i..]) as i64;
    i += 4;
    if i as i64 + data_len > length {
        return;
    }
    if !mime.starts_with("image/") {
        mime = "image/jpeg".into();
    }
    t.art_offset = body + i as i64;
    t.art_length = data_len;
    t.art_mime = mime;
}

// ---- helpers ----

fn syncsafe(b: &[u8]) -> i64 {
    ((b[0] & 0x7F) as i64) << 21 | ((b[1] & 0x7F) as i64) << 14 | ((b[2] & 0x7F) as i64) << 7 | (b[3] & 0x7F) as i64
}

fn latin1(b: &[u8]) -> String {
    b.iter().map(|&c| c as char).collect()
}

/// Reads "7", "07/12" or "2019-05-03" as 7, 7 and 2019; 0 if there's no number.
pub fn leading_number(s: &str) -> i64 {
    let s = s.trim();
    let end = s.bytes().take_while(u8::is_ascii_digit).count();
    s[..end].parse().unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn id3_frame(id: &str, body: &[u8]) -> Vec<u8> {
        let mut b = id.as_bytes().to_vec();
        b.extend((body.len() as u32).to_be_bytes());
        b.extend([0, 0]);
        b.extend(body);
        b
    }

    fn id3_tag(frames: &[Vec<u8>]) -> Vec<u8> {
        let body: Vec<u8> = frames.concat();
        let size = body.len();
        let mut head = vec![b'I', b'D', b'3', 3, 0, 0];
        head.extend([(size >> 21 & 0x7F) as u8, (size >> 14 & 0x7F) as u8, (size >> 7 & 0x7F) as u8, (size & 0x7F) as u8]);
        head.extend(body);
        head
    }

    fn with(enc: u8, text: &str) -> Vec<u8> {
        let mut v = vec![enc];
        v.extend(text.as_bytes());
        v
    }

    #[test]
    fn read_mp3() {
        let utf16_title = [1, 0xFF, 0xFE, b'H', 0, b'o', 0, b'l', 0, b'i', 0, b'd', 0, b'a', 0, b'y', 0];
        let picture = with(0, "image/png\x00\x03cover\x00PNGDATA");
        let mut file = id3_tag(&[
            id3_frame("TIT2", &utf16_title),
            id3_frame("TPE1", &with(0, "Green Day")),
            id3_frame("TALB", &with(3, "American Idiot")),
            id3_frame("TRCK", &with(0, "3/13")),
            id3_frame("TYER", &with(0, "2004")),
            id3_frame("APIC", &picture),
        ]);
        // One MPEG-1 Layer III frame header at 128 kbps, 44.1 kHz, then "audio".
        file.extend([0xFF, 0xFB, 0x90, 0x00]);
        file.extend(vec![0u8; 16000 - 4]);
        let got = read_tags(&file, file.len() as i64, "mp3").unwrap();
        assert_eq!(
            (got.title.as_str(), got.artist.as_str(), got.album.as_str(), got.track, got.year),
            ("Holiday", "Green Day", "American Idiot", 3, 2004)
        );
        assert_eq!(got.duration_ms, 1000); // 16000 bytes at 128 kbps
        let (o, l) = (got.art_offset as usize, got.art_length as usize);
        assert_eq!(got.art_mime, "image/png");
        assert_eq!(&file[o..o + l], b"PNGDATA");
    }

    fn riff_chunk(id: &str, body: &[u8]) -> Vec<u8> {
        let mut b = id.as_bytes().to_vec();
        b.extend((body.len() as u32).to_le_bytes());
        b.extend(body);
        if body.len() % 2 == 1 {
            b.push(0);
        }
        b
    }

    #[test]
    fn read_wav() {
        let mut fmt_body = vec![0u8; 16];
        fmt_body[0..2].copy_from_slice(&0x11u16.to_le_bytes()); // IMA ADPCM, as some WAVs are
        fmt_body[2..4].copy_from_slice(&2u16.to_le_bytes());
        fmt_body[4..8].copy_from_slice(&44100u32.to_le_bytes());
        fmt_body[8..12].copy_from_slice(&44359u32.to_le_bytes()); // bytes per second
        let mut info = b"INFO".to_vec();
        info.extend(riff_chunk("INAM", b"Aerials\x00"));
        info.extend(riff_chunk("IART", b"System of a Down\x00"));
        info.extend(riff_chunk("IPRD", b"Toxicity\x00"));
        let mut body = b"WAVE".to_vec();
        body.extend(riff_chunk("fmt ", &fmt_body));
        body.extend(riff_chunk("fact", &[0; 4]));
        body.extend(riff_chunk("data", &vec![0u8; 44359 * 3]));
        body.extend(riff_chunk("LIST", &info));
        let file = riff_chunk("RIFF", &body);
        let got = read_tags(&file, file.len() as i64, "wav").unwrap();
        assert_eq!(
            (got.title.as_str(), got.artist.as_str(), got.album.as_str(), got.duration_ms),
            ("Aerials", "System of a Down", "Toxicity", 3000)
        );
    }

    #[test]
    fn read_wav_without_tags() {
        let mut fmt_body = vec![0u8; 16];
        fmt_body[8..12].copy_from_slice(&1000u32.to_le_bytes());
        let mut body = b"WAVE".to_vec();
        body.extend(riff_chunk("fmt ", &fmt_body));
        body.extend(riff_chunk("data", &[0u8; 2500]));
        let file = riff_chunk("RIFF", &body);
        let got = read_tags(&file, file.len() as i64, "wav").unwrap();
        assert_eq!((got.title.as_str(), got.duration_ms), ("", 2500));
    }

    #[test]
    fn read_flac() {
        let mut b = b"fLaC".to_vec();
        // STREAMINFO: 44100 Hz, 441000 samples (10 s).
        let mut info = vec![0u8; 34];
        let rate = 44100u32;
        info[10] = (rate >> 12) as u8;
        info[11] = (rate >> 4) as u8;
        info[12] = (rate << 4) as u8;
        info[14..18].copy_from_slice(&441000u32.to_be_bytes());
        b.extend([0, 0, 0, 34]);
        b.extend(info);
        let mut vc = 3u32.to_le_bytes().to_vec();
        vc.extend(b"enc");
        let comments = ["TITLE=Numb", "ARTIST=Linkin Park", "ALBUM=Meteora", "TRACKNUMBER=13", "DATE=2003-03-25"];
        vc.extend((comments.len() as u32).to_le_bytes());
        for c in comments {
            vc.extend((c.len() as u32).to_le_bytes());
            vc.extend(c.as_bytes());
        }
        let n = vc.len();
        b.extend([0x80 | 4, (n >> 16) as u8, (n >> 8) as u8, n as u8]);
        b.extend(vc);
        let got = read_tags(&b, b.len() as i64, "flac").unwrap();
        assert_eq!(
            (got.title.as_str(), got.artist.as_str(), got.album.as_str(), got.track, got.year, got.duration_ms),
            ("Numb", "Linkin Park", "Meteora", 13, 2003, 10000)
        );
    }
}

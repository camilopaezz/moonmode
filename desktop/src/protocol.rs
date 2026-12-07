//! GAIA V3 over RFCOMM for Space Travel 2.
//!
//! Port of `ble/Gaia.kt`, `GaiaClassic` in `ble/GaiaRfcomm.kt`, `ble/AncMode.kt`
//! and `ble/BatteryLevels.kt`. See `docs/rfcomm-transport.md` and
//! `docs/feature-discovery.md` for the captures behind these values.
//!
//! A GAIA body is `[vendor 2B][command value 2B][payload]` with
//! `command value = (feature << 9) | (type << 7) | command`. On RFCOMM it is
//! wrapped as `[FF][version][flags][payload length][body][checksum?]`.

use serde::{Deserialize, Serialize};

pub const VENDOR: u16 = 0x001D;

pub const TYPE_COMMAND: u16 = 0;
pub const TYPE_RESPONSE: u16 = 2;
pub const TYPE_ERROR: u16 = 3;

pub const FEATURE_BASIC: u16 = 0;
pub const FEATURE_AUDIO_CURATION: u16 = 8;
pub const FEATURE_BATTERY: u16 = 13;

pub const fn command_value(feature: u16, kind: u16, command: u16) -> u16 {
    (feature << 9) | (kind << 7) | command
}

pub const GET_APP_VERSION: u16 = command_value(FEATURE_BASIC, TYPE_COMMAND, 0x05);
#[allow(dead_code)] // Used by the capture tests; the device alias comes from BlueZ.
pub const GET_VARIANT_NAME: u16 = command_value(FEATURE_BASIC, TYPE_COMMAND, 0x04);
pub const GET_CURRENT_MODE: u16 = command_value(FEATURE_AUDIO_CURATION, TYPE_COMMAND, 3);
pub const SET_MODE: u16 = command_value(FEATURE_AUDIO_CURATION, TYPE_COMMAND, 4);
pub const GET_BATTERY_LEVELS: u16 = command_value(FEATURE_BATTERY, TYPE_COMMAND, 1);

const GET_CURRENT_MODE_RESPONSE: u16 = 0x1103;
const GET_CURRENT_MODE_NOTIFICATION: u16 = 0x1083;
const GET_BATTERY_LEVELS_RESPONSE: u16 = 0x1B01;
const GET_BATTERY_LEVELS_NOTIFICATION: u16 = 0x1A81;

/// The three modes the earbuds report. Wind (SET code 3) has no GET value on
/// firmware 1.6.0, so it is not offered.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Mode {
    Off,
    Anc,
    Transparency,
}

impl Mode {
    /// SET payload byte. A different table from [`Mode::from_get_payload`].
    pub fn set_code(self) -> u8 {
        match self {
            Mode::Off => 1,
            Mode::Anc => 2,
            Mode::Transparency => 4,
        }
    }

    /// GET reply payload byte: 0 Off, 1 ANC, 2 Transparency. Never feed it into SET.
    pub fn from_get_payload(byte: u8) -> Option<Mode> {
        match byte {
            0 => Some(Mode::Off),
            1 => Some(Mode::Anc),
            2 => Some(Mode::Transparency),
            _ => None,
        }
    }

    /// Cycle order Off → ANC → Transparency → Off.
    pub fn next(self) -> Mode {
        match self {
            Mode::Off => Mode::Anc,
            Mode::Anc => Mode::Transparency,
            Mode::Transparency => Mode::Off,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Mode::Off => "Off",
            Mode::Anc => "ANC",
            Mode::Transparency => "Transparency",
        }
    }

    pub fn parse(s: &str) -> Option<Mode> {
        match s.to_ascii_lowercase().as_str() {
            "off" => Some(Mode::Off),
            "anc" | "on" | "nc" => Some(Mode::Anc),
            "transparency" | "tp" | "ambient" | "aware" => Some(Mode::Transparency),
            _ => None,
        }
    }
}

/// A GAIA body without the RFCOMM header.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Packet {
    pub command: u16,
    pub payload: Vec<u8>,
}

impl Packet {
    pub fn new(command: u16, payload: &[u8]) -> Self {
        Packet {
            command,
            payload: payload.to_vec(),
        }
    }

    pub fn parse(body: &[u8]) -> Option<Packet> {
        if body.len() < 4 || u16::from_be_bytes([body[0], body[1]]) != VENDOR {
            return None;
        }
        Some(Packet {
            command: u16::from_be_bytes([body[2], body[3]]),
            payload: body[4..].to_vec(),
        })
    }

    /// The RFCOMM frame: version 1, no flags, one length byte, as the official app sends.
    pub fn to_rfcomm(&self) -> Vec<u8> {
        assert!(
            self.payload.len() <= 0xFF,
            "payload too long for a short GAIA header"
        );
        let mut out = Vec::with_capacity(8 + self.payload.len());
        out.extend_from_slice(&[0xFF, 0x01, 0x00, self.payload.len() as u8]);
        out.extend_from_slice(&VENDOR.to_be_bytes());
        out.extend_from_slice(&self.command.to_be_bytes());
        out.extend_from_slice(&self.payload);
        out
    }

    /// True when `self` is the response or error for request `command`.
    pub fn answers(&self, command: u16) -> bool {
        let kind = (self.command >> 7) & 0b11;
        (kind == TYPE_RESPONSE || kind == TYPE_ERROR)
            && (self.command & !0x0180) == (command & !0x0180)
    }

    pub fn is_error(&self) -> bool {
        (self.command >> 7) & 0b11 == TYPE_ERROR
    }
}

pub fn get_mode() -> Packet {
    Packet::new(GET_CURRENT_MODE, &[])
}

pub fn set_mode(mode: Mode) -> Packet {
    Packet::new(SET_MODE, &[mode.set_code()])
}

/// Asks for the left (1) and right (2) buds.
pub fn get_battery() -> Packet {
    Packet::new(GET_BATTERY_LEVELS, &[1, 2])
}

pub fn decode_mode(p: &Packet) -> Option<Mode> {
    if p.command != GET_CURRENT_MODE_RESPONSE && p.command != GET_CURRENT_MODE_NOTIFICATION {
        return None;
    }
    Mode::from_get_payload(*p.payload.first()?)
}

/// Battery levels as reported. 0 means the bud is in the case or out of range,
/// 255 unknown; both become `None`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Battery {
    pub left: Option<u8>,
    pub right: Option<u8>,
}

/// GAIA V3 battery data is ID/percentage pairs.
pub fn decode_battery(p: &Packet) -> Option<Battery> {
    if p.command != GET_BATTERY_LEVELS_RESPONSE && p.command != GET_BATTERY_LEVELS_NOTIFICATION {
        return None;
    }
    if p.payload.is_empty() || !p.payload.len().is_multiple_of(2) {
        return None;
    }
    let (mut left, mut right) = (None, None);
    let (mut seen_left, mut seen_right) = (false, false);
    for pair in p.payload.as_chunks::<2>().0 {
        let (id, level) = (pair[0], pair[1]);
        if level > 100 && level != 255 {
            return None;
        }
        let shown = (level != 255 && level > 0).then_some(level);
        match id {
            1 if !seen_left => (left, seen_left) = (shown, true),
            2 if !seen_right => (right, seen_right) = (shown, true),
            1 | 2 => return None,
            _ => {}
        }
    }
    (seen_left || seen_right).then_some(Battery { left, right })
}

pub fn decode_ascii(p: &Packet) -> Option<String> {
    let s = String::from_utf8(p.payload.clone()).ok()?;
    let s = s.trim_matches(char::from(0)).trim().to_string();
    (!s.is_empty()).then_some(s)
}

/// Reassembles RFCOMM frames from a byte stream that may split or join them.
#[derive(Default)]
pub struct Reader {
    buf: Vec<u8>,
}

impl Reader {
    const MAX_PACKET: usize = 4 + 2 + 4 + 0xFFFF + 1;

    pub fn feed(&mut self, bytes: &[u8]) -> Vec<Packet> {
        self.buf.extend_from_slice(bytes);
        let mut out = Vec::new();
        let mut i = 0;
        let b = &self.buf;
        while i < b.len() {
            if b[i] != 0xFF {
                i += 1;
                continue;
            }
            if b.len() - i < 4 {
                break;
            }
            let (version, flags) = (b[i + 1], b[i + 2]);
            let extended = version >= 4 && flags & 2 != 0;
            let length_bytes = if extended { 2 } else { 1 };
            if b.len() - i < 3 + length_bytes {
                break;
            }
            let length = if extended {
                u16::from_be_bytes([b[i + 3], b[i + 4]]) as usize
            } else {
                b[i + 3] as usize
            };
            let body_start = i + 3 + length_bytes;
            let total = 3 + length_bytes + 4 + length + usize::from(flags & 1 != 0);
            if total > Self::MAX_PACKET {
                i += 1;
                continue;
            }
            if b.len() - i < total {
                break;
            }
            match Packet::parse(&b[body_start..body_start + 4 + length]) {
                Some(p) => out.push(p),
                None => {
                    // Not a GAIA frame for this vendor: resynchronise on the next byte.
                    i += 1;
                    continue;
                }
            }
            i += total;
        }
        self.buf.drain(..i);
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex(s: &str) -> Vec<u8> {
        s.split_whitespace()
            .map(|b| u8::from_str_radix(b, 16).unwrap())
            .collect()
    }

    // Exchanges from docs/rfcomm-transport.md and the 2026-12-06 Linux probe.
    #[test]
    fn outgoing_frames_match_captures() {
        assert_eq!(get_mode().to_rfcomm(), hex("FF 01 00 00 00 1D 10 03"));
        assert_eq!(
            set_mode(Mode::Anc).to_rfcomm(),
            hex("FF 01 00 01 00 1D 10 04 02")
        );
        assert_eq!(
            set_mode(Mode::Off).to_rfcomm(),
            hex("FF 01 00 01 00 1D 10 04 01")
        );
        assert_eq!(
            set_mode(Mode::Transparency).to_rfcomm(),
            hex("FF 01 00 01 00 1D 10 04 04")
        );
        assert_eq!(
            get_battery().to_rfcomm(),
            hex("FF 01 00 02 00 1D 1A 01 01 02")
        );
        assert_eq!(
            Packet::new(GET_APP_VERSION, &[]).to_rfcomm(),
            hex("FF 01 00 00 00 1D 00 05")
        );
        assert_eq!(
            Packet::new(GET_VARIANT_NAME, &[]).to_rfcomm(),
            hex("FF 01 00 00 00 1D 00 04")
        );
    }

    #[test]
    fn decodes_mode_replies() {
        let mut r = Reader::default();
        let off = r.feed(&hex("FF 04 00 04 00 1D 11 03 00 01 00 00"));
        assert_eq!(off.len(), 1);
        assert!(off[0].answers(GET_CURRENT_MODE));
        assert_eq!(decode_mode(&off[0]), Some(Mode::Off));
        let anc = r.feed(&hex("FF 04 00 04 00 1D 11 03 01 01 00 00"));
        assert_eq!(decode_mode(&anc[0]), Some(Mode::Anc));
        let tp = r.feed(&hex("FF 04 00 04 00 1D 11 03 02 01 00 00"));
        assert_eq!(decode_mode(&tp[0]), Some(Mode::Transparency));
        let unknown = r.feed(&hex("FF 04 00 04 00 1D 11 03 07 01 00 00"));
        assert_eq!(decode_mode(&unknown[0]), None);
    }

    #[test]
    fn decodes_battery() {
        let p = Packet::parse(&hex("00 1D 1B 01 01 64 02 64")).unwrap();
        assert!(p.answers(GET_BATTERY_LEVELS));
        assert_eq!(
            decode_battery(&p),
            Some(Battery {
                left: Some(100),
                right: Some(100)
            })
        );
        // Left bud in the case reports 0.
        let p = Packet::parse(&hex("00 1D 1B 01 01 00 02 5A")).unwrap();
        assert_eq!(
            decode_battery(&p),
            Some(Battery {
                left: None,
                right: Some(90)
            })
        );
        let p = Packet::parse(&hex("00 1D 1B 01 01 FF 02 50")).unwrap();
        assert_eq!(
            decode_battery(&p),
            Some(Battery {
                left: None,
                right: Some(80)
            })
        );
        // Out-of-range level, odd length, duplicate id.
        assert_eq!(
            decode_battery(&Packet::parse(&hex("00 1D 1B 01 01 65")).unwrap()),
            None
        );
        assert_eq!(
            decode_battery(&Packet::parse(&hex("00 1D 1B 01 01")).unwrap()),
            None
        );
        assert_eq!(
            decode_battery(&Packet::parse(&hex("00 1D 1B 01 01 10 01 20")).unwrap()),
            None
        );
    }

    #[test]
    fn decodes_ascii_info() {
        let mut r = Reader::default();
        let p = r.feed(&hex("FF 04 00 05 00 1D 01 05 31 2E 36 2E 30"));
        assert!(p[0].answers(GET_APP_VERSION));
        assert_eq!(decode_ascii(&p[0]).as_deref(), Some("1.6.0"));
        let p = r.feed(&hex(
            "FF 04 00 0E 00 1D 01 04 53 70 61 63 65 20 54 72 61 76 65 6C 20 32",
        ));
        assert_eq!(decode_ascii(&p[0]).as_deref(), Some("Space Travel 2"));
    }

    #[test]
    fn reader_handles_split_joined_and_noisy_streams() {
        let mode = hex("FF 04 00 04 00 1D 11 03 01 01 00 00");
        let battery = hex("FF 04 00 04 00 1D 1B 01 01 50 02 46");
        let mut joined = vec![0x00, 0x12];
        joined.extend(&mode);
        joined.extend(&battery);
        let mut r = Reader::default();
        let mut out = Vec::new();
        for chunk in joined.chunks(3) {
            out.extend(r.feed(chunk));
        }
        assert_eq!(out.len(), 2);
        assert_eq!(decode_mode(&out[0]), Some(Mode::Anc));
        assert_eq!(
            decode_battery(&out[1]),
            Some(Battery {
                left: Some(80),
                right: Some(70)
            })
        );
    }

    #[test]
    fn reader_handles_checksum_and_extended_length() {
        let mut r = Reader::default();
        // flags 1: a trailing checksum byte that is not part of the body.
        let p = r.feed(&hex("FF 04 01 04 00 1D 11 03 02 01 00 00 AA"));
        assert_eq!(decode_mode(&p[0]), Some(Mode::Transparency));
        // flags 2 with version 4: two length bytes.
        let p = r.feed(&hex("FF 04 02 00 04 00 1D 11 03 00 01 00 00"));
        assert_eq!(decode_mode(&p[0]), Some(Mode::Off));
        assert!(r.buf.is_empty());
    }

    #[test]
    fn error_replies_answer_their_request() {
        let err = Packet::parse(&hex("00 1D 11 83 01")).unwrap();
        assert!(err.is_error());
        assert!(err.answers(GET_CURRENT_MODE));
        assert!(!err.answers(GET_BATTERY_LEVELS));
    }

    #[test]
    fn mode_tables_are_distinct() {
        assert_eq!(Mode::from_get_payload(2), Some(Mode::Transparency));
        assert_eq!(Mode::Transparency.set_code(), 4);
        assert_eq!(Mode::Off.next().next().next(), Mode::Off);
        assert_eq!(Mode::parse("TP"), Some(Mode::Transparency));
    }
}

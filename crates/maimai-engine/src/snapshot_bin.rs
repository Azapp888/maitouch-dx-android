//! Compact, allocation-light binary encoding of [`FrameSnapshot`] for the Android JNI
//! `stepInto(…, ByteBuffer)` fast path (see `jni_bridge.rs` and the Kotlin decoder
//! `SnapshotParser.parseFrameBinary`).
//!
//! The JSON contract (`step() -> String`) stays untouched for WASM and for any caller that wants
//! the JSON form. This module only adds a parallel encoding of the exact same values. It never
//! changes judgment / scoring state — it is a pure function of a finished `FrameSnapshot`.
//!
//! # Layout (version 1) — all integers and floats are **little-endian**
//!
//! ```text
//! Header (40 bytes)
//!   u32 magic = 0x4D534E31           ("MSN1" as bytes 31 4E 53 4D little-endian? see MAGIC)
//!   u16 version = 1
//!   u16 reserved
//!   f64 time
//!   f64 duration
//!   u8  finished (0/1), u8 reserved, u16 reserved
//!   u32 active_sensor_mask_lo
//!   u32 active_sensor_mask_hi
//!   u32 active_button_mask
//! Score
//!   f64 achievement, f64 achievement_sub_101, f64 achievement_sub_100,
//!   f64 base_pct, f64 break_bonus_pct
//!   u8 rank_len, [u8; rank_len] utf8
//!   u8 lamp_len, [u8; lamp_len] utf8
//!   u32 combo, u32 max_combo, u32 dx_score, u32 max_dx_score, u32 dx_stars
//!   u64 classic_score, u64 max_classic_score
//!   u32 fast_count, u32 late_count, u32 total_notes, u32 judged_notes
//!   u32 counts[6][5]   // total, tap, hold, slide, touch, brk; each critical,perfect,great,good,miss
//! Notes
//!   u32 count
//!   per note (52 bytes):
//!     u32 id, f64 time,
//!     f32 x, y, progress, tail_progress, hold_ratio, star_angle,
//!         slide_star_u, slide_cleared_u, slide_alpha,
//!     u8 kind (0 Tap, 1 Hold, 2 Slide, 3 Touch, 4 TouchHold),
//!     u8 button,
//!     u8 flags (bit0 is_holding, bit1 is_break, bit2 is_ex, bit3 is_each,
//!                bit4 is_star, bit5 has_fireworks),
//!     u8 reserved
//! Effects
//!   u32 count
//!   per effect (20 bytes):
//!     f32 x, y, age,
//!     u8 judgment (0 CriticalPerfect, 1 PerfectHigh, 2 PerfectLow, 3 GreatHigh,
//!                  4 GreatMid, 5 GreatLow, 6 Good, 7 Miss),
//!     u8 fast_late (0 Exact, 1 Fast, 2 Late),
//!     u8 flags (bit0 is_break, bit1 has_fireworks, bit2 has_button),
//!     u8 button (meaningful when has_button),
//!     u32 break_score
//! Sounds
//!   u32 count
//!   u8 index per sound (0 Answer, 1 Tap, 2 TapGreat, 3 TapGood, 4 Break, 5 Ex,
//!                       6 Touch, 7 Slide, 8 SlideBreak, 9 Firework, 10 Miss)
//! ```
//!
//! `label` is not transmitted: the engine always sets `JudgeEffect::label` from
//! `Judgment::display_label()`, so the Kotlin decoder derives it from the judgment index.

use crate::engine::{FrameSnapshot, JudgeEffect, RenderNote, SoundEvent};
use crate::scoring::CategoryCounts;
use crate::simai::NoteKind;

/// Magic bytes "MSN1" (little-endian u32 0x314E534D).
pub const MAGIC: u32 = 0x314E_534D;
pub const VERSION: u16 = 1;

#[inline]
fn put_u8(out: &mut Vec<u8>, v: u8) {
    out.push(v);
}
#[inline]
fn put_u16(out: &mut Vec<u8>, v: u16) {
    out.extend_from_slice(&v.to_le_bytes());
}
#[inline]
fn put_u32(out: &mut Vec<u8>, v: u32) {
    out.extend_from_slice(&v.to_le_bytes());
}
#[inline]
fn put_u64(out: &mut Vec<u8>, v: u64) {
    out.extend_from_slice(&v.to_le_bytes());
}
#[inline]
fn put_f32(out: &mut Vec<u8>, v: f32) {
    out.extend_from_slice(&v.to_le_bytes());
}
#[inline]
fn put_f64(out: &mut Vec<u8>, v: f64) {
    out.extend_from_slice(&v.to_le_bytes());
}
#[inline]
fn put_str(out: &mut Vec<u8>, s: &str) {
    let bytes = s.as_bytes();
    // rank / clear_lamp are short ASCII strings; clamp defensively so the u8 length can never wrap.
    let len = bytes.len().min(255);
    put_u8(out, len as u8);
    out.extend_from_slice(&bytes[..len]);
}

#[inline]
pub fn note_kind_code(kind: NoteKind) -> u8 {
    match kind {
        NoteKind::Tap => 0,
        NoteKind::Hold => 1,
        NoteKind::Slide => 2,
        NoteKind::Touch => 3,
        NoteKind::TouchHold => 4,
    }
}

#[inline]
pub fn sound_code(sound: SoundEvent) -> u8 {
    match sound {
        SoundEvent::Answer => 0,
        SoundEvent::Tap => 1,
        SoundEvent::TapGreat => 2,
        SoundEvent::TapGood => 3,
        SoundEvent::Break => 4,
        SoundEvent::Ex => 5,
        SoundEvent::Touch => 6,
        SoundEvent::Slide => 7,
        SoundEvent::SlideBreak => 8,
        SoundEvent::Firework => 9,
        SoundEvent::Miss => 10,
    }
}

#[inline]
pub fn judgment_code(j: crate::scoring::Judgment) -> u8 {
    use crate::scoring::Judgment::*;
    match j {
        CriticalPerfect => 0,
        PerfectHigh => 1,
        PerfectLow => 2,
        GreatHigh => 3,
        GreatMid => 4,
        GreatLow => 5,
        Good => 6,
        Miss => 7,
    }
}

#[inline]
pub fn fast_late_code(f: crate::scoring::FastLate) -> u8 {
    use crate::scoring::FastLate::*;
    match f {
        Exact => 0,
        Fast => 1,
        Late => 2,
    }
}

#[inline]
fn put_counts(out: &mut Vec<u8>, c: &CategoryCounts) {
    put_u32(out, c.critical);
    put_u32(out, c.perfect);
    put_u32(out, c.great);
    put_u32(out, c.good);
    put_u32(out, c.miss);
}

#[inline]
fn put_note(out: &mut Vec<u8>, n: &RenderNote) {
    put_u32(out, n.id);
    put_f64(out, n.time);
    put_f32(out, n.x);
    put_f32(out, n.y);
    put_f32(out, n.progress);
    put_f32(out, n.tail_progress);
    put_f32(out, n.hold_ratio);
    put_f32(out, n.star_angle);
    put_f32(out, n.slide_star_u);
    put_f32(out, n.slide_cleared_u);
    put_f32(out, n.slide_alpha);
    let mut flags = 0u8;
    if n.is_holding {
        flags |= 1 << 0;
    }
    if n.is_break {
        flags |= 1 << 1;
    }
    if n.is_ex {
        flags |= 1 << 2;
    }
    if n.is_each {
        flags |= 1 << 3;
    }
    if n.is_star {
        flags |= 1 << 4;
    }
    if n.has_fireworks {
        flags |= 1 << 5;
    }
    put_u8(out, note_kind_code(n.kind));
    put_u8(out, n.button);
    put_u8(out, flags);
    put_u8(out, 0);
}

#[inline]
fn put_effect(out: &mut Vec<u8>, e: &JudgeEffect) {
    put_f32(out, e.x);
    put_f32(out, e.y);
    put_f32(out, e.age);
    put_u8(out, judgment_code(e.judgment));
    put_u8(out, fast_late_code(e.fast_late));
    let mut flags = 0u8;
    if e.is_break {
        flags |= 1 << 0;
    }
    if e.has_fireworks {
        flags |= 1 << 1;
    }
    if e.button.is_some() {
        flags |= 1 << 2;
    }
    put_u8(out, flags);
    put_u8(out, e.button.unwrap_or(0));
    put_u32(out, e.break_score);
}

/// Upper bound on the encoded size of any `FrameSnapshot` produced for a chart with
/// `note_count` notes. `stepInto` checks the destination buffer against this before stepping, so
/// a too-small buffer can be reported (and grown by the caller) without consuming a frame.
#[inline]
pub fn max_encoded_bytes(note_count: usize) -> usize {
    // header + score block + per-collection counts + slack for long rank/lamp strings.
    512 + note_count.saturating_mul(96) + (note_count / 8) + 64
}

/// Encodes `snap` into `out` (cleared first) and returns the number of bytes written.
///
/// The writer never changes engine state; it is safe to call on any snapshot.
pub fn encode(snap: &FrameSnapshot, out: &mut Vec<u8>) -> usize {
    out.clear();
    out.reserve(320 + snap.notes.len() * 52 + snap.effects.len() * 20 + snap.sounds.len());

    // ---- Header ----
    put_u32(out, MAGIC);
    put_u16(out, VERSION);
    put_u16(out, 0);
    put_f64(out, snap.time);
    put_f64(out, snap.duration);
    put_u8(out, if snap.finished { 1 } else { 0 });
    put_u8(out, 0);
    put_u16(out, 0);
    put_u32(out, snap.active_sensor_mask_lo);
    put_u32(out, snap.active_sensor_mask_hi);
    put_u32(out, snap.active_button_mask as u32);

    // ---- Score ----
    let s = &snap.score;
    put_f64(out, s.achievement);
    put_f64(out, s.achievement_sub_101);
    put_f64(out, s.achievement_sub_100);
    put_f64(out, s.base_pct);
    put_f64(out, s.break_bonus_pct);
    put_str(out, &s.rank);
    put_str(out, &s.clear_lamp);
    put_u32(out, s.combo);
    put_u32(out, s.max_combo);
    put_u32(out, s.dx_score);
    put_u32(out, s.max_dx_score);
    put_u32(out, s.dx_stars as u32);
    put_u64(out, s.classic_score);
    put_u64(out, s.max_classic_score);
    put_u32(out, s.fast_count);
    put_u32(out, s.late_count);
    put_u32(out, s.total_notes);
    put_u32(out, s.judged_notes);
    put_counts(out, &s.total);
    put_counts(out, &s.tap);
    put_counts(out, &s.hold);
    put_counts(out, &s.slide);
    put_counts(out, &s.touch);
    put_counts(out, &s.brk);

    // ---- Notes ----
    put_u32(out, snap.notes.len() as u32);
    for n in &snap.notes {
        put_note(out, n);
    }

    // ---- Effects ----
    put_u32(out, snap.effects.len() as u32);
    for e in &snap.effects {
        put_effect(out, e);
    }

    // ---- Sounds ----
    put_u32(out, snap.sounds.len() as u32);
    for snd in &snap.sounds {
        put_u8(out, sound_code(*snd));
    }

    out.len()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::engine::{EngineSettings, GameEngine};

    fn sample_chart() -> GameEngine {
        // Minimal chart with a Tap, a Hold and a Slide; same maidata grammar the engine tests use.
        let maidata = "&title=BinTest\n&artist=unit\n&wholebpm=120\n&first=0\n&inote_5=(120){8}1,1h[2:1],1-2[8:1]/\n";
        let mut engine = GameEngine::new();
        engine.load_maidata(maidata, 5).unwrap();
        engine
            .update_settings(EngineSettings {
                auto_play: true,
                ..EngineSettings::default()
            })
            .unwrap();
        engine
    }

    #[test]
    fn binary_frame_header_score_and_arrays_match_layout() {
        let mut engine = sample_chart();
        // Step through the beginning of the chart so notes/effects/sounds are populated.
        let mut snap = engine.step(0.0, 1.0 / 60.0, &[], 0);
        for i in 1..400 {
            snap = engine.step(i as f64 / 60.0, 1.0 / 60.0, &[], 0);
            if !snap.sounds.is_empty() && !snap.notes.is_empty() && !snap.effects.is_empty() {
                break;
            }
        }
        assert!(snap.notes.len() > 0, "expected visible notes");
        let mut out = Vec::new();
        let len = encode(&snap, &mut out);
        assert_eq!(len, out.len());
        assert!(len <= max_encoded_bytes(engine.chart.notes.len()));

        // Parse back the fixed header + score prefix and the collection counts/offsets.
        let mut p = 0usize;
        let rd_u8 = |p: &mut usize| {
            let v = out[*p];
            *p += 1;
            v
        };
        let rd_u16 = |p: &mut usize| {
            let v = u16::from_le_bytes([out[*p], out[*p + 1]]);
            *p += 2;
            v
        };
        let rd_u32 = |p: &mut usize| {
            let v = u32::from_le_bytes(out[*p..*p + 4].try_into().unwrap());
            *p += 4;
            v
        };
        let rd_u64 = |p: &mut usize| {
            let v = u64::from_le_bytes(out[*p..*p + 8].try_into().unwrap());
            *p += 8;
            v
        };
        let rd_f32 = |p: &mut usize| {
            let v = f32::from_le_bytes(out[*p..*p + 4].try_into().unwrap());
            *p += 4;
            v
        };
        let rd_f64 = |p: &mut usize| {
            let v = f64::from_le_bytes(out[*p..*p + 8].try_into().unwrap());
            *p += 8;
            v
        };
        let rd_str = |p: &mut usize| {
            let n = out[*p] as usize;
            *p += 1;
            let s = String::from_utf8(out[*p..*p + n].to_vec()).unwrap();
            *p += n;
            s
        };

        assert_eq!(rd_u32(&mut p), MAGIC);
        assert_eq!(rd_u16(&mut p), VERSION);
        assert_eq!(rd_u16(&mut p), 0);
        assert_eq!(rd_f64(&mut p), snap.time);
        assert_eq!(rd_f64(&mut p), snap.duration);
        assert_eq!(rd_u8(&mut p), if snap.finished { 1 } else { 0 });
        let _ = rd_u8(&mut p);
        let _ = rd_u16(&mut p);
        assert_eq!(rd_u32(&mut p), snap.active_sensor_mask_lo);
        assert_eq!(rd_u32(&mut p), snap.active_sensor_mask_hi);
        assert_eq!(rd_u32(&mut p), snap.active_button_mask as u32);
        assert_eq!(p, 40);

        let sc = &snap.score;
        assert_eq!(rd_f64(&mut p), sc.achievement);
        assert_eq!(rd_f64(&mut p), sc.achievement_sub_101);
        assert_eq!(rd_f64(&mut p), sc.achievement_sub_100);
        assert_eq!(rd_f64(&mut p), sc.base_pct);
        assert_eq!(rd_f64(&mut p), sc.break_bonus_pct);
        assert_eq!(rd_str(&mut p), sc.rank);
        assert_eq!(rd_str(&mut p), sc.clear_lamp);
        assert_eq!(rd_u32(&mut p), sc.combo);
        assert_eq!(rd_u32(&mut p), sc.max_combo);
        assert_eq!(rd_u32(&mut p), sc.dx_score);
        assert_eq!(rd_u32(&mut p), sc.max_dx_score);
        assert_eq!(rd_u32(&mut p), sc.dx_stars as u32);
        assert_eq!(rd_u64(&mut p), sc.classic_score);
        assert_eq!(rd_u64(&mut p), sc.max_classic_score);
        assert_eq!(rd_u32(&mut p), sc.fast_count);
        assert_eq!(rd_u32(&mut p), sc.late_count);
        assert_eq!(rd_u32(&mut p), sc.total_notes);
        assert_eq!(rd_u32(&mut p), sc.judged_notes);
        for c in [&sc.total, &sc.tap, &sc.hold, &sc.slide, &sc.touch, &sc.brk] {
            assert_eq!(rd_u32(&mut p), c.critical);
            assert_eq!(rd_u32(&mut p), c.perfect);
            assert_eq!(rd_u32(&mut p), c.great);
            assert_eq!(rd_u32(&mut p), c.good);
            assert_eq!(rd_u32(&mut p), c.miss);
        }

        // Notes
        let note_count = rd_u32(&mut p);
        assert_eq!(note_count as usize, snap.notes.len());
        for n in &snap.notes {
            let id = rd_u32(&mut p);
            let time = rd_f64(&mut p);
            let x = rd_f32(&mut p);
            let y = rd_f32(&mut p);
            let progress = rd_f32(&mut p);
            let tail_progress = rd_f32(&mut p);
            let hold_ratio = rd_f32(&mut p);
            let star_angle = rd_f32(&mut p);
            let slide_star_u = rd_f32(&mut p);
            let slide_cleared_u = rd_f32(&mut p);
            let slide_alpha = rd_f32(&mut p);
            let kind = rd_u8(&mut p);
            let button = rd_u8(&mut p);
            let flags = rd_u8(&mut p);
            assert_eq!(rd_u8(&mut p), 0);
            assert_eq!(id, n.id);
            assert_eq!(time, n.time);
            assert_eq!(x, n.x);
            assert_eq!(y, n.y);
            assert_eq!(progress, n.progress);
            assert_eq!(tail_progress, n.tail_progress);
            assert_eq!(hold_ratio, n.hold_ratio);
            assert_eq!(star_angle, n.star_angle);
            assert_eq!(slide_star_u, n.slide_star_u);
            assert_eq!(slide_cleared_u, n.slide_cleared_u);
            assert_eq!(slide_alpha, n.slide_alpha);
            assert_eq!(kind, note_kind_code(n.kind));
            assert_eq!(button, n.button);
            assert_eq!(flags & 1 != 0, n.is_holding);
            assert_eq!(flags & 2 != 0, n.is_break);
            assert_eq!(flags & 4 != 0, n.is_ex);
            assert_eq!(flags & 8 != 0, n.is_each);
            assert_eq!(flags & 16 != 0, n.is_star);
            assert_eq!(flags & 32 != 0, n.has_fireworks);
        }

        // Effects
        let eff_count = rd_u32(&mut p);
        assert_eq!(eff_count as usize, snap.effects.len());
        for e in &snap.effects {
            assert_eq!(rd_f32(&mut p), e.x);
            assert_eq!(rd_f32(&mut p), e.y);
            assert_eq!(rd_f32(&mut p), e.age);
            assert_eq!(rd_u8(&mut p), judgment_code(e.judgment));
            assert_eq!(rd_u8(&mut p), fast_late_code(e.fast_late));
            let flags = rd_u8(&mut p);
            let button = rd_u8(&mut p);
            assert_eq!(flags & 1 != 0, e.is_break);
            assert_eq!(flags & 2 != 0, e.has_fireworks);
            assert_eq!(flags & 4 != 0, e.button.is_some());
            assert_eq!(button, e.button.unwrap_or(0));
            assert_eq!(rd_u32(&mut p), e.break_score);
            assert_eq!(e.label, e.judgment.display_label());
        }

        // Sounds
        let snd_count = rd_u32(&mut p);
        assert_eq!(snd_count as usize, snap.sounds.len());
        for s in &snap.sounds {
            assert_eq!(rd_u8(&mut p), sound_code(*s));
        }
        assert_eq!(p, len, "encoder and documented layout must agree exactly");
    }
}

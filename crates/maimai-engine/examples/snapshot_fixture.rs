//! Emits a deterministic binary FrameSnapshot fixture (hex) + its key field values, used by the
//! Kotlin unit test `SnapshotParserBinaryTest` to verify that `SnapshotParser.parseFrameBinary`
//! decodes exactly what the Rust encoder (`snapshot_bin::encode`) writes.
//!
//! Usage: cargo run --release --example snapshot_fixture -- <maidata.txt> [diffSlot]

use maimai_engine::engine::{EngineSettings, GameEngine};
use maimai_engine::snapshot_bin;

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let path = args.get(1).expect("usage: snapshot_fixture <maidata.txt> [slot]");
    let slot: u8 = args.get(2).and_then(|s| s.parse().ok()).unwrap_or(5);
    let text = std::fs::read_to_string(path).expect("read maidata");

    let mut engine = GameEngine::new();
    let _ = engine.load_maidata(&text, slot).expect("load maidata");
    engine
        .update_settings(EngineSettings {
            auto_play: true,
            ..EngineSettings::default()
        })
        .expect("settings");
    let duration = engine.chart.duration;

    // Find the first frame with visible notes, live effects and emitted sounds all at once.
    let dt = 1.0 / 60.0;
    let mut t = 0.0;
    let mut snap = engine.step(0.0, dt, &[], 0);
    let mut frames = 0;
    while t < duration {
        snap = engine.step(t, dt, &[], 0);
        frames += 1;
        if !snap.notes.is_empty() && !snap.effects.is_empty() && !snap.sounds.is_empty() {
            break;
        }
        t += dt;
    }
    let mut out = Vec::new();
    let len = snapshot_bin::encode(&snap, &mut out);
    println!("frames={frames} t={t:.6} bytes={len}");
    let hex: String = out.iter().map(|b| format!("{b:02x}")).collect();
    println!("hex={hex}");

    // Expected values for the Kotlin test (taken straight from the snapshot the encoder saw).
    let n = &snap.notes[0];
    let e = &snap.effects[0];
    println!("time={:.10}", snap.time);
    println!("duration={:.10}", snap.duration);
    println!("finished={}", snap.finished);
    println!("sensor_lo={} sensor_hi={} button_mask={}", snap.active_sensor_mask_lo, snap.active_sensor_mask_hi, snap.active_button_mask);
    let s = &snap.score;
    println!("achievement={:.10}", s.achievement);
    println!("ach_sub101={:.10} ach_sub100={:.10} base={:.10} bonus={:.10}", s.achievement_sub_101, s.achievement_sub_100, s.base_pct, s.break_bonus_pct);
    println!("rank={} lamp={}", s.rank, s.clear_lamp);
    println!("combo={} max_combo={} dx={} max_dx={} stars={}", s.combo, s.max_combo, s.dx_score, s.max_dx_score, s.dx_stars);
    println!("classic={} max_classic={} fast={} late={} total_notes={} judged={}", s.classic_score, s.max_classic_score, s.fast_count, s.late_count, s.total_notes, s.judged_notes);
    println!("total_counts={} {} {} {} {}", s.total.critical, s.total.perfect, s.total.great, s.total.good, s.total.miss);
    println!("tap_counts={} {} {} {} {}", s.tap.critical, s.tap.perfect, s.tap.great, s.tap.good, s.tap.miss);
    println!("note_count={} effect_count={} sound_count={}", snap.notes.len(), snap.effects.len(), snap.sounds.len());
    println!(
        "note0=id:{} kind:{:?} time:{:.10} button:{} x:{:.6} y:{:.6} progress:{:.6} tail:{:.6} hold_ratio:{:.6} holding:{} break:{} ex:{} each:{} star:{} fireworks:{} star_angle:{:.6} star_u:{:.6} cleared_u:{:.6} alpha:{:.6}",
        n.id, n.kind, n.time, n.button, n.x, n.y, n.progress, n.tail_progress, n.hold_ratio,
        n.is_holding, n.is_break, n.is_ex, n.is_each, n.is_star, n.has_fireworks, n.star_angle,
        n.slide_star_u, n.slide_cleared_u, n.slide_alpha
    );
    println!(
        "effect0=x:{:.6} y:{:.6} age:{:.6} judgment:{:?} fast_late:{:?} break:{} score:{} button:{:?} fireworks:{} label:{}",
        e.x, e.y, e.age, e.judgment, e.fast_late, e.is_break, e.break_score, e.button, e.has_fireworks, e.label
    );
    let sounds: Vec<String> = snap.sounds.iter().map(|s| format!("{s:?}")).collect();
    println!("sounds={}", sounds.join(","));
    for (i, n) in snap.notes.iter().enumerate().skip(1) {
        println!(
            "note{i}=id:{} kind:{:?} time:{:.10} button:{} x:{:.6} y:{:.6} progress:{:.6} tail:{:.6} hold_ratio:{:.6} holding:{} break:{} ex:{} each:{} star:{} fireworks:{}",
            n.id, n.kind, n.time, n.button, n.x, n.y, n.progress, n.tail_progress, n.hold_ratio,
            n.is_holding, n.is_break, n.is_ex, n.is_each, n.is_star, n.has_fireworks
        );
    }
}

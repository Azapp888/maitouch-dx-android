//! Differential regression check for `GameEngine::step`: hashes the JSON FrameSnapshot of every
//! frame across a full-song run (autoplay or deterministic pseudo-random manual input) so a
//! hot-path optimization can be proven snapshot-identical against a baseline run.
//!
//! Usage: cargo run --release --example trace_hash -- <maidata.txt> [slot] [auto|manual]

use maimai_engine::engine::{EngineSettings, GameEngine};

fn fnv1a(state: &mut u64, bytes: &[u8]) {
    for b in bytes {
        *state ^= *b as u64;
        *state = state.wrapping_mul(0x100_0000_01b3);
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let path = args.get(1).expect("usage: trace_hash <maidata.txt> [slot] [auto|manual]");
    let slot: u8 = args.get(2).and_then(|s| s.parse().ok()).unwrap_or(5);
    let manual = args.get(3).map(|s| s == "manual").unwrap_or(false);
    let text = std::fs::read_to_string(path).expect("read maidata");

    let mut engine = GameEngine::new();
    let _ = engine.load_maidata(&text, slot).expect("load maidata");
    engine
        .update_settings(EngineSettings {
            auto_play: !manual,
            ..EngineSettings::default()
        })
        .expect("settings");
    let duration = engine.chart.duration;
    let dt = 1.0 / 60.0;

    let mut rng: u64 = 0x9E37_79B9_7F4A_7C15;
    let mut next_f = || {
        rng ^= rng << 13;
        rng ^= rng >> 7;
        rng ^= rng << 17;
        (rng as f64 / u64::MAX as f64) as f32
    };

    let mut chain: u64 = 0xcbf2_9ce4_8422_2325;
    let mut frames = 0usize;
    let mut t = 0.0;
    let mut played = 0.0;
    let mut last_time = 0.0;
    let mut judged = 0;
    while t < duration + 2.0 {
        let mut touch: Vec<f32> = Vec::new();
        let mask: u8;
        if manual {
            // Two deterministic moving fingers + a changing button mask.
            touch.push(next_f());
            touch.push(next_f());
            if t >= played {
                // Re-press at a fresh location every 0.15 s.
                played = t + 0.15;
                touch.clear();
                touch.push(next_f());
                touch.push(next_f());
                touch.push(next_f());
                touch.push(next_f());
            }
            mask = ((t * 7.0) as u8) & 0x3F;
        } else {
            mask = 0;
        }
        let snap = engine.step(t, dt, &touch, mask);
        let json = serde_json::to_string(&snap).unwrap();
        fnv1a(&mut chain, json.as_bytes());
        fnv1a(&mut chain, b"\n");
        last_time = snap.time;
        judged = snap.score.judged_notes;
        frames += 1;
        t += dt;
    }
    println!(
        "chart={path} slot={slot} mode={} frames={frames} chain={chain:016x} final_time={last_time:.4} judged={judged}",
        if manual { "manual" } else { "auto" },
    );
}

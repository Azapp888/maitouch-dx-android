//! Host-side per-frame cost benchmark for the engine step + FrameSnapshot serialization.
//!
//! Usage: cargo run --release --example perf_bench -- <maidata.txt> [diffSlot] [mode]
//!   diffSlot: 2..6 (default 5 = MASTER), mode: auto | manual (default auto)
//!
//! Prints averaged / percentile timings for `GameEngine::step` and `serde_json::to_string`.

use maimai_engine::engine::{EngineSettings, GameEngine};
use std::time::Instant;

fn percentile(sorted: &[u64], p: f64) -> u64 {
    if sorted.is_empty() {
        return 0;
    }
    let idx = ((sorted.len() as f64 - 1.0) * p).round() as usize;
    sorted[idx]
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let path = args.get(1).expect("usage: perf_bench <maidata.txt> [slot] [auto|manual]");
    let slot: u8 = args.get(2).and_then(|s| s.parse().ok()).unwrap_or(5);
    let manual = args.get(3).map(|s| s == "manual").unwrap_or(false);
    let text = std::fs::read_to_string(path).expect("read maidata");

    let mut engine = GameEngine::new();
    let _song = engine.load_maidata(&text, slot).expect("load maidata");
    engine
        .update_settings(EngineSettings {
            auto_play: !manual,
            ..EngineSettings::default()
        })
        .expect("settings");
    let duration = engine.chart.duration;
    let total_notes = engine.chart.notes.len();
    let dt = 1.0 / 60.0;

    // Warm up
    for _ in 0..60 {
        let snap = engine.step(0.0, dt, &[], 0);
        let _ = serde_json::to_string(&snap).unwrap();
    }
    engine.seek(0.0);

    let mut step_ns: Vec<u64> = Vec::new();
    let mut ser_ns: Vec<u64> = Vec::new();
    let mut bin_ns: Vec<u64> = Vec::new();
    let mut json_bytes: Vec<usize> = Vec::new();
    let mut bin_bytes: Vec<usize> = Vec::new();
    let mut bin_buf: Vec<u8> = Vec::new();
    let mut notes_max = 0usize;
    let mut t = 0.0;
    let mut frames = 0usize;
    // Deterministic pseudo-random touches for the manual mode (2 fingers).
    let mut rng: u64 = 0x9E3779B97F4A7C15;
    let mut next_f = || {
        rng ^= rng << 13;
        rng ^= rng >> 7;
        rng ^= rng << 17;
        (rng as f64 / u64::MAX as f64) as f32
    };
    while t < duration + 2.0 {
        let mut touch: Vec<f32> = Vec::new();
        let mask: u8;
        if manual {
            touch.push(next_f());
            touch.push(next_f());
            mask = (next_f() * 255.0) as u8 & 0x0F;
        } else {
            mask = 0;
        }
        let t0 = Instant::now();
        let snap = engine.step(t, dt, &touch, mask);
        let t1 = Instant::now();
        let json = serde_json::to_string(&snap).unwrap();
        let t2 = Instant::now();
        let bin_len = maimai_engine::snapshot_bin::encode(&snap, &mut bin_buf);
        let t3 = Instant::now();
        step_ns.push((t1 - t0).as_nanos() as u64);
        ser_ns.push((t2 - t1).as_nanos() as u64);
        bin_ns.push((t3 - t2).as_nanos() as u64);
        json_bytes.push(json.len());
        bin_bytes.push(bin_len);
        notes_max = notes_max.max(snap.notes.len());
        frames += 1;
        t += dt;
    }

    let avg = |v: &[u64]| v.iter().sum::<u64>() as f64 / v.len().max(1) as f64;
    let mut s_sorted = step_ns.clone();
    s_sorted.sort_unstable();
    let mut j_sorted = ser_ns.clone();
    j_sorted.sort_unstable();
    let mut b_sorted = bin_ns.clone();
    b_sorted.sort_unstable();
    let avg_bytes = json_bytes.iter().sum::<usize>() as f64 / json_bytes.len().max(1) as f64;
    let avg_bin_bytes = bin_bytes.iter().sum::<usize>() as f64 / bin_bytes.len().max(1) as f64;
    let max_bytes = *json_bytes.iter().max().unwrap_or(&0);
    let max_bin_bytes = *bin_bytes.iter().max().unwrap_or(&0);
    println!("chart={path} slot={slot} notes={total_notes} duration={duration:.2}s frames={frames}");
    println!(
        "step    : avg={:.3}ms p50={:.3} p95={:.3} p99={:.3} max={:.3}",
        avg(&step_ns) / 1e6,
        percentile(&s_sorted, 0.5) as f64 / 1e6,
        percentile(&s_sorted, 0.95) as f64 / 1e6,
        percentile(&s_sorted, 0.99) as f64 / 1e6,
        s_sorted.last().copied().unwrap_or(0) as f64 / 1e6
    );
    println!(
        "json    : avg={:.3}ms p50={:.3} p95={:.3} p99={:.3} max={:.3}",
        avg(&ser_ns) / 1e6,
        percentile(&j_sorted, 0.5) as f64 / 1e6,
        percentile(&j_sorted, 0.95) as f64 / 1e6,
        percentile(&j_sorted, 0.99) as f64 / 1e6,
        j_sorted.last().copied().unwrap_or(0) as f64 / 1e6
    );
    println!(
        "binary  : avg={:.3}ms p50={:.3} p95={:.3} p99={:.3} max={:.3}",
        avg(&bin_ns) / 1e6,
        percentile(&b_sorted, 0.5) as f64 / 1e6,
        percentile(&b_sorted, 0.95) as f64 / 1e6,
        percentile(&b_sorted, 0.99) as f64 / 1e6,
        b_sorted.last().copied().unwrap_or(0) as f64 / 1e6
    );
    println!(
        "total   : json avg={:.3}ms  binary avg={:.3}ms  jsonBytes avg={:.0} max={}  binBytes avg={:.0} max={}  visible_notes_max={}",
        (avg(&step_ns) + avg(&ser_ns)) / 1e6,
        (avg(&step_ns) + avg(&bin_ns)) / 1e6,
        avg_bytes,
        max_bytes,
        avg_bin_bytes,
        max_bin_bytes,
        notes_max
    );
}

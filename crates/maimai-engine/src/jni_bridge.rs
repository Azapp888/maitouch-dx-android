//! Android JNI bridge for the MaiTouch DX engine.
//!
//! Mirrors the existing wasm-bindgen API 1:1 (same method names, same arguments, same JSON
//! payloads) so the Kotlin `com.maitouch.dx.engine.EngineBridge` can drop straight into the
//! renderer/audio pipeline that used to consume `WasmMaiEngine`:
//!
//! | Kotlin (`EngineBridge`)                 | JNI export                                                | Returns                |
//! |-----------------------------------------|-----------------------------------------------------------|------------------------|
//! | `loadMaidata(String, int)`              | `Java_com_maitouch_dx_engine_EngineBridge_loadMaidata`    | SimaiSong JSON         |
//! | `selectDifficulty(int)`                 | `Java_com_maitouch_dx_engine_EngineBridge_selectDifficulty` | ChartInfo JSON       |
//! | `getChartInfo()`                        | `Java_com_maitouch_dx_engine_EngineBridge_getChartInfo`   | ChartInfo JSON         |
//! | `getSlidePaths()`                       | `Java_com_maitouch_dx_engine_EngineBridge_getSlidePaths`  | SlidePathExport[] JSON |
//! | `updateSettings(String)`                | `Java_com_maitouch_dx_engine_EngineBridge_updateSettings` | void                   |
//! | `seek(double)`                          | `Java_com_maitouch_dx_engine_EngineBridge_seek`           | void                   |
//! | `step(double, double, float[], int)`    | `Java_com_maitouch_dx_engine_EngineBridge_step`           | FrameSnapshot JSON     |
//! | `stepInto(double, double, float[], int, ByteBuffer)` | `..._stepInto`                               | bytes written (>0), 0 if the direct buffer is too small (reported as `-needed`), see below |
//! | `getPerfStats()`                        | `Java_com_maitouch_dx_engine_EngineBridge_getPerfStats`   | counters JSON (resets) |
//! | `static getSensorLayout()`              | `Java_com_maitouch_dx_engine_EngineBridge_getSensorLayout`| SensorMeta[] JSON      |
//! | `release()`                             | `Java_com_maitouch_dx_engine_EngineBridge_release`        | void (resets engine)   |
//!
//! `stepInto` writes the compact binary FrameSnapshot layout (see `snapshot_bin.rs`) straight into
//! a caller-provided direct `ByteBuffer` — no JVM String, no JSON, no parse tree. If the buffer is
//! smaller than the worst-case snapshot size for the loaded chart, the engine is **not** stepped
//! and `-needed_bytes` is returned so the caller can grow the buffer and call again without
//! consuming a frame.
//!
//! The engine lives in a process-wide `OnceLock<Mutex<GameEngine>>` singleton. Every export is
//! wrapped in `catch_unwind` so a panic can never unwind across the FFI boundary; errors are
//! reported to Kotlin as `java.lang.RuntimeException` with the engine's message, and a `null`
//! `jstring` is returned for string-valued calls.

#![allow(non_snake_case)]

use crate::engine::{EngineSettings, GameEngine};
use crate::snapshot_bin;
use jni::objects::{JByteBuffer, JClass, JFloatArray, JObject, JString};
use jni::sys::{jdouble, jfloat, jint, jstring};
use jni::JNIEnv;
use std::cell::RefCell;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::time::Instant;

/// Process-wide engine singleton (one song loaded at a time, same as the web `WasmMaiEngine`).
static ENGINE: OnceLock<Mutex<GameEngine>> = OnceLock::new();

fn engine_slot() -> &'static Mutex<GameEngine> {
    ENGINE.get_or_init(|| Mutex::new(GameEngine::new()))
}

/// Locks the singleton. A poisoned mutex is recovered via `into_inner()` so one bad frame can
/// never permanently brick the engine for the rest of the process lifetime.
fn lock_engine() -> MutexGuard<'static, GameEngine> {
    engine_slot()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

// ---------------------------------------------------------------------------
// Per-frame profiling counters (read + reset through `getPerfStats`).
// All fields use relaxed atomics: they are statistics only, never synchronization.
// ---------------------------------------------------------------------------
mod perf {
    use super::AtomicU64;
    use std::sync::atomic::Ordering::Relaxed;

    pub static CALLS: AtomicU64 = AtomicU64::new(0);
    pub static BINARY_CALLS: AtomicU64 = AtomicU64::new(0);
    /// ns spent copying the touch array out of the JVM heap.
    pub static INPUT_NS: AtomicU64 = AtomicU64::new(0);
    pub static INPUT_MAX_NS: AtomicU64 = AtomicU64::new(0);
    /// ns spent inside `GameEngine::step` (lock + simulation + snapshot build).
    pub static STEP_NS: AtomicU64 = AtomicU64::new(0);
    pub static STEP_MAX_NS: AtomicU64 = AtomicU64::new(0);
    /// ns spent serializing (`serde_json` / binary encode + copy into the ByteBuffer).
    pub static ENCODE_NS: AtomicU64 = AtomicU64::new(0);
    pub static ENCODE_MAX_NS: AtomicU64 = AtomicU64::new(0);
    /// Encoded snapshot size in bytes (JSON bytes for `step`, binary bytes for `stepInto`).
    pub static BYTES_TOTAL: AtomicU64 = AtomicU64::new(0);
    pub static BYTES_MAX: AtomicU64 = AtomicU64::new(0);

    #[inline]
    pub fn add_max(slot: &AtomicU64, v: u64) {
        // fetch_max is a single atomic instruction on every supported target.
        slot.fetch_max(v, Relaxed);
    }

    pub fn snapshot_and_reset() -> String {
        let calls = CALLS.swap(0, Relaxed);
        let binary = BINARY_CALLS.swap(0, Relaxed);
        let input = INPUT_NS.swap(0, Relaxed);
        let input_max = INPUT_MAX_NS.swap(0, Relaxed);
        let step = STEP_NS.swap(0, Relaxed);
        let step_max = STEP_MAX_NS.swap(0, Relaxed);
        let enc = ENCODE_NS.swap(0, Relaxed);
        let enc_max = ENCODE_MAX_NS.swap(0, Relaxed);
        let bytes_total = BYTES_TOTAL.swap(0, Relaxed);
        let bytes_max = BYTES_MAX.swap(0, Relaxed);
        let d = calls.max(1) as f64;
        format!(
            "{{\"calls\":{},\"binary_calls\":{},\"input_avg_ms\":{:.4},\"input_max_ms\":{:.4},\"step_avg_ms\":{:.4},\"step_max_ms\":{:.4},\"encode_avg_ms\":{:.4},\"encode_max_ms\":{:.4},\"bytes_avg\":{:.1},\"bytes_max\":{},\"step_avg_us\":{:.1},\"encode_avg_us\":{:.1}}}",
            calls,
            binary,
            input as f64 / d / 1e6,
            input_max as f64 / 1e6,
            step as f64 / d / 1e6,
            step_max as f64 / 1e6,
            enc as f64 / d / 1e6,
            enc_max as f64 / 1e6,
            bytes_total as f64 / d,
            bytes_max,
            step as f64 / d / 1e3,
            enc as f64 / d / 1e3,
        )
    }
}

thread_local! {
    // Reusable buffer for the flat `[x0, y0, ...]` touch coordinates copied from the JVM array,
    // so a steady-state frame allocates nothing for input.
    static TOUCH_SCRATCH: RefCell<Vec<jfloat>> = const { RefCell::new(Vec::new()) };
    // Reusable scratch for binary encoding before the memcpy into the direct ByteBuffer.
    static BIN_SCRATCH: RefCell<Vec<u8>> = const { RefCell::new(Vec::new()) };
}

/// Copies a Java `String` into a Rust `String`.
fn read_java_string<'local>(env: &mut JNIEnv<'local>, s: &JString<'local>) -> Result<String, String> {
    let java_str = env
        .get_string(s)
        .map_err(|e| format!("maimai-engine: failed to read Java String: {e}"))?;
    Ok(java_str.into())
}

/// Runs `f` with panic protection; converts `Ok(json)` to a Java `String`, and on error throws
/// `java.lang.RuntimeException` and returns `null`.
fn with_env_string<'local, F>(env: &mut JNIEnv<'local>, f: F) -> jstring
where
    F: FnOnce(&mut JNIEnv<'local>) -> Result<String, String>,
{
    let outcome: Result<Result<String, String>, ()> =
        catch_unwind(AssertUnwindSafe(|| f(&mut *env))).map_err(|_| ());

    match outcome {
        Ok(Ok(json)) => match env.new_string(&json) {
            Ok(js) => js.into_raw(),
            Err(e) => {
                let _ = env.throw_new(
                    "java/lang/RuntimeException",
                    format!("maimai-engine: failed to create Java String: {e}"),
                );
                std::ptr::null_mut()
            }
        },
        Ok(Err(msg)) => {
            let _ = env.throw_new("java/lang/RuntimeException", msg);
            std::ptr::null_mut()
        }
        Err(()) => {
            let _ = env.throw_new(
                "java/lang/RuntimeException",
                "maimai-engine: native panic in JNI call",
            );
            std::ptr::null_mut()
        }
    }
}

/// Runs `f` with panic protection; throws `java.lang.RuntimeException` on error or panic.
fn with_env_unit<'local, F>(env: &mut JNIEnv<'local>, f: F)
where
    F: FnOnce(&mut JNIEnv<'local>) -> Result<(), String>,
{
    let outcome: Result<Result<(), String>, ()> =
        catch_unwind(AssertUnwindSafe(|| f(&mut *env))).map_err(|_| ());

    let error = match outcome {
        Ok(Ok(())) => None,
        Ok(Err(msg)) => Some(msg),
        Err(()) => Some("maimai-engine: native panic in JNI call".to_string()),
    };
    if let Some(msg) = error {
        let _ = env.throw_new("java/lang/RuntimeException", msg);
    }
}

/// Runs `f` with panic protection; returns its `jint`, throwing `java.lang.RuntimeException` and
/// returning `0` on error or panic.
fn with_env_int<'local, F>(env: &mut JNIEnv<'local>, f: F) -> jint
where
    F: FnOnce(&mut JNIEnv<'local>) -> Result<jint, String>,
{
    let outcome: Result<Result<jint, String>, ()> =
        catch_unwind(AssertUnwindSafe(|| f(&mut *env))).map_err(|_| ());

    match outcome {
        Ok(Ok(v)) => v,
        Ok(Err(msg)) => {
            let _ = env.throw_new("java/lang/RuntimeException", msg);
            0
        }
        Err(()) => {
            let _ = env.throw_new(
                "java/lang/RuntimeException",
                "maimai-engine: native panic in JNI call",
            );
            0
        }
    }
}

/// Maps a Java `int` difficulty slot onto the engine's `u8` slot (2=BASIC, 3=ADV, 4=EXP,
/// 5=MAS, 6=Re:MAS). Out-of-range values are rejected before they can wrap around.
fn slot_from_jint(diff_slot: jint) -> Result<u8, String> {
    if (0..=u8::MAX as jint).contains(&diff_slot) {
        Ok(diff_slot as u8)
    } else {
        Err(format!(
            "maimai-engine: difficulty slot out of range (0..=255): {diff_slot}"
        ))
    }
}

/// Java `int` mask (bit 0 = button 1 .. bit 7 = button 8) -> engine `u8`.
fn mask_from_jint(key_button_mask: jint) -> u8 {
    (key_button_mask & 0xFF) as u8
}

/// Copies the flat `[x0, y0, ...]` touch coordinates from the JVM array into `out` (reusing its
/// capacity). Returns the number of floats copied.
fn read_touch_xy(
    env: &mut JNIEnv<'_>,
    touch_xy: &JFloatArray<'_>,
    out: &mut Vec<jfloat>,
) -> Result<usize, String> {
    let count = env
        .get_array_length(touch_xy)
        .map_err(|e| format!("maimai-engine: failed to read touchXY length: {e}"))?
        .max(0) as usize;
    out.clear();
    out.resize(count, 0.0);
    if count > 0 {
        env.get_float_array_region(touch_xy, 0, out)
            .map_err(|e| format!("maimai-engine: failed to read touchXY: {e}"))?;
    }
    Ok(count)
}

// ---------------------------------------------------------------------------
// loadMaidata(String maidata, int diffSlot) -> String  (SimaiSong JSON)
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_loadMaidata<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    maidata: JString<'local>,
    diff_slot: jint,
) -> jstring {
    with_env_string(&mut env, |env| {
        let maidata_text = read_java_string(env, &maidata)?;
        let slot = slot_from_jint(diff_slot)?;
        let mut engine = lock_engine();
        let song = engine.load_maidata(&maidata_text, slot)?;
        serde_json::to_string(&song)
            .map_err(|e| format!("maimai-engine: failed to serialize SimaiSong: {e}"))
    })
}

// ---------------------------------------------------------------------------
// selectDifficulty(int diffSlot) -> String  (ChartInfo JSON of the newly selected chart)
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_selectDifficulty<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    diff_slot: jint,
) -> jstring {
    with_env_string(&mut env, |_env| {
        let slot = slot_from_jint(diff_slot)?;
        let mut engine = lock_engine();
        engine.select_difficulty(slot)?;
        crate::chart_info_json(&engine)
    })
}

// ---------------------------------------------------------------------------
// getChartInfo() -> String  (ChartInfo JSON)
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_getChartInfo<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
) -> jstring {
    with_env_string(&mut env, |_env| {
        let engine = lock_engine();
        crate::chart_info_json(&engine)
    })
}

// ---------------------------------------------------------------------------
// getSlidePaths() -> String  (SlidePathExport[] JSON, precomputed once per chart load/mirror)
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_getSlidePaths<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
) -> jstring {
    with_env_string(&mut env, |_env| {
        let engine = lock_engine();
        let paths = engine.export_slide_paths();
        serde_json::to_string(&paths)
            .map_err(|e| format!("maimai-engine: failed to serialize SlidePathExport: {e}"))
    })
}

// ---------------------------------------------------------------------------
// updateSettings(String settingsJson) -> void  (EngineSettings JSON; unknown fields ignored)
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_updateSettings<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    settings_json: JString<'local>,
) {
    with_env_unit(&mut env, |env| {
        let json = read_java_string(env, &settings_json)?;
        let settings: EngineSettings = serde_json::from_str(&json)
            .map_err(|e| format!("maimai-engine: invalid EngineSettings JSON: {e}"))?;
        lock_engine().update_settings(settings)
    });
}

// ---------------------------------------------------------------------------
// seek(double timeSec) -> void  (resets score; notes before timeSec - 0.02s are skipped cleanly)
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_seek<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    time_sec: jdouble,
) {
    with_env_unit(&mut env, |_env| {
        if !time_sec.is_finite() {
            return Err(format!("maimai-engine: seek time must be finite, got {time_sec}"));
        }
        lock_engine().seek(time_sec);
        Ok(())
    });
}

// ---------------------------------------------------------------------------
// step(double songTime, double dt, float[] touchXY, int keyButtonMask) -> String (FrameSnapshot)
//
// Legacy JSON path (kept for WASM parity / fallback). The Android hot path uses `stepInto`.
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_step<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    song_time: jdouble,
    dt: jdouble,
    touch_xy: JFloatArray<'local>,
    key_button_mask: jint,
) -> jstring {
    with_env_string(&mut env, |env| {
        if !song_time.is_finite() || !dt.is_finite() {
            return Err(format!(
                "maimai-engine: step time/dt must be finite, got time={song_time}, dt={dt}"
            ));
        }
        let t_input = Instant::now();

        // Copy the flat [x0, y0, x1, y1, ...] normalized touch coordinates out of the JVM heap
        // into the reused scratch buffer.
        let json = TOUCH_SCRATCH.with(|cell| -> Result<String, String> {
            let mut points = cell.borrow_mut();
            read_touch_xy(env, &touch_xy, &mut points)?;
            let input_ns = t_input.elapsed().as_nanos() as u64;

            let t_step = Instant::now();
            let snap = {
                let mut engine = lock_engine();
                engine.step(song_time, dt, &points, mask_from_jint(key_button_mask))
            };
            let step_ns = t_step.elapsed().as_nanos() as u64;

            let t_enc = Instant::now();
            let json = serde_json::to_string(&snap)
                .map_err(|e| format!("maimai-engine: failed to serialize FrameSnapshot: {e}"))?;
            let enc_ns = t_enc.elapsed().as_nanos() as u64;

            perf::CALLS.fetch_add(1, Ordering::Relaxed);
            perf::INPUT_NS.fetch_add(input_ns, Ordering::Relaxed);
            perf::STEP_NS.fetch_add(step_ns, Ordering::Relaxed);
            perf::ENCODE_NS.fetch_add(enc_ns, Ordering::Relaxed);
            perf::add_max(&perf::INPUT_MAX_NS, input_ns);
            perf::add_max(&perf::STEP_MAX_NS, step_ns);
            perf::add_max(&perf::ENCODE_MAX_NS, enc_ns);
            let bytes = json.len() as u64;
            perf::BYTES_TOTAL.fetch_add(bytes, Ordering::Relaxed);
            perf::add_max(&perf::BYTES_MAX, bytes);
            Ok(json)
        })?;
        Ok(json)
    })
}

// ---------------------------------------------------------------------------
// stepInto(double songTime, double dt, float[] touchXY, int keyButtonMask, ByteBuffer out)
//     -> int  (bytes written to `out`; or `-needed` when `out` is too small — engine NOT stepped)
//
// Binary FrameSnapshot straight into a direct ByteBuffer (see snapshot_bin.rs for the layout).
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_stepInto<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
    song_time: jdouble,
    dt: jdouble,
    touch_xy: JFloatArray<'local>,
    key_button_mask: jint,
    out_buffer: JObject<'local>,
) -> jint {
    with_env_int(&mut env, |env| {
        if !song_time.is_finite() || !dt.is_finite() {
            return Err(format!(
                "maimai-engine: step time/dt must be finite, got time={song_time}, dt={dt}"
            ));
        }
        let t_input = Instant::now();
        let buf = JByteBuffer::from(out_buffer);
        let capacity = env
            .get_direct_buffer_capacity(&buf)
            .map_err(|e| format!("maimai-engine: stepInto needs a direct ByteBuffer: {e}"))?;
        if capacity == 0 {
            return Err(
                "maimai-engine: stepInto needs a direct ByteBuffer with non-zero capacity".to_string(),
            );
        }

        let result = TOUCH_SCRATCH.with(|cell| -> Result<jint, String> {
            let mut points = cell.borrow_mut();
            read_touch_xy(env, &touch_xy, &mut points)?;
            let input_ns = t_input.elapsed().as_nanos() as u64;

            let mut engine = lock_engine();
            // Worst-case snapshot size for the loaded chart. Checked BEFORE stepping: when the
            // buffer is too small the call reports `-needed` and the engine state is untouched,
            // so Kotlin can grow its buffer and retry without consuming a frame.
            let needed = snapshot_bin::max_encoded_bytes(engine.chart.notes.len());
            if capacity < needed {
                return Ok(-(needed as jint));
            }

            let t_step = Instant::now();
            let snap = engine.step(song_time, dt, &points, mask_from_jint(key_button_mask));
            let step_ns = t_step.elapsed().as_nanos() as u64;
            drop(engine);

            let t_enc = Instant::now();
            let len = BIN_SCRATCH.with(|scratch| -> Result<usize, String> {
                let mut scratch = scratch.borrow_mut();
                let len = snapshot_bin::encode(&snap, &mut scratch);
                if len > capacity {
                    return Err(format!(
                        "maimai-engine: binary snapshot ({len} bytes) exceeds buffer capacity ({capacity})"
                    ));
                }
                // SAFETY: `capacity` came from GetDirectBufferCapacity and the buffer is direct
                // (non-null base address), so `ptr[..len]` is a valid, writable native region.
                // The JVM thread calling in is the only user of this ByteBuffer while native code
                // runs, and the copy stays within `len <= capacity`.
                let ptr = env
                    .get_direct_buffer_address(&buf)
                    .map_err(|e| format!("maimai-engine: failed to get direct buffer address: {e}"))?;
                if ptr.is_null() {
                    return Err("maimai-engine: direct ByteBuffer returned a null address".to_string());
                }
                unsafe {
                    std::ptr::copy_nonoverlapping(scratch.as_ptr(), ptr, len);
                }
                Ok(len)
            })?;
            let enc_ns = t_enc.elapsed().as_nanos() as u64;

            perf::CALLS.fetch_add(1, Ordering::Relaxed);
            perf::BINARY_CALLS.fetch_add(1, Ordering::Relaxed);
            perf::INPUT_NS.fetch_add(input_ns, Ordering::Relaxed);
            perf::STEP_NS.fetch_add(step_ns, Ordering::Relaxed);
            perf::ENCODE_NS.fetch_add(enc_ns, Ordering::Relaxed);
            perf::add_max(&perf::INPUT_MAX_NS, input_ns);
            perf::add_max(&perf::STEP_MAX_NS, step_ns);
            perf::add_max(&perf::ENCODE_MAX_NS, enc_ns);
            perf::BYTES_TOTAL.fetch_add(len as u64, Ordering::Relaxed);
            perf::add_max(&perf::BYTES_MAX, len as u64);
            Ok(len as jint)
        })?;
        Ok(result)
    })
}

// ---------------------------------------------------------------------------
// getPerfStats() -> String  (native per-frame counters JSON; reading resets all counters)
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_getPerfStats<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
) -> jstring {
    with_env_string(&mut env, |_env| {
        catch_unwind(perf::snapshot_and_reset)
            .map_err(|_| "maimai-engine: native panic in getPerfStats".to_string())
    })
}

// ---------------------------------------------------------------------------
// static getSensorLayout() -> String  (SensorMeta[] JSON for the 33 sensors)
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_getSensorLayout<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    with_env_string(&mut env, |_env| crate::sensor_meta_json())
}

// ---------------------------------------------------------------------------
// release() -> void  (drops song/chart state and re-creates the engine singleton)
// ---------------------------------------------------------------------------
#[no_mangle]
pub extern "system" fn Java_com_maitouch_dx_engine_EngineBridge_release<'local>(
    mut env: JNIEnv<'local>,
    _this: JObject<'local>,
) {
    with_env_unit(&mut env, |_env| {
        let mut engine = lock_engine();
        *engine = GameEngine::new();
        Ok(())
    });
}

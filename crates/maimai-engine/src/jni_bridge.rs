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
//! | `static getSensorLayout()`              | `Java_com_maitouch_dx_engine_EngineBridge_getSensorLayout`| SensorMeta[] JSON      |
//! | `release()`                             | `Java_com_maitouch_dx_engine_EngineBridge_release`        | void (resets engine)   |
//!
//! The engine lives in a process-wide `OnceLock<Mutex<GameEngine>>` singleton. Every export is
//! wrapped in `catch_unwind` so a panic can never unwind across the FFI boundary; errors are
//! reported to Kotlin as `java.lang.RuntimeException` with the engine's message, and a `null`
//! `jstring` is returned for string-valued calls.

#![allow(non_snake_case)]

use crate::engine::{EngineSettings, GameEngine};
use jni::objects::{JClass, JFloatArray, JObject, JString};
use jni::sys::{jdouble, jfloat, jint, jstring};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Mutex, MutexGuard, OnceLock};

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

        // Copy the flat [x0, y0, x1, y1, ...] normalized touch coordinates out of the JVM heap.
        let count = env
            .get_array_length(&touch_xy)
            .map_err(|e| format!("maimai-engine: failed to read touchXY length: {e}"))?;
        let mut points: Vec<jfloat> = vec![0.0; count.max(0) as usize];
        if !points.is_empty() {
            env.get_float_array_region(&touch_xy, 0, &mut points)
                .map_err(|e| format!("maimai-engine: failed to read touchXY: {e}"))?;
        }

        let mut engine = lock_engine();
        let snap = engine.step(song_time, dt, &points, mask_from_jint(key_button_mask));
        serde_json::to_string(&snap)
            .map_err(|e| format!("maimai-engine: failed to serialize FrameSnapshot: {e}"))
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

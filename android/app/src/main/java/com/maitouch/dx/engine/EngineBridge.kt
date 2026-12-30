package com.maitouch.dx.engine

import com.maitouch.dx.game.MaiEngine
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer

/**
 * JNI bridge to the Rust `maimai-engine` crate (`libmaimai_engine.so`, built from
 * `crates/maimai-engine` with `--features android` or any `target_os = "android"` build).
 *
 * The engine is a process-wide singleton on the Rust side (`OnceLock<Mutex<GameEngine>>`), so a
 * single instance of this class is enough for the whole app. Method-for-method and payload-for-payload
 * identical to the former wasm-bindgen `WasmMaiEngine` (`src/wasm/maimai_engine.d.ts`):
 *
 *  - [loadMaidata] → `SimaiSong` JSON
 *  - [selectDifficulty] / [getChartInfo] → `ChartInfo` JSON
 *  - [getSlidePaths] → `SlidePathExport[]` JSON
 *  - [updateSettings] → void (`EngineSettings` JSON; unknown fields are ignored by serde)
 *  - [seek] → void
 *  - [step] → `FrameSnapshot` JSON
 *  - [getSensorLayout] (static) → `SensorMeta[]` JSON
 *  - [release] → void (drops the loaded song/chart and re-creates the engine singleton)
 *
 * Any engine error (bad maidata, unknown difficulty slot, invalid settings JSON, ...) is thrown as a
 * `java.lang.RuntimeException` by the native layer, and errors are returned as `null` from native
 * string calls — the Kotlin `String` return type is non-null, so the exception is the normal failure
 * path (wrap calls in `runCatching` when a failure should be recoverable).
 *
 * Typed helpers ([loadMaidataTyped], [stepTyped], ...) decode the JSON into the `@Serializable`
 * models from `EngineModels.kt`; the rest of the game layer may keep consuming the raw JSON strings.
 */
class EngineBridge : MaiEngine {

    init {
        // Also loaded in the companion object: constructing `EngineBridge()` must not depend on
        // the companion being initialized first (and vice versa for the static getSensorLayout()).
        System.loadLibrary(LIBRARY_NAME)
    }

    // ------------------------------------------------------------------ native API (JSON out)

    /** Loads a `maidata.txt` string and selects [diffSlot] (2=BASIC, 3=ADV, 4=EXP, 5=MAS, 6=Re:MAS). */
    external override fun loadMaidata(maidata: String, diffSlot: Int): String

    /** Switches difficulty on the already-loaded song; returns `ChartInfo` JSON. */
    external override fun selectDifficulty(diffSlot: Int): String

    /** Returns JSON metadata + summary stats for the active chart (`ChartInfo`). */
    external override fun getChartInfo(): String

    /** Returns precomputed slide polylines (`SlidePathExport[]`), refreshed once per chart load/mirror. */
    external override fun getSlidePaths(): String

    /** Updates engine settings from a JSON string matching `EngineSettings` (serde field names). */
    external override fun updateSettings(settingsJson: String)

    /** Seeks playback to [timeSec] (resets the score; notes before the seek point are skipped cleanly). */
    external override fun seek(timeSec: Double)

    /**
     * Steps one frame and returns JSON `FrameSnapshot`.
     * @param songTime current audio clock in seconds
     * @param dt frame delta time in seconds (clamped to 0.0..0.1 by the engine)
     * @param touchXY flat `[x0, y0, x1, y1, ...]` normalized touch coordinates
     * @param keyButtonMask 8-bit mask for keyboard buttons (bit 0 = button 1 .. bit 7 = button 8)
     */
    external override fun step(
        songTime: Double,
        dt: Double,
        touchXY: FloatArray,
        keyButtonMask: Int,
    ): String

    /**
     * Steps one frame and writes the compact binary `FrameSnapshot` (see
     * `crates/maimai-engine/src/snapshot_bin.rs` + `SnapshotParser.parseFrameBinary`) straight
     * into [buffer], a little-endian **direct** ByteBuffer. No Java String / JSON is created.
     *
     * @return bytes written (> 0); `-needed` when [buffer] capacity is below the worst-case
     *         snapshot size for the loaded chart (the engine is NOT stepped in that case, so the
     *         caller can grow the buffer and call again); `0` only if the native call failed
     *         (an exception is thrown in that case).
     */
    external override fun stepInto(
        songTime: Double,
        dt: Double,
        touchXY: FloatArray,
        keyButtonMask: Int,
        buffer: ByteBuffer,
    ): Int

    /**
     * Native per-frame profiling counters as JSON (`calls`, `binary_calls`, `input_avg_ms`,
     * `step_avg_ms`, `encode_avg_ms`, max values, `bytes_avg`, `bytes_max`). Reading resets them.
     */
    external override fun getPerfStats(): String

    /** Drops the loaded song/chart state and re-creates the engine singleton. */
    external override fun release()

    // ------------------------------------------------------------------ optional typed helpers

    /** [loadMaidata] decoded into [SimaiSong]. */
    fun loadMaidataTyped(maidata: String, diffSlot: Int): SimaiSong =
        json.decodeFromString(loadMaidata(maidata, diffSlot))

    /** [selectDifficulty] decoded into [ChartInfo]. */
    fun selectDifficultyTyped(diffSlot: Int): ChartInfo =
        json.decodeFromString(selectDifficulty(diffSlot))

    /** [getChartInfo] decoded into [ChartInfo]. */
    fun getChartInfoTyped(): ChartInfo = json.decodeFromString(getChartInfo())

    /** [getSlidePaths] decoded into [SlidePathExport] items. */
    fun getSlidePathsTyped(): List<SlidePathExport> = json.decodeFromString(getSlidePaths())

    /** [step] decoded into [FrameSnapshot]. */
    fun stepTyped(
        songTime: Double,
        dt: Double,
        touchXY: FloatArray,
        keyButtonMask: Int = 0,
    ): FrameSnapshot = json.decodeFromString(step(songTime, dt, touchXY, keyButtonMask))

    /** Serializes [EngineSettings] to the JSON expected by the native `updateSettings`. */
    fun updateSettings(settings: EngineSettings) {
        updateSettings(json.encodeToString(EngineSettings.serializer(), settings))
    }

    companion object {
        /** Name passed to `System.loadLibrary` (lives in `jniLibs/<abi>/libmaimai_engine.so`). */
        const val LIBRARY_NAME: String = "maimai_engine"

        /** Number of touch sensors exposed by `getSensorLayout()` (A1..A8, B1..B8, C, D1..D8, E1..E8). */
        const val SENSOR_COUNT: Int = 33

        init {
            System.loadLibrary(LIBRARY_NAME)
        }

        private val json: Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            // Rust's `EngineSettings` has no serde defaults: every field must be present in the JSON,
            // so the typed `updateSettings(EngineSettings)` helper must encode defaults too.
            encodeDefaults = true
        }

        /**
         * Static geometry of all 33 touch sensors as JSON `SensorMeta[]`
         * (`index`, `name`, `x`, `y`), identical to the wasm `getSensorLayout()`.
         */
        @JvmStatic
        external fun getSensorLayout(): String

        /** [getSensorLayout] decoded into [SensorMeta] items. */
        @JvmStatic
        fun getSensorLayoutTyped(): List<SensorMeta> = json.decodeFromString(getSensorLayout())
    }
}

package com.maitouch.dx.game

import java.nio.ByteBuffer

/**
 * Engine abstraction used by the game layer so the renderer/loop can be compiled and unit-tested
 * without loading the native library. The production implementation is `com.maitouch.dx.engine.EngineBridge`
 * (JNI wrapper around crates/maimai-engine); it exposes exactly these methods and JSON contracts.
 *
 * JSON contracts are byte-compatible with the former wasm-bindgen API (src/wasm/maimai_engine.d.ts):
 *  - loadMaidata → SimaiSong JSON
 *  - selectDifficulty / getChartInfo → ChartInfo JSON
 *  - getSlidePaths → SlidePathExport[] JSON
 *  - step → FrameSnapshot JSON
 */
interface MaiEngine {
    fun loadMaidata(maidata: String, diffSlot: Int): String
    fun selectDifficulty(diffSlot: Int): String
    fun getChartInfo(): String
    fun getSlidePaths(): String
    fun updateSettings(settingsJson: String)
    fun seek(timeSec: Double)
    fun step(songTime: Double, dt: Double, touchXY: FloatArray, keyButtonMask: Int): String

    /**
     * Binary fast path: steps one frame and writes the compact `FrameSnapshot` (see
     * `SnapshotParser.parseFrameBinary`) into [buffer] (little-endian **direct** ByteBuffer).
     *
     * @return bytes written (> 0); `-needed` if `buffer` is too small (the engine is **not**
     *         stepped in that case, so the caller may grow the buffer and retry); `0` if this
     *         engine implementation does not support the binary protocol (caller falls back to
     *         [step]).
     */
    fun stepInto(
        songTime: Double,
        dt: Double,
        touchXY: FloatArray,
        keyButtonMask: Int,
        buffer: ByteBuffer,
    ): Int = 0

    /**
     * Native per-frame profiling counters as JSON (step / encode / input timings); reading resets
     * them. Engines without native profiling return an empty string.
     */
    fun getPerfStats(): String = ""

    /** Optional resource cleanup; the JNI bridge may override this. */
    fun release() {}
}

package com.maitouch.dx.game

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

    /** Optional resource cleanup; the JNI bridge may override this. */
    fun release() {}
}

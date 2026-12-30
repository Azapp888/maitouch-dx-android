package com.maitouch.dx.game

import android.util.Log
import com.maitouch.dx.BuildConfig
import java.util.Locale

/**
 * Lightweight timing view of the engine step chain, used to quantify how much of a gameplay frame
 * is spent in `engine.step` (JNI + native simulation + snapshot encode) versus Kotlin snapshot
 * decoding. Debug builds only ([BuildConfig.DEBUG]); in release every entry point returns
 * immediately, so the hot path stays untouched.
 *
 * One aggregated `MaiPerf` line is logged every [WINDOW_FRAMES] steps:
 *
 * ```
 * MaiPerf frames=180 fps=59.8 engineCall avg=0.412ms max=1.130ms parse avg=0.052ms max=0.210ms
 *         bytes avg=1380 max=2790 notesMax=18 binary=true (180/180) | native={...}
 * ```
 *
 *  - `fps` is measured from the cadence of [GameLoop.step] calls (render thread vsync loop), so it
 *    reflects the delivered frame rate of the step path (including the draw work done between
 *    steps).
 *  - `engineCall` = time inside the JNI call (`stepInto`/`step`): arg copy + mutex + engine.step +
 *    binary encode + direct-buffer memcpy (or JSON string creation for the fallback path).
 *  - `parse` = time decoding the returned snapshot in Kotlin (`SnapshotParser`).
 *  - `bytes` = encoded snapshot size (binary bytes, or JSON chars on the fallback path).
 *  - `native` = counters reported (and reset) by the Rust bridge's `getPerfStats()`:
 *    `input_avg_ms` (touch array copy), `step_avg_ms` (engine simulation), `encode_avg_ms`
 *    (serialization), max values, call counts.
 *
 * Frames stepped by `primeAt`/`seekTo`/`loadChart` are not recorded.
 */
internal object FrameProfiler {
    // Distinct from the renderer's "MaiPerf" tag so logcat filters never mix step-chain timings
    // with draw-phase timings.
    private const val TAG = "MaiPerfEngine"
    private const val WINDOW_FRAMES = 180

    /** True in debug builds; can be flipped from tests / diagnostics. */
    @Volatile
    var enabled: Boolean = BuildConfig.DEBUG

    private var frames = 0
    private var binaryFrames = 0
    private var engineSumNs = 0L
    private var engineMaxNs = 0L
    private var parseSumNs = 0L
    private var parseMaxNs = 0L
    private var bytesSum = 0L
    private var bytesMax = 0
    private var notesMax = 0
    private var windowStartNs = 0L
    private var lastFrameNs = 0L

    /** Records one stepped frame. [engineNs] covers the JNI call, [parseNs] the Kotlin decode. */
    fun record(engineNs: Long, parseNs: Long, bytes: Int, notes: Int, binary: Boolean) {
        if (!enabled) return
        val now = System.nanoTime()
        if (frames == 0) {
            windowStartNs = now - engineNs - parseNs
        }
        lastFrameNs = now
        frames++
        if (binary) binaryFrames++
        engineSumNs += engineNs
        if (engineNs > engineMaxNs) engineMaxNs = engineNs
        parseSumNs += parseNs
        if (parseNs > parseMaxNs) parseMaxNs = parseNs
        bytesSum += bytes
        if (bytes > bytesMax) bytesMax = bytes
        if (notes > notesMax) notesMax = notes
    }

    /** Emits the aggregated log line once a full window has been recorded. */
    fun maybeLog(engine: MaiEngine?) {
        if (!enabled || frames < WINDOW_FRAMES) return
        val count = frames
        val elapsedNs = (lastFrameNs - windowStartNs).coerceAtLeast(1L)
        val fps = count * 1_000_000_000.0 / elapsedNs
        val n = count.toDouble()
        val native = try {
            engine?.getPerfStats().orEmpty()
        } catch (_: Throwable) {
            ""
        }
        val line = String.format(
            Locale.US,
            "frames=%d fps=%.1f engineCall avg=%.3fms max=%.3fms parse avg=%.3fms max=%.3fms " +
                "bytes avg=%d max=%d notesMax=%d binary=%b (%d/%d) | native=%s",
            count,
            fps,
            engineSumNs / n / 1e6,
            engineMaxNs / 1e6,
            parseSumNs / n / 1e6,
            parseMaxNs / 1e6,
            bytesSum / count,
            bytesMax,
            notesMax,
            binaryFrames == count,
            binaryFrames,
            count,
            native,
        )
        Log.i(TAG, line)
        frames = 0
        binaryFrames = 0
        engineSumNs = 0L
        engineMaxNs = 0L
        parseSumNs = 0L
        parseMaxNs = 0L
        bytesSum = 0L
        bytesMax = 0
        notesMax = 0
    }
}

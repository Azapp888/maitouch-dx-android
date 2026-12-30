package com.maitouch.dx.game

import android.util.Log
import com.maitouch.dx.data.PlayerSettings
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Frame driver for the Rust judgment engine (web: MaiApp.frameLoop in src/main.ts).
 *
 * Every vsync frame the render thread calls [step] with the measured frame delta:
 *
 *   songTime = audio clock (authoritative — never accumulated locally)
 *   snapshot = engine.stepInto(songTime, dt * playbackSpeed, touchXY, keyButtonMask, directBuffer)
 *              // compact binary FrameSnapshot decoded by SnapshotParser.parseFrameBinary;
 *              // engines without stepInto (or older .so) fall back to step() -> JSON
 *   snapshot → renderer + sound events + optional Compose HUD callback
 *
 * A-B section loop, auto-prime frames while paused, "run finished" notification and slide path
 * refresh all live here so the view / UI never talk to the engine directly.
 *
 * Threading: [step] is called from the render thread only. [engineLock] is held just for the
 * native engine call + snapshot decode; audio/HUD callbacks run after it is released, so the UI
 * thread (seek / settings / chart switch) never waits on Compose state updates.
 */
class GameLoop(
    engine: MaiEngine? = null,
    val mapper: ViewportMapper = ViewportMapper(),
) {
    val input: InputDispatcher = InputDispatcher(mapper)

    private val engineLock = Any()

    @Volatile var engine: MaiEngine? = engine

    // ---- binary snapshot fast path (render-thread only) ----
    /** Reused little-endian direct ByteBuffer for `stepInto`; grown when a chart needs more. */
    private var snapshotBuffer: ByteBuffer? = null
    /** Set once an engine reports that `stepInto` is unsupported (keeps using the JSON path). */
    private var binaryUnsupported: Boolean = false

    /** Settings are forwarded to the engine on every change (web: applyEngineSettings). */
    @Volatile var settings: PlayerSettings = PlayerSettings.DEFAULT
        set(value) {
            field = value
            applySettings()
        }

    // ---- clock / playback sources supplied by the audio layer ----
    /** Authoritative song clock in seconds (audio position). */
    @Volatile var songTimeProvider: () -> Double = { lastSongTime }
    /** Whether audio is currently playing (paused → engine is not stepped). */
    @Volatile var isPlayingProvider: () -> Boolean = { false }

    // ---- callbacks (invoked on the render thread except onSlidePathsChanged) ----
    /** SoundEvent enum names from the snapshot's `sounds` array, in engine order. */
    @Volatile var onSounds: (List<String>) -> Unit = {}
    /** Every stepped FrameSnapshot (for Compose HUD via StateFlow / snapshot state). */
    @Volatile var onFrame: (FrameSnapshot) -> Unit = {}
    /** Fired once per run when snap.finished (full song, no A-B loop). */
    @Volatile var onFinished: (FrameSnapshot) -> Unit = {}
    /** A-B loop wrapped: host should audio.seek(loopA) and keep playing. */
    @Volatile var onLoopRestart: (Double) -> Unit = {}
    /** Slide polylines changed (chart loaded / difficulty changed / mirror toggled). */
    @Volatile var onSlidePathsChanged: (List<SlidePathExport>) -> Unit = {}

    // ---- observable state ----
    @Volatile var sensors: List<SensorMeta> = emptyList()
    @Volatile var slidePaths: List<SlidePathExport> = emptyList()
        private set
    @Volatile var lastSnapshot: FrameSnapshot? = null
        private set
    /** Last song time used for an engine step (frozen while paused). */
    @Volatile var lastSongTime: Double = 0.0
        private set
    @Volatile var loopA: Double? = null
    @Volatile var loopB: Double? = null
    @Volatile var finishedForRun: Boolean = false
        private set

    @Volatile private var lastStepEngine: MaiEngine? = null

    // ---------------------------------------------------------------------------------------
    // Settings
    // ---------------------------------------------------------------------------------------

    fun applySettings() {
        val e = engine ?: return
        val json = settings.toEngineJson()
        synchronized(engineLock) {
            try {
                e.updateSettings(json)
            } catch (t: Throwable) {
                Log.e(TAG, "updateSettings failed", t)
            }
        }
    }

    fun updateSettings(newSettings: PlayerSettings) {
        settings = newSettings
    }

    // ---------------------------------------------------------------------------------------
    // Chart loading
    // ---------------------------------------------------------------------------------------

    /**
     * Loads a `maidata.txt` chart and selects [diffSlot] (2=BASIC, 3=ADV, 4=EXP, 5=MAS, 6=Re:MAS).
     * Returns the engine's ChartInfo JSON. Slide paths are refreshed and the engine is rewound.
     */
    fun loadChart(maidata: String, diffSlot: Int): String {
        val e = engine ?: return "{}"
        synchronized(engineLock) {
            e.loadMaidata(maidata, diffSlot)
            val info = e.getChartInfo()
            refreshSlidePathsLocked(e)
            e.seek(0.0)
            lastSongTime = 0.0
            finishedForRun = false
            lastStepEngine = e
            binaryUnsupported = false
            primeLocked(e, 0.0)
            return info
        }
    }

    /** Switches difficulty on the already-loaded song; returns ChartInfo JSON. */
    fun selectDifficulty(diffSlot: Int): String {
        val e = engine ?: return "{}"
        synchronized(engineLock) {
            val info = e.selectDifficulty(diffSlot)
            refreshSlidePathsLocked(e)
            e.seek(0.0)
            lastSongTime = 0.0
            finishedForRun = false
            binaryUnsupported = false
            primeLocked(e, 0.0)
            return info
        }
    }

    fun refreshSlidePaths() {
        val e = engine ?: return
        synchronized(engineLock) { refreshSlidePathsLocked(e) }
    }

    private fun refreshSlidePathsLocked(e: MaiEngine) {
        val paths: List<SlidePathExport> = try {
            SnapshotParser.parseSlidePaths(e.getSlidePaths())
        } catch (t: Throwable) {
            Log.e(TAG, "getSlidePaths failed", t)
            emptyList()
        }
        slidePaths = paths
        try {
            onSlidePathsChanged(paths)
        } catch (t: Throwable) {
            Log.e(TAG, "onSlidePathsChanged threw", t)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Seeking / priming
    // ---------------------------------------------------------------------------------------

    /**
     * Seeks the engine and renders a frozen frame at [timeSec] (web: stepOnceAt after a seek),
     * so scrubbing while paused immediately shows the notes at the new position.
     */
    fun seekTo(timeSec: Double) {
        val e = engine ?: return
        synchronized(engineLock) {
            e.seek(timeSec)
            lastSongTime = timeSec
            finishedForRun = false
            primeLocked(e, timeSec)
        }
    }

    /** Steps once at [timeSec] with dt = 0 and no input (web: stepOnceAt). */
    fun primeAt(timeSec: Double) {
        val e = engine ?: return
        synchronized(engineLock) { primeLocked(e, timeSec) }
    }

    private fun primeLocked(e: MaiEngine, timeSec: Double) {
        try {
            val snap = stepSnapshotLocked(e, timeSec, 0.0, EMPTY_TOUCHES, 0, profiled = false)
            lastSnapshot = snap
            lastSongTime = timeSec
        } catch (t: Throwable) {
            Log.e(TAG, "primeAt failed", t)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Snapshot acquisition (caller holds engineLock)
    // ---------------------------------------------------------------------------------------

    /**
     * Steps the engine once and decodes the resulting [FrameSnapshot].
     *
     * Fast path: [MaiEngine.stepInto] writes the compact binary snapshot straight into a reused
     * direct ByteBuffer (no Java String / JSON); [SnapshotParser.parseFrameBinary] decodes it.
     * If the native library predates `stepInto` (returns 0) the loop switches permanently to the
     * JSON [MaiEngine.step] + [SnapshotParser.parseFrame] path for this engine instance. A
     * negative return means "buffer too small" — the engine was NOT stepped, so growing the
     * buffer and retrying is safe.
     */
    private fun stepSnapshotLocked(
        e: MaiEngine,
        songTime: Double,
        dt: Double,
        touchXY: FloatArray,
        keyMask: Int,
        profiled: Boolean,
    ): FrameSnapshot {
        if (!binaryUnsupported) {
            val buf = ensureSnapshotBuffer(0)
            val t0 = System.nanoTime()
            val n = e.stepInto(songTime, dt, touchXY, keyMask, buf)
            val t1 = System.nanoTime()
            if (n > 0) {
                val snap = SnapshotParser.parseFrameBinary(buf, n)
                if (profiled) {
                    FrameProfiler.record(t1 - t0, System.nanoTime() - t1, n, snap.notes.size, binary = true)
                }
                return snap
            }
            if (n < 0) {
                // Buffer too small for the worst-case snapshot of the loaded chart. The native
                // side reported the requirement without stepping the engine.
                val grown = ensureSnapshotBuffer(-n + SNAPSHOT_BUFFER_SLACK_BYTES)
                val t2 = System.nanoTime()
                val n2 = e.stepInto(songTime, dt, touchXY, keyMask, grown)
                val t3 = System.nanoTime()
                if (n2 > 0) {
                    val snap = SnapshotParser.parseFrameBinary(grown, n2)
                    if (profiled) {
                        FrameProfiler.record(t3 - t2, System.nanoTime() - t3, n2, snap.notes.size, binary = true)
                    }
                    return snap
                }
                if (n2 < 0) {
                    throw IllegalStateException(
                        "stepInto buffer still too small after growing to ${grown.capacity()} bytes (need ${-n2})"
                    )
                }
            }
            // n == 0: engine implementation does not provide the binary protocol.
            binaryUnsupported = true
            Log.i(TAG, "binary FrameSnapshot protocol unavailable; using JSON step()")
        }
        val t0 = System.nanoTime()
        val json = e.step(songTime, dt, touchXY, keyMask)
        val t1 = System.nanoTime()
        val snap = SnapshotParser.parseFrame(json)
        if (profiled) {
            FrameProfiler.record(t1 - t0, System.nanoTime() - t1, json.length, snap.notes.size, binary = false)
        }
        return snap
    }

    /** Returns the reused direct snapshot buffer, (re)allocating it if it is smaller than [minCapacity]. */
    private fun ensureSnapshotBuffer(minCapacity: Int): ByteBuffer {
        val current = snapshotBuffer
        if (current != null && current.capacity() >= minCapacity) return current
        val capacity = maxOf(minCapacity, INITIAL_SNAPSHOT_BUFFER_BYTES)
        val fresh = ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN)
        snapshotBuffer = fresh
        return fresh
    }

    /** Call before restarting a run / re-entering the playfield so onFinished can fire again. */
    fun resetRun() {
        finishedForRun = false
    }

    /** Configures the A-B section loop (either null to clear). */
    fun setLoop(a: Double?, b: Double?) {
        loopA = a
        loopB = b
    }

    // ---------------------------------------------------------------------------------------
    // Per-frame step (render thread)
    // ---------------------------------------------------------------------------------------

    /**
     * Advances the engine by one rendered frame.
     *
     * @param frameDt measured seconds since the previous vsync (clamped to 1..50 ms like the web
     *                `Math.min(0.05, Math.max(0.001, dt))`), multiplied by `playback_speed`.
     * @return the snapshot to draw, or the previous one while paused.
     */
    fun step(frameDt: Double): FrameSnapshot? {
        val e = engine ?: return lastSnapshot
        if (!isPlayingProvider()) return lastSnapshot

        val dt = if (frameDt.isFinite()) frameDt.coerceIn(0.001, 0.05) else (1.0 / 60.0)
        val pref = settings

        // Engine lock scope: only the native step + snapshot decode. Audio/HUD callbacks are
        // dispatched after the lock is released (see below) so the UI thread never blocks on
        // Compose state updates / onFrame handlers while holding engineLock.
        var snapshotOut: FrameSnapshot? = null
        var loopRestartAt: Double? = null
        var loopConfigured = false
        synchronized(engineLock) {
            if (engine !== lastStepEngine) {
                // Engine instance changed: re-apply settings once, retry the binary protocol.
                lastStepEngine = e
                binaryUnsupported = false
                snapshotBuffer = null
                try {
                    e.updateSettings(pref.toEngineJson())
                } catch (t: Throwable) {
                    Log.e(TAG, "updateSettings failed", t)
                }
            }

            var songTime = songTimeProvider()
            if (!songTime.isFinite()) songTime = lastSongTime

            // A-B section loop (web: frameLoop) — rewind engine + ask host to re-seek audio.
            val a = loopA
            val b = loopB
            loopConfigured = a != null
            if (a != null && b != null && b > a + 0.5 && songTime >= b) {
                songTime = a
                e.seek(a)
                lastSongTime = a
                loopRestartAt = a
            }

            val touchXY = input.flatTouchXY()
            val keyMask = input.keyButtonMask

            val snap = try {
                stepSnapshotLocked(e, songTime, dt * pref.playbackSpeed, touchXY, keyMask, profiled = true)
            } catch (t: Throwable) {
                Log.e(TAG, "engine.step failed", t)
                return lastSnapshot
            }

            lastSongTime = songTime
            lastSnapshot = snap
            snapshotOut = snap
        }
        val snap = snapshotOut ?: return lastSnapshot

        loopRestartAt?.let { restartAt ->
            try {
                onLoopRestart(restartAt)
            } catch (t: Throwable) {
                Log.e(TAG, "onLoopRestart threw", t)
            }
        }

        // Dispatch sound events first so SFX latency is minimal.
        if (snap.sounds.isNotEmpty()) {
            try {
                onSounds(snap.sounds)
            } catch (t: Throwable) {
                Log.e(TAG, "onSounds threw", t)
            }
        }
        try {
            onFrame(snap)
        } catch (t: Throwable) {
            Log.e(TAG, "onFrame threw", t)
        }

        // Auto-open Result at the end of a full run (web: snap.finished && loopA === null).
        if (snap.finished && !loopConfigured && !finishedForRun) {
            finishedForRun = true
            try {
                onFinished(snap)
            } catch (t: Throwable) {
                Log.e(TAG, "onFinished threw", t)
            }
        }
        // Aggregated per-frame timing log every N stepped frames (debug builds only).
        if (FrameProfiler.enabled) {
            try {
                FrameProfiler.maybeLog(e)
            } catch (_: Throwable) {
                // profiling must never disturb the frame loop
            }
        }
        return snap
    }

    /** Releases the native engine (call from Activity.onDestroy). */
    fun release() {
        synchronized(engineLock) {
            try {
                engine?.release()
            } catch (t: Throwable) {
                Log.e(TAG, "engine.release failed", t)
            }
            lastStepEngine = null
            binaryUnsupported = false
            snapshotBuffer = null
        }
    }

    companion object {
        private const val TAG = "MaiGameLoop"
        private val EMPTY_TOUCHES = FloatArray(0)

        /** Initial direct snapshot buffer; grown on demand via the native `-needed` report. */
        private const val INITIAL_SNAPSHOT_BUFFER_BYTES = 16 * 1024
        private const val SNAPSHOT_BUFFER_SLACK_BYTES = 4096
    }
}

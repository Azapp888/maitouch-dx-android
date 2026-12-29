package com.maitouch.dx.game

import android.util.Log
import com.maitouch.dx.data.PlayerSettings

/**
 * Frame driver for the Rust judgment engine (web: MaiApp.frameLoop in src/main.ts).
 *
 * Every vsync frame the render thread calls [step] with the measured frame delta:
 *
 *   songTime = audio clock (authoritative — never accumulated locally)
 *   json     = engine.step(songTime, dt * playbackSpeed, touchXY, keyButtonMask)   // FrameSnapshot
 *   snapshot → renderer + sound events + optional Compose HUD callback
 *
 * A-B section loop, auto-prime frames while paused, "run finished" notification and slide path
 * refresh all live here so the view / UI never talk to the engine directly.
 */
class GameLoop(
    engine: MaiEngine? = null,
    val mapper: ViewportMapper = ViewportMapper(),
) {
    val input: InputDispatcher = InputDispatcher(mapper)

    private val engineLock = Any()

    @Volatile var engine: MaiEngine? = engine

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
            val snap = SnapshotParser.parseFrame(e.step(timeSec, 0.0, EMPTY_TOUCHES, 0))
            lastSnapshot = snap
            lastSongTime = timeSec
        } catch (t: Throwable) {
            Log.e(TAG, "primeAt failed", t)
        }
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

        synchronized(engineLock) {
            if (engine !== lastStepEngine) {
                // Engine instance changed: re-apply settings once.
                lastStepEngine = e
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
            if (a != null && b != null && b > a + 0.5 && songTime >= b) {
                songTime = a
                e.seek(a)
                lastSongTime = a
                try {
                    onLoopRestart(a)
                } catch (t: Throwable) {
                    Log.e(TAG, "onLoopRestart threw", t)
                }
            }

            val touchXY = input.flatTouchXY()
            val keyMask = input.keyButtonMask

            val json = try {
                e.step(songTime, dt * pref.playbackSpeed, touchXY, keyMask)
            } catch (t: Throwable) {
                Log.e(TAG, "engine.step failed", t)
                return lastSnapshot
            }
            val snap = try {
                SnapshotParser.parseFrame(json)
            } catch (t: Throwable) {
                Log.e(TAG, "FrameSnapshot parse failed", t)
                return lastSnapshot
            }

            lastSongTime = songTime
            lastSnapshot = snap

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
            if (snap.finished && a == null && !finishedForRun) {
                finishedForRun = true
                try {
                    onFinished(snap)
                } catch (t: Throwable) {
                    Log.e(TAG, "onFinished threw", t)
                }
            }
            return snap
        }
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
        }
    }

    companion object {
        private const val TAG = "MaiGameLoop"
        private val EMPTY_TOUCHES = FloatArray(0)
    }
}

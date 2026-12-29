package com.maitouch.dx.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.maitouch.dx.audio.AudioEngine
import com.maitouch.dx.data.LibrarySong
import com.maitouch.dx.data.PersonalBest
import com.maitouch.dx.data.PlayerSettings
import com.maitouch.dx.data.SongRepository
import com.maitouch.dx.engine.EngineBridge
import com.maitouch.dx.game.FrameSnapshot
import com.maitouch.dx.game.GameLoop
import com.maitouch.dx.game.MaiEngine
import com.maitouch.dx.game.ScoreSnapshot
import com.maitouch.dx.game.SnapshotParser
import com.maitouch.dx.game.ViewportMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs

/** `ChartInfo` JSON returned by `loadMaidata` / `selectDifficulty` / `getChartInfo`. */
@Serializable
data class ChartInfo(
    val title: String = "",
    val artist: String = "",
    @SerialName("difficulty_name") val difficultyName: String = "",
    val level: String = "",
    val designer: String = "",
    val bpm: Double = 120.0,
    val duration: Double = 0.0,
    @SerialName("total_notes") val totalNotes: Int = 0,
    @SerialName("break_count") val breakCount: Int = 0,
    @SerialName("max_dx_score") val maxDxScore: Int = 0,
)

/** Values the Compose HUD renders (throttled ~12 Hz from the render thread). */
data class HudState(
    val achievement: Double = 0.0,
    val combo: Int = 0,
    val fastCount: Int = 0,
    val lateCount: Int = 0,
    val rank: String = "",
    val judgedNotes: Int = 0,
    val totalNotes: Int = 0,
    val progress: Float = 0f,
    val timeSec: Double = 0.0,
    val durationSec: Double = 10.0,
    val dxScore: Int = 0,
    val maxDxScore: Int = 0,
    val dxStars: Int = 0,
    val clearLamp: String = "",
)

/** Everything the Result screen needs (`ScoreSnapshot` is passed through field-for-field). */
data class ResultPayload(
    val song: LibrarySong,
    val diffSlot: Int,
    val chartInfo: ChartInfo?,
    val score: ScoreSnapshot,
    val isNewRecord: Boolean,
    val autoPlay: Boolean,
    val playbackSpeed: Double,
    val completed: Boolean,
)

/**
 * One play session: loads the chart into the Rust engine, prepares BGM/BGA, exposes the
 * practice transport (play / pause / restart / seek / A-B loop / speed cycle / auto-play /
 * difficulty switch) and turns the finished `FrameSnapshot` into a [ResultPayload] while saving
 * the personal best with the same eligibility rules as the web `showResultModal`:
 * manual play, 1.0x speed, no A-B loop and at least one judged note.
 *
 * Mirrors `launchSongWithArcadeLoader` + `loadSong` + `startPlayback`/`pausePlayback`/
 * `restartPlayback` + `frameLoop` in src/main.ts.
 */
class GameSession(
    val song: LibrarySong,
    initialDiffSlot: Int,
    private val repo: SongRepository,
    /** Exposed for GameScreen: binds the BGA Surface and reads the decoded video aspect ratio. */
    val audio: AudioEngine,
    private val scope: CoroutineScope,
    private val settingsProvider: () -> PlayerSettings,
    private val onFinished: (ResultPayload) -> Unit,
    private val onError: (String) -> Unit,
) {
    @Volatile var diffSlot: Int = initialDiffSlot
        private set

    val mapper = ViewportMapper()
    val loop: GameLoop = GameLoop(engine = createEngine(), mapper)

    private val _hud = MutableStateFlow(HudState())
    val hud: StateFlow<HudState> = _hud
    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error
    private val _loopA = MutableStateFlow<Double?>(null)
    val loopA: StateFlow<Double?> = _loopA
    private val _loopB = MutableStateFlow<Double?>(null)
    val loopB: StateFlow<Double?> = _loopB
    private val _speed = MutableStateFlow(1.0)
    val speed: StateFlow<Double> = _speed
    private val _autoPlay = MutableStateFlow(false)
    val autoPlay: StateFlow<Boolean> = _autoPlay
    private val _durationSec = MutableStateFlow(10.0)
    val durationSec: StateFlow<Double> = _durationSec
    private val _hasAudio = MutableStateFlow(false)
    val hasPlayableAudio: StateFlow<Boolean> = _hasAudio
    private val _bgBitmap = MutableStateFlow<android.graphics.Bitmap?>(null)

    /** Decoded jacket background for songs without a BGA video (drawn inside the glass window). */
    val bgBitmap: StateFlow<android.graphics.Bitmap?> = _bgBitmap

    @Volatile var chartInfo: ChartInfo? = null
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val silent = SilentClock()
    private var useAudioClock = false
    private var prepared = false
    private var released = false
    private var settingsJob: Job? = null
    private var resultEmitted = false
    @Volatile private var lastHudPushMs = 0L

    // ------------------------------------------------------------------ lifecycle

    fun start() {
        audio.preloadSfx()
        observeSettings()
        scope.launch { prepare() }
    }

    private fun observeSettings() {
        if (settingsJob != null) return
        settingsJob = scope.launch {
            repo.settingsStore.settings.collect { s -> applyPlayerSettings(s) }
        }
    }

    private fun applyPlayerSettings(s: PlayerSettings) {
        loop.settings = s
        audio.applySettings(s)
        if (!useAudioClock) silent.setRate(s.playbackSpeed)
        _speed.value = s.playbackSpeed
        _autoPlay.value = s.autoPlay
    }

    private suspend fun prepare() {
        _loading.value = true
        try {
            if (loop.engine == null) {
                throw IllegalStateException("判定引擎未加载（libmaimai_engine.so 缺失或与设备 ABI 不匹配）")
            }
            val settings = settingsProvider()
            val mediaBase = settings.remoteLibraryUrl
            val maidata = if (song.maidata.isNotBlank()) song.maidata else repo.resolveMaidata(song, mediaBase)
            loop.settings = settings
            audio.applySettings(settings)

            loop.sensors = try {
                SnapshotParser.parseSensors(EngineBridge.getSensorLayout())
            } catch (t: Throwable) {
                emptyList()
            }

            val infoJson = loop.loadChart(maidata, diffSlot)
            chartInfo = runCatching { json.decodeFromString<ChartInfo>(infoJson) }.getOrNull()

            // BGM: local imported track first, then remote URL (catalog songs use the media base).
            val trackSource = repo.audioSourceOf(song, mediaBase)
            val loaded = trackSource != null && audio.loadTrack(trackSource)
            _hasAudio.value = loaded
            useAudioClock = loaded

            // BGA video (muted) rendered on its own Surface behind the transparent circular window.
            val videoSource = repo.videoSourceOf(song, mediaBase)
            audio.loadBga(videoSource)

            // No video → decode the jacket background once; GameScreen then uses the renderer's
            // bitmap mode (centre-cropped inside the 1.125R window, web: #stageBgImage).
            if (videoSource.isNullOrBlank()) {
                val bgSource = repo.bgSourceOf(song, mediaBase)
                _bgBitmap.value = if (bgSource == null) null else Jackets.load(bgSource)
            } else {
                _bgBitmap.value = null
            }

            val dur = maxOf(chartInfo?.duration ?: 10.0, audio.trackDurationSec(), 1.0)
            _durationSec.value = dur

            loop.songTimeProvider = { currentTimeSec() }
            loop.isPlayingProvider = { isPlayingNow() }
            loop.onSounds = { names -> audio.playSounds(names) }
            loop.onFrame = { snap -> onFrame(snap) }
            loop.onFinished = { snap -> mainHandler.post { handleFinished(snap) } }
            loop.onLoopRestart = { t -> mainHandler.post { loopRestarted(t) } }

            prepared = true
            loop.lastSnapshot?.let { pushHud(it) }
            _ready.value = true
            audio.syncBga(currentTimeSec(), false, true)
        } catch (t: Throwable) {
            Log.e(TAG, "prepare failed", t)
            _error.value = t.message?.takeIf { it.isNotBlank() } ?: "加载谱面失败"
            onError(_error.value ?: "加载谱面失败")
        } finally {
            _loading.value = false
        }
    }

    private fun createEngine(): MaiEngine? = try {
        EngineBridge()
    } catch (t: Throwable) {
        Log.e(TAG, "EngineBridge unavailable", t)
        null
    }

    // ------------------------------------------------------------------ clocks

    private fun currentTimeSec(): Double = if (useAudioClock) audio.currentSongTimeSec() else silent.current()

    private fun isPlayingNow(): Boolean = if (useAudioClock) audio.isPlaying else silent.playing

    private fun effectiveDuration(): Double =
        maxOf(_durationSec.value, chartInfo?.duration ?: 0.0, audio.trackDurationSec(), 1.0)

    /** 100 ms main-thread tick from GameScreen: keeps the BGA video locked to the song clock. */
    fun onTick() {
        if (released) return
        audio.syncBga(currentTimeSec(), isPlayingNow())
    }

    // ------------------------------------------------------------------ HUD

    private fun onFrame(snap: FrameSnapshot) {
        val now = SystemClock.elapsedRealtime()
        if (!snap.finished && now - lastHudPushMs < HUD_INTERVAL_MS) return
        lastHudPushMs = now
        pushHud(snap)
    }

    private fun pushHud(snap: FrameSnapshot) {
        val sc = snap.score
        val dur = effectiveDuration()
        _hud.value = HudState(
            achievement = sc.achievement,
            combo = sc.combo,
            fastCount = sc.fastCount,
            lateCount = sc.lateCount,
            rank = sc.rank,
            judgedNotes = sc.judgedNotes,
            totalNotes = sc.totalNotes,
            progress = (snap.time / dur).coerceIn(0.0, 1.0).toFloat(),
            timeSec = snap.time,
            durationSec = dur,
            dxScore = sc.dxScore,
            maxDxScore = sc.maxDxScore,
            dxStars = sc.dxStars,
            clearLamp = sc.clearLamp,
        )
    }

    // ------------------------------------------------------------------ transport

    fun togglePlay() {
        if (_playing.value) pausePlayback() else startPlayback()
    }

    fun startPlayback() {
        if (!prepared || released) return
        val cur = currentTimeSec()
        val dur = effectiveDuration()
        if (cur >= dur - 0.3) {
            restartPlayback()
            return
        }
        playFrom(cur)
        _playing.value = true
        audio.syncBga(cur, true, true)
    }

    fun pausePlayback() {
        if (useAudioClock) audio.pause() else silent.pause()
        _playing.value = false
        audio.syncBga(currentTimeSec(), false, true)
    }

    /** ↺ 重来: restart from the A point (or 0), resetting the engine for a fresh run. */
    fun restartPlayback() {
        if (!prepared || released) return
        resultEmitted = false
        val startAt = _loopA.value ?: 0.0
        loop.setLoop(_loopA.value, _loopB.value)
        loop.resetRun()
        loop.seekTo(startAt)
        playFrom(startAt)
        _playing.value = true
        audio.syncBga(startAt, true, true)
    }

    private fun playFrom(t: Double) {
        if (useAudioClock) audio.play(t) else silent.play(t)
    }

    /** Seek bar release: move the engine prime frame and the audio/silent clock together. */
    fun seekTo(t: Double) {
        if (!prepared || released) return
        val target = t.coerceIn(0.0, effectiveDuration())
        resultEmitted = false
        if (useAudioClock) audio.seek(target) else silent.seek(target)
        loop.seekTo(target)
        if (!isPlayingNow()) loop.primeAt(target)
        audio.syncBga(target, isPlayingNow(), true)
    }

    // ---- A-B loop

    fun markLoopA() {
        val a = currentTimeSec()
        _loopA.value = a
        val b = _loopB.value
        if (b != null && b <= a + 0.5) _loopB.value = null
        loop.setLoop(_loopA.value, _loopB.value)
    }

    fun markLoopB() {
        val cur = currentTimeSec()
        val a = _loopA.value ?: 0.0
        if (_loopA.value == null) _loopA.value = 0.0
        if (cur > a + 0.5) {
            _loopB.value = cur
            loop.setLoop(_loopA.value, _loopB.value)
        }
    }

    fun clearLoop() {
        _loopA.value = null
        _loopB.value = null
        loop.setLoop(null, null)
    }

    private fun loopRestarted(a: Double) {
        if (released) return
        if (useAudioClock) {
            audio.seek(a)
            audio.play(a)
        } else {
            silent.seek(a)
            silent.play(a)
        }
        audio.syncBga(a, true, true)
    }

    // ---- difficulty switch (live on the play screen, web `selectDifficulty`)

    fun selectDifficulty(slot: Int) {
        if (!prepared || released || slot == diffSlot) return
        pausePlayback()
        resultEmitted = false
        loop.resetRun()
        try {
            val infoJson = loop.selectDifficulty(slot)
            chartInfo = runCatching { json.decodeFromString<ChartInfo>(infoJson) }.getOrNull()
        } catch (t: Throwable) {
            Log.e(TAG, "selectDifficulty failed", t)
            onError("切换难度失败")
            return
        }
        diffSlot = slot
        if (useAudioClock) audio.seek(0.0) else silent.seek(0.0)
        loop.seekTo(0.0)
        _durationSec.value = maxOf(chartInfo?.duration ?: 10.0, audio.trackDurationSec(), 1.0)
        loop.lastSnapshot?.let { pushHud(it) }
        audio.syncBga(0.0, false, true)
    }

    // ---- result

    /** "结算" button: opens the result panel for the current run and pauses playback. */
    fun finishNow() {
        if (!prepared || released) return
        pausePlayback()
        val snap = loop.lastSnapshot ?: return
        handleFinished(snap, forced = true)
    }

    private fun handleFinished(snap: FrameSnapshot, forced: Boolean = false) {
        if (released || resultEmitted) return
        resultEmitted = true
        if (isPlayingNow()) pausePlayback()
        val sc = snap.score
        val settings = settingsProvider()
        val eligible = !settings.autoPlay &&
            abs(settings.playbackSpeed - 1.0) < 0.01 &&
            _loopA.value == null &&
            sc.judgedNotes > 0
        scope.launch {
            var isNewRecord = false
            if (eligible) {
                isNewRecord = try {
                    repo.savePersonalBest(
                        song.id,
                        diffSlot,
                        PersonalBest(
                            achievement = sc.achievement,
                            rank = sc.rank,
                            clearLamp = sc.clearLamp,
                            dxScore = sc.dxScore,
                            maxDxScore = sc.maxDxScore,
                            dxStars = sc.dxStars,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "savePersonalBest failed", t)
                    false
                }
            }
            audio.playResultFanfare(sc.achievement >= 97.0, sc.clearLamp == "AP" || sc.clearLamp == "AP+")
            onFinished(
                ResultPayload(
                    song = song,
                    diffSlot = diffSlot,
                    chartInfo = chartInfo,
                    score = sc,
                    isNewRecord = isNewRecord,
                    autoPlay = settings.autoPlay,
                    playbackSpeed = settings.playbackSpeed,
                    completed = snap.finished && !forced,
                ),
            )
        }
    }

    /** Called when the Result overlay closes (retry / continue). Keeps the engine snapshot. */
    fun consumeResult() {
        resultEmitted = false
    }

    // ---- release

    fun release() {
        if (released) return
        released = true
        settingsJob?.cancel()
        settingsJob = null
        try {
            if (useAudioClock) audio.pause() else silent.pause()
            audio.clearTrack()
            audio.clearBga()
        } catch (_: Throwable) {
        }
        _bgBitmap.value = null
        _playing.value = false
        try {
            loop.release()
        } catch (t: Throwable) {
            Log.w(TAG, "loop.release failed", t)
        }
    }

    /**
     * Local monotonic song clock used when a chart has no playable audio (e.g. a bare maidata.txt
     * import). The web falls back to a WebAudio synth BGM; native keeps the same transport
     * semantics with a silent clock so hitsounds and judging still work.
     */
    private class SilentClock {
        @Volatile var playing: Boolean = false
            private set
        @Volatile private var anchorSec: Double = 0.0
        @Volatile private var anchorMs: Long = 0L
        @Volatile private var rate: Double = 1.0

        fun current(): Double {
            if (!playing) return anchorSec
            val elapsed = (SystemClock.elapsedRealtime() - anchorMs) / 1000.0
            return (anchorSec + elapsed * rate).coerceAtLeast(0.0)
        }

        /** Keeps the current position while changing the practice speed (0.25x–1.5x). */
        fun setRate(newRate: Double) {
            val now = current()
            anchorSec = now
            anchorMs = SystemClock.elapsedRealtime()
            rate = newRate.coerceIn(0.25, 1.5)
        }

        fun play(from: Double?) {
            anchorSec = (from ?: anchorSec).coerceAtLeast(0.0)
            anchorMs = SystemClock.elapsedRealtime()
            playing = true
        }

        fun pause() {
            if (!playing) return
            anchorSec = current()
            playing = false
        }

        fun seek(t: Double) {
            anchorSec = t.coerceAtLeast(0.0)
            anchorMs = SystemClock.elapsedRealtime()
        }
    }

    companion object {
        private const val TAG = "MaiGameSession"
        private const val HUD_INTERVAL_MS = 80L

        /** Speed presets cycled by the `1.00x` button (src/main.ts `speedPresets`). */
        val SPEED_PRESETS = listOf(0.5, 0.75, 1.0, 1.25)

        fun nextSpeedPreset(current: Double): Double {
            val idx = SPEED_PRESETS.indexOfFirst { abs(it - current) < 0.03 }
            return SPEED_PRESETS[(idx + 1) % SPEED_PRESETS.size]
        }
    }
}

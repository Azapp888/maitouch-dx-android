package com.maitouch.dx.audio

import android.content.Context
import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.SoundPool
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.maitouch.dx.data.MediaRoutes
import com.maitouch.dx.data.PlayerSettings
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Native replacement for the WebAudio engine (src/audio.ts) plus the BGA video layer.
 *
 *  • SFX: [SoundPool] pre-loads the 13 official mp3 hitsounds in `assets/sfx/` and maps engine
 *    `SoundEvent` names with the exact gains / thresholds / per-frame dedupe of `playSounds()`.
 *    (`Answer`→answer, `Tap`→tap_perfect, `TapGreat`→tap_great, `TapGood`→tap_good, `Ex`→tap_ex,
 *     `Break`→break_tap+break, `Touch`→touch, `Slide`→slide, `SlideBreak`→slide_break,
 *     `Firework`→touch_hanabi; `Miss` is silent. `track_start` / `all_perfect` are used by the
 *     start & result jingles.) UI ticks that WebAudio synthesised with oscillators reuse the
 *     nearest sample with a pitch/level approximation (SoundPool has no built-in synth).
 *  • BGM: [ExoPlayer] plays local files (imported track.*) or remote URLs. A logical playback
 *    clock (`startedSongTime + elapsed * rate`, same maths as `MaiAudioEngine.getCurrentTime`)
 *    is exposed to the game loop; `setPlaybackSpeed` supports 0.25x–1.5x and `seekTo`/`seek`
 *    back practice seeking / A-B loops.
 *  • Preview: a looping second ExoPlayer plays the 256 KB preview chunk fetched by [RemoteRepo].
 *  • BGA: a third, muted ExoPlayer renders the pv.mp4/webm (or remote video) onto a Surface that
 *    the game screen places behind the transparent circular window of GameSurfaceView
 *    (`syncBga` mirrors `syncBgaVideo`: drift > 0.55 s → hard seek, > 0.08 s → rate nudge ±4%).
 *
 * Threading: ExoPlayer calls are @MainThread (UI / LaunchedEffect). `playSounds`, `isPlaying`
 * and `currentSongTimeSec` are safe to call from the game loop's render thread.
 */
class AudioEngine private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val assets: AssetManager = appContext.assets
    private val mainHandler = Handler(Looper.getMainLooper())

    // ------------------------------------------------------------------ SFX (SoundPool)

    private val sfxLock = Any()
    private var soundPool: SoundPool? = null
    @Volatile private var sfxSampleIds: Map<String, Int> = emptyMap()
    @Volatile private var sfxLoaded: Set<String> = emptySet()
    @Volatile private var sfxVolumes = Volumes()

    /** Mirrors the `settings` Pick in src/audio.ts. */
    data class Volumes(
        val volBgm: Double = 0.75,
        val volAnswer: Double = 0.55,
        val volJudge: Double = 0.85,
        val volSlide: Double = 0.8,
    )

    // ------------------------------------------------------------------ BGM

    private var bgmPlayer: ExoPlayer? = null
    @Volatile private var playbackRate: Double = 1.0
    @Volatile private var anchorSongSec: Double = 0.0
    @Volatile private var anchorRealtimeMs: Long = 0L
    @Volatile private var logicalPlaying: Boolean = false
    @Volatile private var trackDurationSec: Double = 0.0
    @Volatile private var hasTrack: Boolean = false

    // ------------------------------------------------------------------ Preview

    private var previewPlayer: ExoPlayer? = null

    // ------------------------------------------------------------------ BGA

    private var bgaPlayer: ExoPlayer? = null
    private var bgaSurface: android.view.Surface? = null
    @Volatile private var bgaHasSource: Boolean = false
    @Volatile private var bgaVideoWidth: Int = 0
    @Volatile private var bgaVideoHeight: Int = 0
    @Volatile private var showBga: Boolean = true
    private var lastBgaSyncMs: Long = 0L

    // ================================================================== SFX API

    /** Loads the 13 hitsounds from `assets/sfx/` (all mp3, idempotent). */
    fun preloadSfx() {
        synchronized(sfxLock) {
            if (soundPool != null) return
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val pool = SoundPool.Builder().setMaxStreams(32).setAudioAttributes(attrs).build()
            val ids = HashMap<String, Int>()
            val reverse = HashMap<Int, String>()
            pool.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) {
                    val key = reverse[sampleId] ?: return@setOnLoadCompleteListener
                    sfxLoaded = sfxLoaded + key
                }
            }
            for (key in SFX_KEYS) {
                val id = loadSample(pool, key)
                if (id != 0) {
                    ids[key] = id
                    reverse[id] = key
                }
            }
            soundPool = pool
            sfxSampleIds = ids
        }
    }

    private fun loadSample(pool: SoundPool, key: String): Int {
        val path = "sfx/$key.mp3"
        return try {
            // openFd requires an uncompressed asset (mp3 is in aapt2's default no-compress list).
            pool.load(assets.openFd(path), 1)
        } catch (e: Throwable) {
            try {
                // Fallback for compressed assets: copy to cache once and load by file path.
                val cached = File(appContext.cacheDir, "sfx_cache/$key.mp3")
                if (!cached.isFile || cached.length() == 0L) {
                    cached.parentFile?.mkdirs()
                    assets.open(path).use { input -> cached.outputStream().use { input.copyTo(it) } }
                }
                pool.load(cached.absolutePath, 1)
            } catch (e2: Throwable) {
                Log.w(TAG, "sfx load failed: $path", e2)
                0
            }
        }
    }

    private fun playSample(key: String, gain: Double, rate: Float = 1f): Boolean {
        val pool = soundPool ?: return false
        val id = sfxSampleIds[key] ?: return false
        // No "loaded" gate: SoundPool.play() returns 0 while a sample is still decoding, which
        // avoids any race between the load callback and the reverse id map above.
        val volume = gain.coerceIn(0.0, 1.0).toFloat()
        return try {
            pool.play(id, volume, volume, 1, 0, rate.coerceIn(0.5f, 2.0f)) != 0
        } catch (e: Throwable) {
            false
        }
    }

    /** Mirrors `updateVolumes(settings)` + playback speed + show_bga flag. */
    fun applySettings(settings: PlayerSettings) {
        updateVolumes(settings)
        val visibilityChanged = showBga != settings.showBga
        showBga = settings.showBga
        if (isMainThread()) {
            setPlaybackSpeed(settings.playbackSpeed)
            if (visibilityChanged) applyBgaVisibility()
        } else {
            playbackRate = settings.playbackSpeed.coerceIn(MIN_SPEED, MAX_SPEED)
            if (visibilityChanged) mainHandler.post { applyBgaVisibility() }
        }
    }

    /** show_bga=false hides the BGA layer by detaching its Surface (web: video.hidden). */
    private fun applyBgaVisibility() {
        val p = bgaPlayer ?: return
        try {
            if (showBga) {
                bgaSurface?.let { p.setVideoSurface(it) }
            } else {
                p.clearVideoSurface()
                if (p.playWhenReady) p.pause()
            }
        } catch (_: Throwable) {
        }
    }

    /** Re-evaluates the BGA surface right after the host Surface is (re)created. */
    private fun syncBgaSurface(p: ExoPlayer) {
        val s = bgaSurface
        if (s != null && showBga) p.setVideoSurface(s) else p.clearVideoSurface()
    }

    fun updateVolumes(settings: PlayerSettings) {
        val v = Volumes(
            volBgm = settings.volBgm,
            volAnswer = settings.volAnswer,
            volJudge = settings.volJudge,
            volSlide = settings.volSlide,
        )
        sfxVolumes = v
        if (isMainThread()) {
            bgmPlayer?.volume = v.volBgm.toFloat().coerceIn(0f, 1f)
        } else {
            mainHandler.post { bgmPlayer?.volume = v.volBgm.toFloat().coerceIn(0f, 1f) }
        }
    }

    /**
     * Port of `playSounds(events)`: dedupes events within one frame and plays samples with the
     * web gains. [events] are engine SoundEvent names (Tap / TapGreat / TapGood / Ex / Break /
     * Answer / Touch / Slide / SlideBreak / Firework / Miss). Safe from the render thread.
     */
    fun playSounds(events: List<String>) {
        if (events.isEmpty()) return
        val v = sfxVolumes
        val seen = HashSet<String>(events.size)
        for (ev in events) {
            if (!seen.add(ev)) continue
            when (ev) {
                "Answer" -> if (v.volAnswer > 0.01) playSample("answer", v.volAnswer * 0.72)
                "Tap" -> if (v.volJudge > 0.01) playSample("tap_perfect", v.volJudge * 0.85)
                "TapGreat" -> if (v.volJudge > 0.01) playSample("tap_great", v.volJudge * 0.82)
                "TapGood" -> if (v.volJudge > 0.01) playSample("tap_good", v.volJudge * 0.80)
                "Ex" -> if (v.volJudge > 0.01) playSample("tap_ex", v.volJudge * 0.90)
                "Break" -> if (v.volJudge > 0.01) {
                    playSample("break_tap", v.volJudge * 0.95)
                    playSample("break", v.volJudge * 0.95)
                }
                "Touch" -> if (v.volJudge > 0.01) playSample("touch", v.volJudge * 0.85)
                "Slide" -> if (v.volSlide > 0.01) playSample("slide", v.volSlide * 0.82)
                "SlideBreak" -> if (v.volSlide > 0.01) playSample("slide_break", v.volSlide * 0.92)
                "Firework" -> if (v.volJudge > 0.01) playSample("touch_hanabi", v.volJudge * 0.78)
                "Miss" -> Unit // silent, same as web
                else -> Unit
            }
        }
    }

    /** UI tick: the web synth is a short 1180→1680 Hz blip; `answer` at low gain is the closest sample. */
    fun playUiTick() {
        if (!isMainThread()) { mainHandler.post { playUiTick() }; return }
        playSample("answer", 0.22)
    }

    /** UI difficulty change: pitched tap chosen so Lv slots rise like the web's C5..B5 scale. */
    fun playUiDiff(slot: Int) {
        if (!isMainThread()) { mainHandler.post { playUiDiff(slot) }; return }
        val rate = when (slot) {
            2 -> 0.66f
            3 -> 0.74f
            4 -> 0.84f
            5 -> 1.00f
            6 -> 1.26f
            else -> 0.90f
        }
        playSample("tap_good", 0.30, rate)
    }

    /** Song select decide jingle (web: bright C-major arpeggio). Uses the rising `track_start` sample. */
    fun playUiDecide() {
        if (!isMainThread()) { mainHandler.post { playUiDecide() }; return }
        if (!playSample("track_start", 0.55)) playSample("tap_ex", 0.6)
    }

    fun playTrackStart() {
        if (!isMainThread()) { mainHandler.post { playTrackStart() }; return }
        if (!playSample("track_start", 0.78)) playSample("tap_ex", 0.7)
    }

    /** `playResultFanfare(isHighRank, isAllPerfect)`: AP/AP+ → all_perfect.mp3, otherwise `track_start`. */
    fun playResultFanfare(isHighRank: Boolean, isAllPerfect: Boolean = false) {
        if (!isMainThread()) { mainHandler.post { playResultFanfare(isHighRank, isAllPerfect) }; return }
        if (isAllPerfect && playSample("all_perfect", 0.85)) return
        if (isHighRank) {
            if (!playSample("track_start", 0.70)) playSample("tap_ex", 0.7)
        } else {
            if (!playSample("track_start", 0.45)) playSample("tap_good", 0.6)
        }
    }

    // ================================================================== BGM API

    /**
     * Remote media (audio + BGA) goes through [DefaultHttpDataSource] with the browser UA:
     * the original CN route (`pan.MiaM1ku.cn`) 403s ExoPlayer's default User-Agent. Local file
     * URIs still work because [DefaultDataSource] wraps the http factory.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun browserMediaSourceFactory(): MediaSource.Factory {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(MediaRoutes.BROWSER_UA)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
        return DefaultMediaSourceFactory(DefaultDataSource.Factory(appContext, http))
    }

    @MainThread
    private fun ensureBgmPlayer(): ExoPlayer? {
        if (!isMainThread()) return null
        bgmPlayer?.let { return it }
        return try {
            val attrs = androidx.media3.common.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build()
            val player = ExoPlayer.Builder(appContext)
                .setMediaSourceFactory(browserMediaSourceFactory())
                .setAudioAttributes(attrs, /* handleAudioFocus = */ true)
                .setHandleAudioBecomingNoisy(true)
                .build()
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        val d = player.duration
                        if (d != C.TIME_UNSET && d > 0) trackDurationSec = d / 1000.0
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.w(TAG, "BGM playback error: ${error.errorCodeName} ${error.message}")
                }
            })
            player.volume = sfxVolumes.volBgm.toFloat().coerceIn(0f, 1f)
            player.setPlaybackSpeed(playbackRate.toFloat())
            bgmPlayer = player
            player
        } catch (e: Throwable) {
            Log.e(TAG, "Unable to create BGM player", e)
            null
        }
    }

    /**
     * Loads a track from a local file path or an http(s) URL. Passing null/blank clears it.
     * Returns true when a media item was queued.
     */
    @MainThread
    fun loadTrack(source: String?): Boolean {
        if (!isMainThread()) { mainHandler.post { loadTrack(source) }; return false }
        logicalPlaying = false
        anchorSongSec = 0.0
        trackDurationSec = 0.0
        hasTrack = false
        if (source.isNullOrBlank()) {
            // Do not lazily create a player just to clear it (e.g. after release()).
            bgmPlayer?.let { it.stop(); it.clearMediaItems() }
            return false
        }
        val player = ensureBgmPlayer() ?: return false
        val uri = sourceToUri(source) ?: return false
        return try {
            player.setMediaItem(MediaItem.fromUri(uri))
            player.setPlaybackSpeed(playbackRate.toFloat())
            player.volume = sfxVolumes.volBgm.toFloat().coerceIn(0f, 1f)
            player.prepare()
            hasTrack = true
            true
        } catch (e: Throwable) {
            Log.w(TAG, "loadTrack failed: $source", e)
            false
        }
    }

    fun clearTrack() {
        if (!isMainThread()) { mainHandler.post { clearTrack() }; return }
        logicalPlaying = false
        anchorSongSec = 0.0
        trackDurationSec = 0.0
        hasTrack = false
        bgmPlayer?.let { it.stop(); it.clearMediaItems() }
    }

    /** Starts (or resumes) playback at [fromSongTime] (seconds) or at the paused position. */
    fun play(fromSongTime: Double? = null) {
        if (!isMainThread()) { mainHandler.post { play(fromSongTime) }; return }
        val target = (fromSongTime ?: anchorSongSec).coerceAtLeast(0.0)
        anchorSongSec = target
        anchorRealtimeMs = SystemClock.elapsedRealtime()
        logicalPlaying = true
        val player = bgmPlayer ?: return
        try {
            if (hasTrack) {
                player.seekTo((target * 1000.0).roundToLong())
                player.setPlaybackSpeed(playbackRate.toFloat())
                player.play()
            }
        } catch (e: Throwable) {
            Log.w(TAG, "BGM play failed", e)
        }
    }

    fun pause() {
        if (!isMainThread()) { mainHandler.post { pause() }; return }
        if (!logicalPlaying) return
        anchorSongSec = currentSongTimeSec()
        logicalPlaying = false
        try {
            bgmPlayer?.pause()
        } catch (_: Throwable) {
        }
    }

    /** Seeks the song clock (and the ExoPlayer position) to [songTimeSec]; keeps playing state. */
    fun seek(songTimeSec: Double) {
        if (!isMainThread()) { mainHandler.post { seek(songTimeSec) }; return }
        val t = songTimeSec.coerceAtLeast(0.0)
        anchorSongSec = t
        anchorRealtimeMs = SystemClock.elapsedRealtime()
        try {
            bgmPlayer?.seekTo((t * 1000.0).roundToLong())
        } catch (_: Throwable) {
        }
    }

    /** 0.25x–1.5x (the UI slider range); keeps the current position while re-anchoring the clock. */
    fun setPlaybackSpeed(rate: Double) {
        if (!isMainThread()) { mainHandler.post { setPlaybackSpeed(rate) }; return }
        val clamped = rate.coerceIn(MIN_SPEED, MAX_SPEED)
        if (abs(clamped - playbackRate) < 1e-4) return
        val current = currentSongTimeSec()
        playbackRate = clamped
        anchorSongSec = current
        anchorRealtimeMs = SystemClock.elapsedRealtime()
        try {
            bgmPlayer?.setPlaybackSpeed(clamped.toFloat())
        } catch (_: Throwable) {
        }
    }

    val isPlaying: Boolean get() = logicalPlaying

    val currentPlaybackRate: Double get() = playbackRate

    /** Logical song clock in seconds — identical maths to `MaiAudioEngine.getCurrentTime`. */
    fun currentSongTimeSec(): Double {
        if (!logicalPlaying) return anchorSongSec
        val elapsed = (SystemClock.elapsedRealtime() - anchorRealtimeMs) / 1000.0
        return (anchorSongSec + elapsed * playbackRate).coerceAtLeast(0.0)
    }

    fun trackDurationSec(): Double = trackDurationSec

    fun hasLoadedTrack(): Boolean = hasTrack

    // ================================================================== Preview API

    @MainThread
    private fun ensurePreviewPlayer(): ExoPlayer? {
        if (!isMainThread()) return null
        previewPlayer?.let { return it }
        return try {
            val attrs = androidx.media3.common.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build()
            val player = ExoPlayer.Builder(appContext).setAudioAttributes(attrs, false).build()
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.volume = PREVIEW_VOLUME
            previewPlayer = player
            player
        } catch (e: Throwable) {
            Log.w(TAG, "Unable to create preview player", e)
            null
        }
    }

    /** Plays the cached chorus chunk in a loop at 45% volume (web: previewAudio.volume = 0.45). */
    @MainThread
    fun playPreviewFile(file: File) {
        if (!isMainThread()) { mainHandler.post { playPreviewFile(file) }; return }
        if (!file.isFile || file.length() == 0L) return
        val player = ensurePreviewPlayer() ?: return
        try {
            player.stop()
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.volume = PREVIEW_VOLUME
            player.prepare()
            player.play()
        } catch (e: Throwable) {
            Log.w(TAG, "preview play failed", e)
        }
    }

    @MainThread
    fun stopPreview() {
        if (!isMainThread()) { mainHandler.post { stopPreview() }; return }
        previewPlayer?.let {
            try {
                it.stop()
                it.clearMediaItems()
            } catch (_: Throwable) {
            }
        }
    }

    // ================================================================== BGA API

    /** Binds (or unbinds with null) the Surface the BGA video should render into. */
    fun bindBgaSurface(surface: android.view.Surface?) {
        if (!isMainThread()) { mainHandler.post { bindBgaSurface(surface) }; return }
        bgaSurface = surface
        try {
            val p = bgaPlayer
            if (p != null) {
                if (surface == null) p.clearVideoSurface() else syncBgaSurface(p)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "bindBgaSurface failed", e)
        }
    }

    @MainThread
    private fun ensureBgaPlayer(): ExoPlayer? {
        if (!isMainThread()) return null
        bgaPlayer?.let { return it }
        return try {
            val player = ExoPlayer.Builder(appContext)
                .setMediaSourceFactory(browserMediaSourceFactory())
                .build()
            player.volume = 0f // the web <video muted>
            player.repeatMode = Player.REPEAT_MODE_OFF
            player.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    bgaVideoWidth = videoSize.width
                    bgaVideoHeight = videoSize.height
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.w(TAG, "BGA playback error: ${error.errorCodeName} ${error.message}")
                }
            })
            syncBgaSurface(player)
            bgaPlayer = player
            player
        } catch (e: Throwable) {
            Log.e(TAG, "Unable to create BGA player", e)
            null
        }
    }

    /** Loads the BGA video (local pv.* path or remote URL). null/blank clears it. */
    @MainThread
    fun loadBga(source: String?): Boolean {
        if (!isMainThread()) { mainHandler.post { loadBga(source) }; return false }
        bgaHasSource = false
        bgaVideoWidth = 0
        bgaVideoHeight = 0
        lastBgaSyncMs = 0L
        if (source.isNullOrBlank()) {
            // Do not lazily create a player just to clear it (e.g. after release()).
            bgaPlayer?.let { it.stop(); it.clearMediaItems() }
            return false
        }
        val player = ensureBgaPlayer() ?: return false
        val uri = sourceToUri(source) ?: return false
        return try {
            player.stop()
            player.setMediaItem(MediaItem.fromUri(uri))
            player.volume = 0f
            player.prepare()
            bgaHasSource = true
            true
        } catch (e: Throwable) {
            Log.w(TAG, "loadBga failed: $source", e)
            false
        }
    }

    fun clearBga() = loadBga(null)

    /** Width/height of the decoded BGA stream, or null until known (used for center-crop sizing). */
    fun bgaAspectRatio(): Float? {
        val w = bgaVideoWidth
        val h = bgaVideoHeight
        return if (w > 0 && h > 0) w.toFloat() / h.toFloat() else null
    }

    fun hasBgaVideo(): Boolean = bgaHasSource

    /**
     * Keeps the BGA video in sync with the song clock — direct port of `syncBgaVideo`:
     * at most one adjustment per 250 ms while playing, hard seek when force / |drift| > 0.55 s,
     * ±4 % playback-rate nudging for 0.08 s < |drift| ≤ 0.55 s, exact base rate otherwise;
     * when paused, hard seek only on force or |drift| > 0.12 s. Call on the main thread.
     */
    @MainThread
    fun syncBga(songTimeSec: Double, playing: Boolean, force: Boolean = false) {
        if (!isMainThread()) return
        val p = bgaPlayer
        if (p == null || !bgaHasSource || !showBga) {
            if (p != null && p.playWhenReady) p.pause()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (!force && playing && now - lastBgaSyncMs < BGA_SYNC_INTERVAL_MS) return
        lastBgaSyncMs = now

        val baseRate = playbackRate
        val ready = p.playbackState == Player.STATE_READY
        val posSec = p.currentPosition / 1000.0
        try {
            if (playing) {
                if (!p.playWhenReady && (ready || p.playbackState == Player.STATE_BUFFERING)) {
                    p.play()
                }
                if (ready) {
                    val drift = posSec - songTimeSec
                    if (force || abs(drift) > 0.55) {
                        p.seekTo((songTimeSec.coerceAtLeast(0.0) * 1000.0).roundToLong())
                        p.setPlaybackSpeed(baseRate.toFloat())
                    } else if (abs(drift) > 0.08) {
                        val target = (baseRate * (if (drift > 0) 0.96 else 1.04)).coerceIn(MIN_SPEED, MAX_SPEED)
                        if (abs(p.playbackParameters.speed - target) > 0.005) p.setPlaybackSpeed(target.toFloat())
                    } else {
                        p.setPlaybackSpeed(baseRate.toFloat())
                    }
                }
            } else {
                if (p.playWhenReady) p.pause()
                p.setPlaybackSpeed(baseRate.toFloat())
                if (ready && (force || abs(posSec - songTimeSec) > 0.12)) {
                    p.seekTo((songTimeSec.coerceAtLeast(0.0) * 1000.0).roundToLong())
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "syncBga failed", e)
        }
    }

    // ================================================================== helpers / lifecycle

    private fun sourceToUri(source: String): Uri? {
        val s = source.trim()
        if (s.isEmpty()) return null
        return when {
            s.startsWith("http://", true) || s.startsWith("https://", true) ||
                s.startsWith("content://", true) || s.startsWith("file://", true) ||
                s.startsWith("asset://", true) -> Uri.parse(s)

            else -> Uri.fromFile(File(s))
        }
    }

    private fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    /** Releases every player. Safe to call from the main thread (Activity/ViewModel onCleared). */
    fun release() {
        if (!isMainThread()) { mainHandler.post { release() }; return }
        runCatching { previewPlayer?.release() }
        previewPlayer = null
        runCatching { bgaPlayer?.release() }
        bgaPlayer = null
        bgaHasSource = false
        bgaSurface = null
        runCatching { bgmPlayer?.release() }
        bgmPlayer = null
        logicalPlaying = false
        synchronized(sfxLock) {
            runCatching { soundPool?.release() }
            soundPool = null
            sfxSampleIds = emptyMap()
            sfxLoaded = emptySet()
        }
    }

    companion object {
        private const val TAG = "MaiAudio"
        private const val MIN_SPEED = 0.25
        private const val MAX_SPEED = 1.5
        private const val PREVIEW_VOLUME = 0.45f
        private const val BGA_SYNC_INTERVAL_MS = 250L

        /** SFX_KEYS in src/audio.ts (13 official hitsounds shipped in assets/sfx/). */
        val SFX_KEYS: List<String> = listOf(
            "answer", "tap_perfect", "tap_great", "tap_good", "tap_ex", "break", "break_tap",
            "slide", "slide_break", "touch", "touch_hanabi", "track_start", "all_perfect",
        )

        @Volatile
        private var INSTANCE: AudioEngine? = null

        fun get(context: Context): AudioEngine =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: AudioEngine(context.applicationContext).also { INSTANCE = it }
            }
    }
}

package com.maitouch.dx.ui

import android.content.Context
import android.graphics.Matrix
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.util.AttributeSet
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maitouch.dx.data.LibrarySong
import com.maitouch.dx.data.PlayerSettings
import com.maitouch.dx.data.SongLevelEntry
import com.maitouch.dx.game.GameSurfaceView
import com.maitouch.dx.game.BgaFrameCapture
import com.maitouch.dx.game.ViewportMapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * BGA layer host: an aspect-correct [SurfaceView] kept *inside* the playfield column, fully
 * behind the opaque [GameSurfaceView]. ExoPlayer renders the PV into this surface;
 * [com.maitouch.dx.game.BgaFrameCapture] reads each frame back with PixelCopy and MaiRenderer
 * draws it centre-cropped inside the 1.125R circular glass window of its own opaque surface.
 *
 * This replaces the old "transparent hole + BGA SurfaceView behind the window" scheme: on
 * Android 12 the surface behind the window is never visible through a hole punched in the
 * window content (the opaque window background covers it), while the 16:9 surface rect leaked
 * over the side HUD rails whenever it was wider than the playfield column. The capture surface
 * never leaves the playfield box, so nothing can leak, and the playfield surface is fully opaque
 * in every mode (no translucent compositing, no z-order tricks).
 */
class BgaSurfaceHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    val surfaceView = SurfaceView(context)
    private var capture: BgaFrameCapture? = null

    var mapper: ViewportMapper? = null

    /** Video width/height ratio; defaults to 16:9 until ExoPlayer reports the real stream size. */
    var aspectProvider: () -> Float = { 16f / 9f }
    var onSurfaceAvailable: ((android.view.Surface?) -> Unit)? = null

    /** Latest captured video frame (null until the first PixelCopy succeeds). */
    val frame: Bitmap?
        get() = capture?.frame

    private var lastVersion = Int.MIN_VALUE
    private var lastAspect = 0f

    private val callback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            android.util.Log.i("MaiBgaHost", "surfaceCreated host=${System.identityHashCode(this@BgaSurfaceHost)} cap=${capture != null}")
            if (capture == null) {
                capture = try {
                    BgaFrameCapture(surfaceView).also { it.start() }
                } catch (t: Throwable) {
                    android.util.Log.w("MaiBgaHost", "BGA frame capture unavailable", t)
                    null
                }
            }
            onSurfaceAvailable?.invoke(holder.surface)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            onSurfaceAvailable?.invoke(null)
            capture?.release()
            capture = null
        }
    }

    init {
        setWillNotDraw(true)
        clipChildren = true
        surfaceView.holder.addCallback(callback)
        surfaceView.holder.setFormat(PixelFormat.TRANSLUCENT)
        surfaceView.isClickable = false
        surfaceView.isFocusable = false
        surfaceView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(surfaceView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        position(force = true)
    }

    override fun onDetachedFromWindow() {
        onSurfaceAvailable?.invoke(null)
        capture?.release()
        capture = null
        super.onDetachedFromWindow()
    }

    /** Called from the 10 Hz tick (and layout) to follow mapper / video-aspect changes. */
    fun refresh() = position(force = false)

    private fun position(force: Boolean) {
        val m = mapper ?: return
        val scale = if (m.densityScale > 0f) m.densityScale else 1f
        val aspect = aspectProvider().let { if (it.isFinite() && it > 0.1f) it else 16f / 9f }.coerceIn(0.25f, 4f)
        val hostW = width
        val hostH = height
        if (hostW <= 0 || hostH <= 0) return
        val version = m.version
        if (!force && version == lastVersion && aspect == lastAspect) return
        lastVersion = version
        lastAspect = aspect
        // Capture surface = largest aspect-correct rect (capped at CAPTURE_WIDTH px) that fits in
        // the playfield column, centred on the circle. Hidden behind the opaque GameSurfaceView.
        var w = minOf(hostW, CAPTURE_WIDTH)
        var h = (w / aspect).roundToInt()
        if (h > hostH) {
            h = hostH
            w = (h * aspect).roundToInt()
        }
        w = w.coerceAtLeast(2)
        h = h.coerceAtLeast(2)
        val cx = m.centerX * scale
        val cy = m.centerY * scale
        val l = (cx - w / 2f).roundToInt().coerceIn(0, (hostW - w).coerceAtLeast(0))
        val t = (cy - h / 2f).roundToInt().coerceIn(0, (hostH - h).coerceAtLeast(0))
        if (surfaceView.width == w && surfaceView.height == h && surfaceView.left == l && surfaceView.top == t) return
        surfaceView.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        surfaceView.layout(l, t, l + w, t + h)
    }

    private companion object {
        /** Capture resolution cap (px, long side): 960 px is plenty for the 1.125R circle. */
        const val CAPTURE_WIDTH = 960
    }
}
/**
 * Play screen = GameSurfaceView (Skia playfield via AndroidView) + Compose HUD.
 *
 * Layout (Impeccable pass):
 *  - landscape / tablet: a three-column console — left "status rail" (song, live score, combo/DX,
 *    difficulty pills), centre playfield (BGA + Skia surface, untouched), right "transport rail"
 *    (progress, play/pause + restart, A-B loop, speed, AUTO, 结算). Both rails scroll on short
 *    screens so controls never get clipped.
 *  - portrait phone: compact status header on top (nav + title + score + combo/DX + difficulty),
 *    playfield in the middle, transport card at the bottom.
 *  - overlays (loading / load error) fade in over the playfield instead of popping; the
 *    tap-to-start / paused call-to-action lives in the HUD rails ([StartPrompt]) so it stays
 *    visible above the z-ordered playfield surface in every state.
 *
 * Top HUD: back to select, song title / artist / BPM, live rank + achievement + FAST·LATE
 * (tap the score panel to cycle the centre display like the web), DX score, difficulty pills.
 * Bottom HUD: progress slider (time / duration), play-pause, restart, A-B loop, speed cycle,
 * AutoPlay toggle, 结算.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GameScreen(
    session: GameSession,
    active: Boolean,
    onExit: () -> Unit,
    onOpenSettings: () -> Unit,
    onShowResult: () -> Unit,
    onCycleCenterDisplay: () -> Unit,
    onUpdateSettings: ((PlayerSettings) -> PlayerSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hud by session.hud.collectAsStateWithLifecycle()
    val playing by session.playing.collectAsStateWithLifecycle()
    val loading by session.loading.collectAsStateWithLifecycle()
    val ready by session.ready.collectAsStateWithLifecycle()
    val error by session.error.collectAsStateWithLifecycle()
    val loopA by session.loopA.collectAsStateWithLifecycle()
    val loopB by session.loopB.collectAsStateWithLifecycle()
    val speed by session.speed.collectAsStateWithLifecycle()
    val autoPlay by session.autoPlay.collectAsStateWithLifecycle()
    val duration by session.durationSec.collectAsStateWithLifecycle()
    val hasAudio by session.hasPlayableAudio.collectAsStateWithLifecycle()

    val surfaceRef = remember { mutableStateOf<GameSurfaceView?>(null) }
    val hostRef = remember { mutableStateOf<BgaSurfaceHost?>(null) }
    var diffSlot by remember(session) { mutableIntStateOf(session.diffSlot) }
    var seekValue by remember { mutableStateOf<Float?>(null) }

    // Render thread lifecycle: only while the playfield is the visible, active layer.
    LaunchedEffect(active, ready) {
        val v = surfaceRef.value
        if (v != null) {
            if (active) v.onResume() else v.onPause()
        }
    }
    DisposableEffect(session) {
        onDispose {
            hostRef.value?.onSurfaceAvailable?.invoke(null)
            surfaceRef.value?.onDestroy()
            surfaceRef.value = null
            hostRef.value = null
        }
    }
    // 10 Hz main-thread tick: keeps the BGA video locked to the song clock + hole geometry refresh.
    LaunchedEffect(session, active) {
        while (isActive) {
            delay(100)
            if (active) {
                session.onTick()
                hostRef.value?.refresh()
            }
        }
    }

    val song = session.song
    val info = session.chartInfo
    val title = info?.title?.takeIf { it.isNotBlank() } ?: song.title
    val artist = info?.artist?.takeIf { it.isNotBlank() } ?: song.artist
    val bpm = info?.bpm?.takeIf { it > 0.0 } ?: song.bpm
    val levelEntry: SongLevelEntry? = song.level(diffSlot) ?: song.levels.firstOrNull { it.slot == diffSlot }
    val maxDx = hud.maxDxScore.takeIf { it > 0 } ?: (session.chartInfo?.maxDxScore ?: 0)

    val topHud: @Composable (Boolean) -> Unit = { compact ->
        GameTopHud(
            session = session,
            song = song,
            title = title,
            artist = artist,
            bpm = bpm,
            levelEntry = levelEntry,
            diffSlot = diffSlot,
            hud = hud,
            maxDxScore = maxDx,
            hasAudio = hasAudio,
            compact = compact,
            ready = ready,
            playing = playing,
            loading = loading,
            error = error,
            onStart = { session.startPlayback() },
            onExit = onExit,
            onOpenSettings = onOpenSettings,
            onCycleCenterDisplay = onCycleCenterDisplay,
            onSelectDifficulty = { slot ->
                if (slot != diffSlot) {
                    session.selectDifficulty(slot)
                    diffSlot = session.diffSlot
                }
            },
        )
    }
    val bottomHud: @Composable (Boolean) -> Unit = { compact ->
        GameBottomHud(
            session = session,
            playing = playing,
            ready = ready,
            error = error,
            loopA = loopA,
            loopB = loopB,
            speed = speed,
            autoPlay = autoPlay,
            hudTimeSec = hud.timeSec,
            hudDurationSec = hud.durationSec,
            duration = duration,
            seekValue = seekValue,
            onSeekValue = { seekValue = it },
            compact = compact,
            onShowResult = onShowResult,
            onUpdateSettings = onUpdateSettings,
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaiColors.BgDeep)
            .safeDrawingPadding(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val landscape = maxWidth > maxHeight * 1.15f
            if (landscape) {
                val leftWidth = if (maxWidth >= 1000.dp) 252.dp else 228.dp
                val rightWidth = if (maxWidth >= 1000.dp) 280.dp else 256.dp
                // Draw order matters for the BGA video surface: a SurfaceView's surface (and the
                // window hole it punches) is NOT clipped to its parent. The 16:9 video surface is
                // wider than the middle playfield column, so the two side rails are drawn AFTER
                // the playfield with opaque backdrops — they cover the strip outside the playfield
                // column completely, leaving the video visible only inside the 1.125R circle.
                Box(modifier = Modifier.fillMaxSize()) {
                    GameLayerBox(
                        session = session,
                        active = active,
                        hostRef = hostRef,
                        surfaceRef = surfaceRef,
                        hud = hud,
                        loading = loading,
                        ready = ready,
                        playing = playing,
                        error = error,
                        onExit = onExit,
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth()
                            .padding(start = leftWidth, end = rightWidth),
                    )
                    Row(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .width(leftWidth)
                                .fillMaxHeight()
                                .background(MaiColors.BgDeep)
                                .verticalScroll(rememberScrollState())
                                .padding(start = MaiSpace.md, top = MaiSpace.md, bottom = MaiSpace.md, end = MaiSpace.xs),
                        ) {
                            GlassPanel(
                                modifier = Modifier.fillMaxWidth(),
                                corner = MaiRadius.lg,
                                tint = MaiColors.Panel.copy(alpha = 0.80f),
                                contentPadding = PaddingValues(MaiSpace.md),
                            ) {
                                topHud(true)
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Column(
                            modifier = Modifier
                                .width(rightWidth)
                                .fillMaxHeight()
                                .background(MaiColors.BgDeep)
                                .verticalScroll(rememberScrollState())
                                .padding(start = MaiSpace.xs, top = MaiSpace.md, bottom = MaiSpace.md, end = MaiSpace.md),
                        ) {
                            GlassPanel(
                                modifier = Modifier.fillMaxWidth(),
                                corner = MaiRadius.lg,
                                tint = MaiColors.Panel.copy(alpha = 0.80f),
                                contentPadding = PaddingValues(MaiSpace.md),
                            ) {
                                bottomHud(true)
                            }
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = MaiSpace.md, vertical = MaiSpace.sm)) {
                        topHud(false)
                    }
                    GameLayerBox(
                        session = session,
                        active = active,
                        hostRef = hostRef,
                        surfaceRef = surfaceRef,
                        hud = hud,
                        loading = loading,
                        ready = ready,
                        playing = playing,
                        error = error,
                        onExit = onExit,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    GlassPanel(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = MaiSpace.md, vertical = MaiSpace.sm),
                        corner = MaiRadius.lg,
                        tint = MaiColors.Panel.copy(alpha = 0.84f),
                        contentPadding = PaddingValues(MaiSpace.md),
                    ) {
                        bottomHud(false)
                    }
                }
            }
        }
    }
}

@Composable
private fun GameLayerBox(
    session: GameSession,
    active: Boolean,
    hostRef: androidx.compose.runtime.MutableState<BgaSurfaceHost?>,
    surfaceRef: androidx.compose.runtime.MutableState<GameSurfaceView?>,
    hud: HudState,
    loading: Boolean,
    ready: Boolean,
    playing: Boolean,
    error: String?,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        // SurfaceViews are only created once the chart is ready, so the BGA mode (video surface
        // vs. decoded jacket bitmap) is decided with the final media state.
        if (ready) {
            // (1) BGA video SurfaceView — regular z-order, behind the window, shows through the hole.
            if (session.audio.hasBgaVideo()) {
                AndroidView(
                    factory = { ctx ->
                        BgaSurfaceHost(ctx).apply {
                            mapper = session.mapper
                            aspectProvider = { session.audio.bgaAspectRatio() ?: (16f / 9f) }
                            onSurfaceAvailable = { surface -> session.audio.bindBgaSurface(surface) }
                            hostRef.value = this
                        }
                    },
                    modifier = Modifier.matchParentSize(),
                    update = { host ->
                        host.mapper = session.mapper
                        host.refresh()
                    },
                )
            }
            // (2) GameSurfaceView — media overlay + translucent; opaque housing with a 1.125R hole.
            //     The playfield surface is fully opaque in every mode; the BGA video frames are
            //     captured from the host surface (PixelCopy) and drawn by the renderer centre-
            //     cropped inside the 1.125R glass window (jacket bitmap when there is no PV).
            AndroidView(
                factory = { ctx ->
                    val videoMode = session.audio.hasBgaVideo()
                    GameSurfaceView(ctx).apply {
                        setTransparentHole(false)
                        if (videoMode) {
                            setBgaFrameProvider { hostRef.value?.frame }
                        } else {
                            setBgaFrameProvider { session.bgBitmap.value }
                        }
                        setShowKeyHints(false)
                        attach(session.loop)
                        surfaceRef.value = this
                        if (active) onResume() else onPause()
                    }
                },
                modifier = Modifier.matchParentSize(),
                update = { _ -> /* settings / loop flow through the session */ },
            )
        }

        // (3) Loading scrim — custom loading state on the ink canvas.
        AnimatedVisibility(
            visible = loading,
            modifier = Modifier.fillMaxSize(),
            enter = fadeIn(tween(MaiMotion.Standard)),
            exit = fadeOut(tween(MaiMotion.Standard)),
        ) {
            Box(
                modifier = Modifier.fillMaxSize().background(MaiColors.BgDeep.copy(alpha = 0.88f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(MaiSpace.md)) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaiColors.Cyan, strokeWidth = 2.5.dp, modifier = Modifier.size(34.dp))
                    }
                    Text("LOADING CHART DATA…", color = MaiColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Text("解析谱面 · 准备音频与 BGA", color = MaiColors.TextDim, fontSize = 12.sp)
                }
            }
        }

        // (4) Load error — actionable card instead of a bare red line.
        AnimatedVisibility(
            visible = error != null && !ready,
            modifier = Modifier.fillMaxSize(),
            enter = fadeIn(tween(MaiMotion.Standard)),
            exit = fadeOut(tween(MaiMotion.Standard)),
        ) {
            Box(
                modifier = Modifier.fillMaxSize().background(MaiColors.BgDeep.copy(alpha = 0.92f)),
                contentAlignment = Alignment.Center,
            ) {
                GlassPanel(
                    modifier = Modifier.padding(horizontal = MaiSpace.xxl).widthIn(max = 520.dp),
                    corner = MaiRadius.xl,
                    tint = MaiColors.Panel.copy(alpha = 0.95f),
                    contentPadding = PaddingValues(MaiSpace.xl),
                    borderColor = MaiColors.Red.copy(alpha = 0.35f),
                    elevation = 20.dp,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(MaiSpace.sm),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(50))
                                .background(MaiColors.Red.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("!", color = MaiColors.Red, fontSize = 20.sp, fontWeight = FontWeight.Black)
                        }
                        Text("无法开始演奏", color = MaiColors.Red, fontSize = 18.sp, fontWeight = FontWeight.Black)
                        Text(error ?: "", color = MaiColors.Text, fontSize = 13.sp, textAlign = TextAlign.Center)
                        Text(
                            "请检查设置里的「远端曲库地址」，或回到选歌界面导入本地谱面（.zip / maidata.txt）。",
                            color = MaiColors.TextDim,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(MaiSpace.xs))
                        MaiButton(
                            "◀ 返回选歌", onExit,
                            accent = MaiColors.Cyan, style = MaiButtonStyle.Primary,
                            height = 42.dp, fontSize = 14,
                        )
                    }
                }
            }
        }

        // (5) Tap-to-start / paused prompt lives in the window HUD (left rail / portrait header,
        //     see StartPrompt): the rails are ordinary window content, so the CTA is always
        //     visible and tappable regardless of the playfield surface's z-order.
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GameTopHud(
    session: GameSession,
    song: LibrarySong,
    title: String,
    artist: String,
    bpm: Double,
    levelEntry: SongLevelEntry?,
    diffSlot: Int,
    hud: HudState,
    maxDxScore: Int,
    hasAudio: Boolean,
    compact: Boolean,
    ready: Boolean,
    playing: Boolean,
    loading: Boolean,
    error: String?,
    onStart: () -> Unit,
    onExit: () -> Unit,
    onOpenSettings: () -> Unit,
    onCycleCenterDisplay: () -> Unit,
    onSelectDifficulty: (Int) -> Unit,
) {
    val showStartPrompt = ready && error == null && !playing && !loading
    if (compact) {
        // ---- landscape rail: vertical status hierarchy
        Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MaiPill("◀ 选歌", onExit, fontSize = 12, horizontalPadding = 11.dp, verticalPadding = 7.dp)
                Spacer(Modifier.weight(1f))
                MaiPill("设置", onOpenSettings, fontSize = 12, horizontalPadding = 11.dp, verticalPadding = 7.dp)
            }
            SongHeading(title, artist, bpm, hasAudio, compact = true)
            if (showStartPrompt) {
                StartPrompt(hud = hud, onStart = onStart, compact = true)
            }
            ScorePanel(hud = hud, compact = true, onCycleCenterDisplay = onCycleCenterDisplay)
            Row(horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
                HudStatCell("COMBO", "${hud.combo}", MaiColors.Pink, Modifier.weight(1f))
                HudStatCell("DX", "${hud.dxScore}/$maxDxScore", MaiColors.Cyan, Modifier.weight(1.3f))
            }
            DifficultyPills(song, diffSlot, onSelectDifficulty)
            if (levelEntry != null && !levelEntry.designer.isNullOrBlank() && levelEntry.designer != "-") {
                Text(
                    "譜面: ${levelEntry.designer}",
                    color = MaiColors.TextFaint,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    } else {
        // ---- portrait header: two tight rows so the playfield keeps its height
        Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm),
            ) {
                MaiPill("◀ 选歌", onExit, fontSize = 12, horizontalPadding = 11.dp, verticalPadding = 7.dp)
                SongHeading(title, artist, bpm, hasAudio, compact = true, modifier = Modifier.weight(1f))
                MaiPill("设置", onOpenSettings, fontSize = 12, horizontalPadding = 11.dp, verticalPadding = 7.dp)
            }
            ScorePanel(
                hud = hud,
                compact = false,
                onCycleCenterDisplay = onCycleCenterDisplay,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
                HudStatCell("COMBO", "${hud.combo}", MaiColors.Pink, Modifier.weight(1f))
                HudStatCell("DX", "${hud.dxScore}/$maxDxScore", MaiColors.Cyan, Modifier.weight(1.3f))
            }
            if (showStartPrompt) {
                StartPrompt(hud = hud, onStart = onStart, compact = false)
            }
            DifficultyPills(song, diffSlot, onSelectDifficulty)
        }
    }
}

/**
 * Start / resume call-to-action. Lives in the window HUD (rails / portrait header) because the
 * playfield surface is z-ordered above the window and covers any in-playfield Compose overlay.
 */
@Composable
private fun StartPrompt(
    hud: HudState,
    onStart: () -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val started = hud.judgedNotes > 0 || hud.timeSec > 0.05
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MaiSpace.xs),
    ) {
        MaiButton(
            text = if (started) "▶  已暂停 · 点击继续" else "▶  点击开始练习",
            onClick = onStart,
            accent = MaiColors.Cyan,
            style = MaiButtonStyle.Primary,
            modifier = Modifier.fillMaxWidth(),
            height = if (compact) 46.dp else 48.dp,
            fontSize = 15,
        )
        Text(
            "触点直接拍击圆环与屏幕分区 · 键盘 E/D/C/X/Z/A/Q/W 或 1-8",
            color = MaiColors.TextDim.copy(alpha = 0.85f),
            fontSize = if (compact) 10.sp else 11.sp,
            lineHeight = if (compact) 14.sp else 16.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SongHeading(
    title: String,
    artist: String,
    bpm: Double,
    hasAudio: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            title,
            color = MaiColors.Text,
            fontSize = if (compact) 16.sp else 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(MaiSpace.xxs))
        Text(
            "$artist · BPM ${bpm.toInt()}" + (if (!hasAudio) " · 静默时钟" else ""),
            color = MaiColors.TextDim,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Live score panel. Tap to cycle the centre display mode (web: #liveScorePill). */
@Composable
private fun ScorePanel(
    hud: HudState,
    compact: Boolean,
    onCycleCenterDisplay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rankColor = rankAccent(hud.rank)
    val shape = RoundedCornerShape(MaiRadius.md)
    val border by animateColorAsState(
        targetValue = if (hud.rank.isNotBlank()) rankColor.copy(alpha = 0.42f) else MaiColors.Border,
        animationSpec = tween(MaiMotion.Standard),
        label = "scoreBorder",
    )
    val panelModifier = modifier
        .fillMaxWidth()
        .clip(shape)
        .background(MaiColors.PanelHi.copy(alpha = 0.72f))
        .border(1.dp, border, shape)
        .clickable(onClick = onCycleCenterDisplay)
        .padding(horizontal = MaiSpace.md, vertical = MaiSpace.sm)
    if (compact) {
        Column(modifier = panelModifier, verticalArrangement = Arrangement.spacedBy(MaiSpace.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
                RankBadge(hud.rank, rankColor, fontSize = 13)
                Text(
                    fmtAch(hud.achievement),
                    color = MaiColors.Text,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Black,
                    style = MaiType.Numeric,
                    maxLines = 1,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "F:${hud.fastCount} L:${hud.lateCount}",
                    color = MaiColors.Cyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    style = MaiType.Numeric,
                )
                Spacer(Modifier.weight(1f))
                Text("LIVE SCORE", color = MaiColors.TextFaint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            }
        }
    } else {
        Row(
            modifier = panelModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm),
        ) {
            RankBadge(hud.rank, rankColor, fontSize = 14)
            Text(
                fmtAch(hud.achievement),
                color = MaiColors.Text,
                fontSize = 24.sp,
                fontWeight = FontWeight.Black,
                style = MaiType.Numeric,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "F:${hud.fastCount} L:${hud.lateCount}",
                    color = MaiColors.Cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    style = MaiType.Numeric,
                    maxLines = 1,
                )
                Text("LIVE SCORE", color = MaiColors.TextFaint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            }
        }
    }
}

@Composable
private fun RankBadge(rank: String, color: Color, fontSize: Int) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            rank.ifBlank { "-" },
            color = MaiColors.Ink,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
        )
    }
}

@Composable
private fun HudStatCell(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(MaiRadius.sm)
    Column(
        modifier = modifier
            .clip(shape)
            .background(MaiColors.PanelHi.copy(alpha = 0.55f))
            .border(1.dp, MaiColors.Border, shape)
            .padding(horizontal = 9.dp, vertical = 6.dp),
    ) {
        Text(label, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp, maxLines = 1)
        Spacer(Modifier.height(1.dp))
        Text(
            value,
            color = MaiColors.Text,
            fontSize = 16.sp,
            fontWeight = FontWeight.Black,
            style = MaiType.Numeric,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DifficultyPills(song: LibrarySong, diffSlot: Int, onSelect: (Int) -> Unit) {
    if (song.levels.size <= 1) return
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MaiSpace.xs),
        verticalArrangement = Arrangement.spacedBy(MaiSpace.xs),
    ) {
        song.levels.sortedBy { it.slot }.forEach { lv ->
            val meta = SongSelectCatalog.diffMeta(song, lv.slot, lv)
            val c = Color(meta.color)
            val active = lv.slot == diffSlot
            val bg by animateColorAsState(
                targetValue = if (active) c.copy(alpha = 0.30f) else c.copy(alpha = 0.08f),
                animationSpec = tween(MaiMotion.Quick),
                label = "diffBg",
            )
            val fg by animateColorAsState(
                targetValue = if (active) MaiColors.Text else c,
                animationSpec = tween(MaiMotion.Quick),
                label = "diffFg",
            )
            val bd by animateColorAsState(
                targetValue = if (active) c.copy(alpha = 0.95f) else c.copy(alpha = 0.30f),
                animationSpec = tween(MaiMotion.Quick),
                label = "diffBorder",
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .border(1.dp, bd, RoundedCornerShape(50))
                    .clickable { onSelect(lv.slot) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    "${meta.short} ${lv.displayLevel(song.chartType)}",
                    color = fg,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.Black else FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun GameBottomHud(
    session: GameSession,
    playing: Boolean,
    ready: Boolean,
    error: String?,
    loopA: Double?,
    loopB: Double?,
    speed: Double,
    autoPlay: Boolean,
    hudTimeSec: Double,
    hudDurationSec: Double,
    duration: Double,
    seekValue: Float?,
    onSeekValue: (Float?) -> Unit,
    compact: Boolean,
    onShowResult: () -> Unit,
    onUpdateSettings: ((PlayerSettings) -> PlayerSettings) -> Unit,
) {
    val shownTime = seekValue?.toDouble() ?: hudTimeSec
    val shownDuration = maxOf(duration, hudDurationSec, 1.0)
    val enabled = ready && error == null
    Column(verticalArrangement = Arrangement.spacedBy(if (compact) MaiSpace.md else MaiSpace.sm)) {
        // ---- progress: current time — scrubber — total time
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaiSpace.xs),
        ) {
            Text(
                fmtTime(shownTime),
                color = MaiColors.Cyan,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                style = MaiType.Numeric,
                maxLines = 1,
            )
            Slider(
                value = (shownTime / shownDuration).toFloat().coerceIn(0f, 1f),
                onValueChange = { onSeekValue((it * shownDuration).toFloat()) },
                onValueChangeFinished = {
                    seekValue?.let { v -> session.seekTo(v.toDouble()) }
                    onSeekValue(null)
                },
                enabled = enabled,
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = MaiColors.Cyan,
                    activeTrackColor = MaiColors.Cyan,
                    inactiveTrackColor = MaiColors.PanelLift,
                    disabledThumbColor = MaiColors.TextFaint,
                    disabledActiveTrackColor = MaiColors.PanelLift,
                    disabledInactiveTrackColor = MaiColors.PanelLift,
                ),
                modifier = Modifier.weight(1f),
            )
            Text(
                fmtTime(shownDuration),
                color = MaiColors.TextDim,
                fontSize = 12.sp,
                style = MaiType.Numeric,
                maxLines = 1,
            )
        }

        // ---- transport: one primary play/pause + restart
        val transportHeight = if (compact) 48.dp else 46.dp
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm),
        ) {
            Crossfade(
                targetState = playing,
                modifier = Modifier.weight(1.35f),
                animationSpec = tween(MaiMotion.Quick),
                label = "playPause",
            ) { isPlaying ->
                MaiButton(
                    text = if (isPlaying) "⏸ 暂停" else "▶ 播放",
                    onClick = { session.togglePlay() },
                    accent = MaiColors.Cyan,
                    style = MaiButtonStyle.Primary,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                    height = transportHeight,
                    fontSize = 15,
                )
            }
            MaiButton(
                text = "↺ 重来",
                onClick = { session.restartPlayback() },
                accent = MaiColors.Cyan,
                style = MaiButtonStyle.Outline,
                enabled = enabled,
                modifier = Modifier.weight(1f),
                height = transportHeight,
                fontSize = 13,
            )
        }

        // ---- practice controls: A-B loop, speed, AUTO, 结算
        TransportControls(
            session = session,
            enabled = enabled,
            loopA = loopA,
            loopB = loopB,
            speed = speed,
            autoPlay = autoPlay,
            dense = compact,
            onShowResult = onShowResult,
            onUpdateSettings = onUpdateSettings,
        )

        if (!compact) {
            Text(
                "滑块可拖动定位（练习跳转）· 设 A / 设 B 建立区间循环 · 点击上方成绩栏切换圆心显示",
                color = MaiColors.TextFaint,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransportControls(
    session: GameSession,
    enabled: Boolean,
    loopA: Double?,
    loopB: Double?,
    speed: Double,
    autoPlay: Boolean,
    dense: Boolean,
    onShowResult: () -> Unit,
    onUpdateSettings: ((PlayerSettings) -> PlayerSettings) -> Unit,
) {
    val padH = if (dense) 6.dp else 14.dp
    val fs = if (dense) 12 else 13
    val padV = 11.dp
    val onLoopA: () -> Unit = { session.markLoopA() }
    val onLoopB: () -> Unit = { session.markLoopB() }
    val onClearLoop: () -> Unit = { session.clearLoop() }
    val onSpeed: () -> Unit = { onUpdateSettings { it.copy(playbackSpeed = GameSession.nextSpeedPreset(it.playbackSpeed)) } }
    val onAuto: () -> Unit = { onUpdateSettings { it.copy(autoPlay = !it.autoPlay) } }
    if (dense) {
        // rail: 3-column × 2-row grid, equal widths
        Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
                MaiPill(
                    loopA?.let { "A ${fmtTime(it)}" } ?: "设 A", onLoopA,
                    modifier = Modifier.weight(1f), accent = MaiColors.Green, active = loopA != null,
                    enabled = enabled, fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
                )
                MaiPill(
                    loopB?.let { "B ${fmtTime(it)}" } ?: "设 B", onLoopB,
                    modifier = Modifier.weight(1f), accent = MaiColors.Amber, active = loopB != null,
                    enabled = enabled, fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
                )
                if (loopA != null || loopB != null) {
                    MaiPill(
                        "清循环", onClearLoop,
                        modifier = Modifier.weight(1f), accent = MaiColors.Red,
                        fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
                MaiPill(
                    "${fmtFixed(speed, 2)}x", onSpeed,
                    modifier = Modifier.weight(1f), accent = MaiColors.Purple, active = abs(speed - 1.0) > 0.01,
                    fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
                )
                MaiPill(
                    if (autoPlay) "AUTO ✓" else "AUTO 手打", onAuto,
                    modifier = Modifier.weight(1f), accent = MaiColors.Amber, active = autoPlay,
                    fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
                )
                MaiPill(
                    "结算", onShowResult,
                    modifier = Modifier.weight(1f), accent = MaiColors.Pink, active = true,
                    enabled = enabled, fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
                )
            }
        }
    } else {
        // portrait: flowing chips, ample padding
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MaiPill(
                loopA?.let { "A ${fmtTime(it)}" } ?: "设 A", onLoopA,
                accent = MaiColors.Green, active = loopA != null, enabled = enabled,
                fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
            )
            MaiPill(
                loopB?.let { "B ${fmtTime(it)}" } ?: "设 B", onLoopB,
                accent = MaiColors.Amber, active = loopB != null, enabled = enabled,
                fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
            )
            if (loopA != null || loopB != null) {
                MaiPill("清循环", onClearLoop, accent = MaiColors.Red, fontSize = fs, horizontalPadding = padH, verticalPadding = padV)
            }
            MaiPill(
                "${fmtFixed(speed, 2)}x", onSpeed,
                accent = MaiColors.Purple, active = abs(speed - 1.0) > 0.01,
                fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
            )
            MaiPill(
                if (autoPlay) "AUTO ✓" else "AUTO 手打", onAuto,
                accent = MaiColors.Amber, active = autoPlay,
                fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
            )
            MaiPill(
                "结算", onShowResult,
                accent = MaiColors.Pink, active = true, enabled = enabled,
                fontSize = fs, horizontalPadding = padH, verticalPadding = padV,
            )
        }
    }
}

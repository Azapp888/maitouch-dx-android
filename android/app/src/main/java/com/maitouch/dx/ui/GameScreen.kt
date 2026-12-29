package com.maitouch.dx.ui

import android.content.Context
import android.graphics.PixelFormat
import android.util.AttributeSet
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maitouch.dx.data.LibrarySong
import com.maitouch.dx.data.PlayerSettings
import com.maitouch.dx.data.SongLevelEntry
import com.maitouch.dx.game.GameSurfaceView
import com.maitouch.dx.game.ViewportMapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * BGA layer host: a regular SurfaceView (below the window) whose surface is sized to
 * centre-crop the video onto the circular screen window (radius = mapper.screenRadius).
 * The GameSurfaceView above it is a translucent zOrderMediaOverlay whose 1.125R circular
 * window is punched transparent, so this surface only shows through that circle.
 */
class BgaSurfaceHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    val surfaceView = SurfaceView(context)

    var mapper: ViewportMapper? = null

    /** Video width/height ratio; defaults to 16:9 until ExoPlayer reports the real stream size. */
    var aspectProvider: () -> Float = { 16f / 9f }
    var onSurfaceAvailable: ((android.view.Surface?) -> Unit)? = null

    private var lastVersion = Int.MIN_VALUE
    private var lastAspect = 0f

    private val callback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            onSurfaceAvailable?.invoke(holder.surface)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            onSurfaceAvailable?.invoke(null)
        }
    }

    init {
        setWillNotDraw(true)
        clipChildren = false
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
        super.onDetachedFromWindow()
    }

    /** Called from the 10 Hz tick (and layout) to follow mapper / video-aspect changes. */
    fun refresh() = position(force = false)

    private fun position(force: Boolean) {
        val m = mapper ?: return
        val scale = if (m.densityScale > 0f) m.densityScale else 1f
        val aspect = aspectProvider().let { if (it.isFinite() && it > 0.1f) it else 16f / 9f }.coerceIn(0.25f, 4f)
        val version = m.version
        if (!force && version == lastVersion && aspect == lastAspect) return
        val r = m.screenRadius * scale
        if (r <= 1f || width == 0 || height == 0) return
        lastVersion = version
        lastAspect = aspect
        val cx = m.centerX * scale
        val cy = m.centerY * scale
        val w: Int
        val h: Int
        if (aspect >= 1f) {
            h = (2f * r).roundToInt()
            w = (h * aspect).roundToInt()
        } else {
            w = (2f * r).roundToInt()
            h = (w / aspect).roundToInt()
        }
        val l = (cx - w / 2f).roundToInt()
        val t = (cy - h / 2f).roundToInt()
        if (surfaceView.width == w && surfaceView.height == h && surfaceView.left == l && surfaceView.top == t) return
        surfaceView.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        surfaceView.layout(l, t, l + w, t + h)
    }
}

/**
 * Play screen = GameSurfaceView (Skia playfield via AndroidView) + Compose HUD:
 *  - top HUD: back to select, song title / artist / BPM, live rank + achievement + FAST·LATE
 *    (tap the score pill to cycle the centre display like the web), DX score, difficulty pills
 *  - playfield box: BGA video SurfaceView behind the transparent-hole GameSurfaceView, loading
 *    scrim, load error, tap-to-start / paused prompt
 *  - bottom HUD: progress slider (time / duration), play-pause, restart, A-B loop, speed cycle,
 *    AutoPlay toggle, 结算
 * Portrait: vertical stack. Landscape / tablets: console layout with HUD side panels.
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
            hasAudio = hasAudio,
            compact = compact,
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
            .background(Color(0xFF070C18))
            .safeDrawingPadding(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val landscape = maxWidth > maxHeight * 1.15f
            if (landscape) {
                Row(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .width(232.dp)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp),
                    ) {
                        GlassPanel(modifier = Modifier.fillMaxWidth(), corner = 14.dp, contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp)) {
                            topHud(true)
                        }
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
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    Column(
                        modifier = Modifier
                            .width(262.dp)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp),
                    ) {
                        GlassPanel(modifier = Modifier.fillMaxWidth(), corner = 14.dp, contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp)) {
                            bottomHud(true)
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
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
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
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
            //     With a video: transparent hole + BGA surface behind. Without: the renderer draws
            //     the decoded jacket bitmap centre-cropped inside the glass window.
            AndroidView(
                factory = { ctx ->
                    val videoMode = session.audio.hasBgaVideo()
                    GameSurfaceView(ctx).apply {
                        setTransparentHole(videoMode)
                        if (!videoMode) setBgaFrameProvider { session.bgBitmap.value }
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

        // (3) Loading scrim
        if (loading) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0xCC05080F)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(color = MaiColors.Cyan, strokeWidth = 3.dp)
                    Text("LOADING CHART DATA…", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Text("解析谱面 · 准备音频与 BGA", color = MaiColors.TextDim, fontSize = 11.sp)
                }
            }
        }

        // (4) Load error
        if (error != null && !ready) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0xE605080F)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 22.dp),
                ) {
                    Text("无法开始演奏", color = MaiColors.Red, fontSize = 17.sp, fontWeight = FontWeight.Black)
                    Text(error, color = MaiColors.Text, fontSize = 12.sp)
                    Text(
                        "请检查设置里的「远端曲库地址」，或回到选歌界面导入本地谱面（.zip / maidata.txt）。",
                        color = MaiColors.TextDim,
                        fontSize = 11.sp,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MaiPill("◀ 返回选歌", onExit, accent = MaiColors.Cyan, active = true)
                    }
                }
            }
        }

        // (5) Tap-to-start / paused prompt
        if (ready && error == null && !playing && !loading) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val started = hud.judgedNotes > 0 || hud.timeSec > 0.05
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xE60B162B))
                        .border(1.dp, MaiColors.Cyan.copy(alpha = 0.6f), RoundedCornerShape(50))
                        .clickable { session.startPlayback() }
                        .padding(horizontal = 22.dp, vertical = 12.dp),
                ) {
                    Text(
                        if (started) "▶  已暂停 · 点击继续" else "▶  点击开始练习",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Black,
                    )
                }
                Text(
                    "触点直接拍击圆环与屏幕分区 · 键盘 E/D/C/X/Z/A/Q/W 或 1-8",
                    color = MaiColors.TextDim.copy(alpha = 0.85f),
                    fontSize = 10.sp,
                )
            }
        }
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
    hasAudio: Boolean,
    compact: Boolean,
    onExit: () -> Unit,
    onOpenSettings: () -> Unit,
    onCycleCenterDisplay: () -> Unit,
    onSelectDifficulty: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MaiPill("◀ 选歌", onExit, fontSize = 12, horizontalPadding = 10.dp, verticalPadding = 6.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    color = Color.White,
                    fontSize = if (compact) 14.sp else 15.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "$artist · BPM ${bpm.toInt()}" + (if (!hasAudio) " · 静默时钟" else ""),
                    color = MaiColors.TextDim,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MaiPill("设置", onOpenSettings, fontSize = 12, horizontalPadding = 10.dp, verticalPadding = 6.dp)
        }
        // Tap the score pill to cycle the centre display mode (web: #liveScorePill).
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color(0x1FFFFFFF))
                .clickable(onClick = onCycleCenterDisplay)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaiColors.Gold.copy(alpha = 0.9f))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
                Text(hud.rank.ifBlank { "-" }, color = Color(0xFF1B1300), fontSize = 12.sp, fontWeight = FontWeight.Black)
            }
            Text(fmtAch(hud.achievement), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Black)
            Text("F:${hud.fastCount} L:${hud.lateCount}", color = MaiColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            "COMBO ${hud.combo}  ·  DX ${hud.dxScore}/${hud.maxDxScore.takeIf { it > 0 } ?: (session.chartInfo?.maxDxScore ?: 0)}",
            color = MaiColors.TextDim,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (song.levels.size > 1) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                song.levels.sortedBy { it.slot }.forEach { lv ->
                    val meta = SongSelectCatalog.diffMeta(song, lv.slot, lv)
                    val c = Color(meta.color)
                    val activeLv = lv.slot == diffSlot
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(c.copy(alpha = if (activeLv) 0.32f else 0.08f))
                            .border(1.dp, c.copy(alpha = if (activeLv) 0.9f else 0.3f), RoundedCornerShape(50))
                            .clickable { onSelectDifficulty(lv.slot) }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(
                            "${meta.short} ${lv.displayLevel(song.chartType)}",
                            color = if (activeLv) Color.White else c,
                            fontSize = 11.sp,
                            fontWeight = if (activeLv) FontWeight.Black else FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
        if (levelEntry != null && !levelEntry.designer.isNullOrBlank() && levelEntry.designer != "-" && compact) {
            Text("譜面: ${levelEntry.designer}", color = MaiColors.TextDim, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(fmtTime(shownTime), color = MaiColors.TextDim, fontSize = 11.sp)
            Slider(
                value = (shownTime / shownDuration).toFloat().coerceIn(0f, 1f),
                onValueChange = { onSeekValue((it * shownDuration).toFloat()) },
                onValueChangeFinished = {
                    seekValue?.let { v -> session.seekTo(v.toDouble()) }
                    onSeekValue(null)
                },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = MaiColors.Cyan,
                    activeTrackColor = MaiColors.Cyan,
                    inactiveTrackColor = Color(0x33FFFFFF),
                ),
                modifier = Modifier.weight(1f),
            )
            Text(fmtTime(shownDuration), color = MaiColors.TextDim, fontSize = 11.sp)
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MaiPill(
                if (playing) "⏸ 暂停" else "▶ 播放",
                { session.togglePlay() },
                accent = MaiColors.Cyan,
                active = playing,
                enabled = enabled,
                fontSize = 13,
                horizontalPadding = 16.dp,
                verticalPadding = 9.dp,
            )
            MaiPill("↺ 重来", { session.restartPlayback() }, enabled = enabled, fontSize = 13, verticalPadding = 9.dp)
            MaiPill(
                loopA?.let { "A ${fmtTime(it)}" } ?: "设 A",
                { session.markLoopA() },
                accent = MaiColors.Green,
                active = loopA != null,
                enabled = enabled,
                fontSize = 13,
                verticalPadding = 9.dp,
            )
            MaiPill(
                loopB?.let { "B ${fmtTime(it)}" } ?: "设 B",
                { session.markLoopB() },
                accent = MaiColors.Amber,
                active = loopB != null,
                enabled = enabled,
                fontSize = 13,
                verticalPadding = 9.dp,
            )
            if (loopA != null || loopB != null) {
                MaiPill("清循环", { session.clearLoop() }, accent = MaiColors.Red, fontSize = 13, verticalPadding = 9.dp)
            }
            MaiPill(
                "${fmtFixed(speed, 2)}x",
                { onUpdateSettings { it.copy(playbackSpeed = GameSession.nextSpeedPreset(it.playbackSpeed)) } },
                accent = MaiColors.Purple,
                active = abs(speed - 1.0) > 0.01,
                fontSize = 13,
                verticalPadding = 9.dp,
            )
            MaiPill(
                if (autoPlay) "AUTO ✓" else "AUTO 手打",
                { onUpdateSettings { it.copy(autoPlay = !it.autoPlay) } },
                accent = MaiColors.Amber,
                active = autoPlay,
                fontSize = 13,
                verticalPadding = 9.dp,
            )
            MaiPill(
                "结算",
                onShowResult,
                accent = MaiColors.Pink,
                enabled = enabled,
                fontSize = 13,
                verticalPadding = 9.dp,
            )
        }
        if (!compact) {
            Text(
                "滑块可拖动定位（练习跳转）· 设 A / 设 B 建立区间循环 · 点击上方成绩栏切换圆心显示",
                color = MaiColors.TextDim.copy(alpha = 0.7f),
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

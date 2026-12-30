package com.maitouch.dx.game

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.Log
import com.maitouch.dx.data.CenterDisplayMode
import com.maitouch.dx.data.PlayerSettings
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Native port of `src/renderer.ts` (MaiTouch DX, 1436 lines of Canvas2D) to android.graphics.Canvas.
 *
 * Everything is drawn in *logical pixels* (surface px / effective DPR, DPR capped at 2× — see
 * [ViewportMapper]); GameSurfaceView scales the canvas by `densityScale` before calling [render].
 *
 * Architecture kept 1:1 with the web renderer:
 *  1. offscreen-baked static layer (daylight backdrop + maimai DX white cabinet housing + 8 chunky
 *     buttons + playfield guides), cached in a Bitmap and rebuilt only on layout / key-hint changes;
 *     the circular screen window at `SCREEN_OUTER_R * R` is punched transparent so a BGA video layer
 *     (transparent-hole mode) or the renderer's own BGA bitmap / dark glass fallback shows through;
 *  2. per-frame: dynamic button LEDs / judgment flashes → 33-zone ITO sensor polygons → cached center
 *     HUD (offscreen Bitmap rebuilt only when text/mode/color changes) → judgment ring (outline.png)
 *     → notes in canonical order (Slides → guide arcs → Holds → Touch/TouchHolds → Taps/Stars) →
 *     judgment popups / bursts / fireworks / FAST-LATE / break score → finger points → FPS pill.
 *
 * Geometry constants are preserved verbatim from renderer.ts:
 *   SCREEN_OUTER_R = 1.125, BTN_INNER_R = 1.138, BTN_OUTER_R = 1.368, BEZEL_HOUSING_OUTER = 1.40,
 *   BTN_HALF_GAP = 0.048, OUTLINE_DRAW_DIAMETER_RATIO = 2 / 0.980612.
 */
class MaiRenderer(
    private val assets: AssetManager,
    private val mapper: ViewportMapper,
) {
    // ---------------------------------------------------------------------------------------
    // Constants (verbatim from src/renderer.ts)
    // ---------------------------------------------------------------------------------------
    companion object {
        // Exact measured pixel ratio of the judgment ring inside `assets/skin/outline.png` (980x980):
        // ring radius = 480.5px, half-width = 490px -> 480.5 / 490 = 0.980612
        const val OUTLINE_DRAW_DIAMETER_RATIO: Float = 2f / 0.980612f

        // Exact 3-slice vertical boundaries for `HoldSkins/hold*.png` (122x200)
        const val HOLD_SRC_W = 122
        const val HOLD_SRC_H = 200
        const val HOLD_CAP_SRC = 42
        const val HOLD_MID_SRC = HOLD_SRC_H - HOLD_CAP_SRC * 2 // 116px

        // Authentic maimai DX / web-mai-chart-x proportions relative to judgment ring radius R (= 1.0)
        const val SCREEN_OUTER_R = 1.125f
        const val BTN_INNER_R = 1.138f
        const val BTN_OUTER_R = 1.368f
        const val BEZEL_HOUSING_OUTER = 1.40f
        const val BTN_HALF_GAP = 0.048f

        /** -π/2 + (i + 0.5) * π/4 for buttons 0..7. */
        val BUTTON_ANGLES: FloatArray = FloatArray(8) {
            (-Math.PI / 2.0 + (it + 0.5) * (Math.PI / 4.0)).toFloat()
        }
        val BUTTON_KEYS: Array<String> = InputDispatcher.BUTTON_KEYS

        private const val TWO_PI = (Math.PI * 2.0).toFloat()

        private const val SLIDE_MAP_SIZE = 1024
        private const val GUIDE_BUCKETS = 32
        private const val EMPTY_KEY = Long.MIN_VALUE

        // Hot-path ARGB colors (previously Color.parseColor(hex) on every note / effect / frame).
        private val COL_YELLOW = 0xFFFDE047.toInt()
        private val COL_ORANGE = 0xFFFB923C.toInt()
        private val COL_GREEN = 0xFF4ADE80.toInt()
        private val COL_PINK = 0xFFF472B6.toInt()
        private val COL_CYAN = 0xFF38BDF8.toInt()
        private val COL_WHITE = 0xFFFFFFFF.toInt()
        private val COL_SLATE = 0xFF94A3B8.toInt()
        private val COL_DARK = 0xFF0F172A.toInt()
        private val COL_TAP_PINK = 0xFFFF5CA8.toInt()
        private val COL_TAP_ORANGE = 0xFFFF5500.toInt()
        private val COL_SLIDE_ORANGE = 0xFFFF6B1A.toInt()
        private val COL_MINT = 0xFF22D3EE.toInt()
        private val COL_TANGERINE = 0xFFF97316.toInt()

        /** Open-addressing key for the per-frame slide-head counter: button in high bits, tick in low. */
        private fun slideKey(button: Int, time: Double): Long =
            (button.toLong() shl 40) or (Math.round(time * 200.0) and 0xFFFFFFFFFFL)
    }

    // ---------------------------------------------------------------------------------------
    // Small value types
    // ---------------------------------------------------------------------------------------
    class ChevronSample(val u: Float, val x: Float, val y: Float, val angle: Float)
    class CachedSlidePath(
        val main: List<ChevronSample>,
        val wifiLeft: List<ChevronSample>,
        val wifiRight: List<ChevronSample>,
    )
    private class SensorPoly(val index: Int, val path: Path)

    // ---------------------------------------------------------------------------------------
    // Configuration hooks
    // ---------------------------------------------------------------------------------------
    /**
     * true  → the circular screen window is left transparent in the output canvas; the surface is
     *         expected to be translucent with `setZOrderMediaOverlay(true)` so a BGA PlayerView
     *         SurfaceView placed *behind* this view shows through (web DOM `<video>` underlay).
     * false → (default) the window is filled with a dark glass gradient and/or [bgaFrameProvider].
     */
    @Volatile var transparentHole: Boolean = false

    /** Optional BGA frame source used when [transparentHole] is false. Invoked on the render thread. */
    @Volatile var bgaFrameProvider: (() -> Bitmap?)? = null

    // ---------------------------------------------------------------------------------------
    // State
    // ---------------------------------------------------------------------------------------
    private val skin = ConcurrentHashMap<String, Bitmap>()
    private val missingSkins: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val slideCache = ConcurrentHashMap<Int, CachedSlidePath>()

    @Volatile private var sensors: List<SensorMeta> = emptyList()
    private val sensorPolys = ArrayList<SensorPoly>(33)
    private var skinsPreloaded = false

    // ---- per-frame allocation-free caches (rebuilt only on layout / content change) ----
    private val holeClip = Path()
    private val bgaClip = Path()
    private val starPath = Path()
    private val chevronPath = Path()
    private val touchTriPath = Path()
    private var glassShader: RadialGradient? = null
    private val buttonPaths: Array<Path?> = arrayOfNulls(8)
    private var buttonPathR = -1f
    private var buttonPathCx = -1f
    private var buttonPathCy = -1f

    // Primitive long→int counter map (slide head count per button+tick) reused every frame:
    // open addressing, cleared with a fill of the key array. Avoids per-note String keys.
    private val slideCountKeys = LongArray(SLIDE_MAP_SIZE)
    private val slideCountVals = IntArray(SLIDE_MAP_SIZE)

    // Reusable "each" guide-arc buckets (was a LinkedHashMap + lists allocated every frame).
    private val guideKeys = LongArray(GUIDE_BUCKETS)
    private val guideBuckets: Array<ArrayList<RenderNote>> = Array(GUIDE_BUCKETS) { ArrayList(8) }
    private val guidePresent = BooleanArray(8)
    private var guideCount = 0

    // Offscreen static layer + HUD
    private var staticLayer: Bitmap? = null
    private var staticDirty = true
    private var lastKeyHints = false
    private var hudBitmap: Bitmap? = null
    private var lastHudKey = ""
    private var hudW = 0f
    private var hudH = 0f

    private var lastLayoutVersion = -1
    private var width = 0f
    private var height = 0f

    // Per-frame buffers
    private val ledFlashColor = IntArray(8)
    private val ledFlashSet = BooleanArray(8)
    private val ledFlashAlpha = FloatArray(8)
    private val slidesBuf = ArrayList<RenderNote>()
    private val holdsBuf = ArrayList<RenderNote>()
    private val touchBuf = ArrayList<RenderNote>()
    private val tapsBuf = ArrayList<RenderNote>()

    // Smooth FPS meter
    private var fpsSmooth = 60f
    private var lastFpsStamp = 0L
    private var bgaDiagTotal = 0
    private var bgaDiagNull = 0

    // Reusable paints
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        isDither = true
    }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val sansBold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    private val sansRegular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val monoBold: Typeface = Typeface.create("monospace", Typeface.BOLD)

    // Reusable rects (never nested)
    private val rA = RectF()
    private val rB = RectF()
    private val sA = Rect()
    private val sB = Rect()

    // ---------------------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------------------

    /** Pre-decodes every skin texture (call once from the render thread). */
    fun preloadSkins() {
        if (skinsPreloaded) return
        skinsPreloaded = true
        for (key in ALL_SKIN_KEYS) getSkin(key)
    }

    fun setSensors(list: List<SensorMeta>) {
        sensors = list
    }

    fun setSlidePaths(paths: List<SlidePathExport>) {
        slideCache.clear()
        for (p in paths) {
            slideCache[p.id] = CachedSlidePath(
                main = buildChevrons(p.points, 0.145f),
                wifiLeft = if (p.wifiLeft.size >= 4) buildChevrons(p.wifiLeft, 0.17f) else emptyList(),
                wifiRight = if (p.wifiRight.size >= 4) buildChevrons(p.wifiRight, 0.17f) else emptyList(),
            )
        }
    }

    fun clearSlidePaths() {
        slideCache.clear()
    }

    /** Releases offscreen Bitmaps (call when the view is destroyed). */
    fun release() {
        staticLayer?.let { if (!it.isRecycled) it.recycle() }
        staticLayer = null
        hudBitmap?.let { if (!it.isRecycled) it.recycle() }
        hudBitmap = null
        skin.values.forEach { bmp -> if (!bmp.isRecycled) bmp.recycle() }
        skin.clear()
        missingSkins.clear()
        slideCache.clear()
    }

    // ---------------------------------------------------------------------------------------
    // Skin loading (web: MaiSkinLoader ./skin/*.png → Bitmap assets/skin/*.png)
    // ---------------------------------------------------------------------------------------

    private fun getSkin(key: String): Bitmap? {
        skin[key]?.let { return it }
        if (missingSkins.contains(key)) return null
        val bmp: Bitmap? = try {
            assets.open("skin/$key.png").use { BitmapFactory.decodeStream(it) }
        } catch (_: Throwable) {
            null
        }
        if (bmp != null) skin[key] = bmp else missingSkins.add(key)
        if (key == "outline") staticDirty = true
        return bmp
    }

    private fun getBreakScore(score: Int): Bitmap? = when (score) {
        2600 -> getSkin("break_2600")
        2550 -> getSkin("break_2550")
        2500 -> getSkin("break_2500")
        2000 -> getSkin("break_2000")
        1500 -> getSkin("break_1500")
        1250 -> getSkin("break_1250")
        1000 -> getSkin("break_1000")
        else -> null
    }

    // ---------------------------------------------------------------------------------------
    // Layout sync (web: resize())
    // ---------------------------------------------------------------------------------------

    private fun syncLayout() {
        if (mapper.version == lastLayoutVersion) return
        lastLayoutVersion = mapper.version
        width = mapper.logicalWidth
        height = mapper.logicalHeight
        sensorPolys.clear()
        sensorPolys.addAll(buildSensorPolygons(mapper.centerX, mapper.centerY, mapper.ringRadius))
        hudW = max(140f, ceil(mapper.ringRadius * 1.15f))
        hudH = max(84f, ceil(mapper.ringRadius * 0.62f))
        lastHudKey = ""
        hudBitmap?.let { if (!it.isRecycled) it.recycle() }
        hudBitmap = null

        // Baked once per layout: the circular hole clip, the dark-glass fallback shader and the
        // 8 arcade button shapes (previously rebuilt with Path objects on every frame).
        val cx = mapper.centerX
        val cy = mapper.centerY
        val R = mapper.ringRadius
        val screenR = mapper.screenRadius
        holeClip.reset()
        holeClip.addCircle(cx, cy, screenR, Path.Direction.CW)
        bgaClip.reset()
        bgaClip.addCircle(cx, cy, screenR, Path.Direction.CW)
        glassShader = RadialGradient(
            cx, cy, screenR,
            intArrayOf(rgb("#13203A"), rgb("#070C18")),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        if (buttonPaths[0] == null || buttonPathR != R || buttonPathCx != cx || buttonPathCy != cy) {
            buttonPathR = R
            buttonPathCx = cx
            buttonPathCy = cy
            for (i in 0 until 8) {
                val a0 = (-Math.PI / 2 + i * (Math.PI / 4) + BTN_HALF_GAP.toDouble()).toFloat()
                val a1 = (-Math.PI / 2 + (i + 1) * (Math.PI / 4) - BTN_HALF_GAP.toDouble()).toFloat()
                buttonPaths[i] = buildCurvedButtonPath(cx, cy, R * BTN_INNER_R, R * BTN_OUTER_R, a0, a1)
            }
        }
        staticDirty = true
    }

    // ---------------------------------------------------------------------------------------
    // Geometry helpers
    // ---------------------------------------------------------------------------------------

    /** Append an SVG-style arc segment to [this] path (web ctx.arc: line to start when path non-empty). */
    private fun Path.arcTo(cx: Float, cy: Float, r: Float, startRad: Float, sweepRad: Float) {
        rB.set(cx - r, cy - r, cx + r, cy + r)
        arcTo(rB, Math.toDegrees(startRad.toDouble()).toFloat(), Math.toDegrees(sweepRad.toDouble()).toFloat(), false)
    }

    private fun buildCurvedButtonPath(cx: Float, cy: Float, rIn: Float, rOut: Float, a0: Float, a1: Float): Path {
        val insetA = 0.024f
        val p = Path()
        // outer arc a0+insetA → a1-insetA at rOut
        p.arcTo(cx, cy, rOut, a0 + insetA, (a1 - a0) - insetA * 2f)
        // inner arc back from a1-insetA*0.5 → a0+insetA*0.5 at rIn (swep negative)
        p.arcTo(cx, cy, rIn, a1 - insetA * 0.5f, -((a1 - a0) - insetA))
        p.close()
        return p
    }

    private fun buildSensorPolygons(cx: Float, cy: Float, R: Float): List<SensorPoly> {
        val polys = ArrayList<SensorPoly>(33)

        // 16: Center octagon C
        run {
            val p = Path()
            val rC = R * 0.27f
            for (i in 0 until 8) {
                val a = (-Math.PI / 2 + i * (Math.PI / 4) + Math.PI / 8).toFloat()
                val x = cx + cos(a) * rC
                val y = cy + sin(a) * rC
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            p.close()
            polys.add(SensorPoly(16, p))
        }

        // 0..7: A1..A8 (outer ring sectors aligned with buttons 1..8)
        for (i in 0 until 8) {
            val a = BUTTON_ANGLES[i]
            val da = 0.255f
            val p = Path()
            p.arcTo(cx, cy, R * 1.07f, a - da, da * 2f)
            p.arcTo(cx, cy, R * 0.68f, a + da * 0.78f, -(da * 1.56f))
            p.close()
            polys.add(SensorPoly(i, p))
        }

        // 8..15: B1..B8 (inner ring sectors aligned with buttons 1..8)
        for (i in 0 until 8) {
            val a = BUTTON_ANGLES[i]
            val da = 0.34f
            val p = Path()
            p.arcTo(cx, cy, R * 0.61f, a - da, da * 2f)
            p.arcTo(cx, cy, R * 0.28f, a + da * 0.9f, -(da * 1.8f))
            p.close()
            polys.add(SensorPoly(8 + i, p))
        }

        // 17..24: D1..D8 (outer ring wedges between buttons, D1 at 12 o'clock)
        for (i in 0 until 8) {
            val a = (-Math.PI / 2 + i * (Math.PI / 4)).toFloat()
            val da = 0.125f
            val p = Path()
            p.arcTo(cx, cy, R * 1.07f, a - da, da * 2f)
            p.arcTo(cx, cy, R * 0.74f, a + da * 0.55f, -(da * 1.1f))
            p.close()
            polys.add(SensorPoly(17 + i, p))
        }

        // 25..32: E1..E8 (mid ring diamonds between buttons, E1 at 12 o'clock)
        for (i in 0 until 8) {
            val a = (-Math.PI / 2 + i * (Math.PI / 4)).toFloat()
            val c = cos(a)
            val s = sin(a)
            val px = -s
            val py = c
            val rMid = R * 0.62f
            val rLen = R * 0.115f
            val rWid = R * 0.085f
            val p = Path()
            p.moveTo(cx + c * (rMid + rLen), cy + s * (rMid + rLen))
            p.lineTo(cx + c * rMid + px * rWid, cy + s * rMid + py * rWid)
            p.lineTo(cx + c * (rMid - rLen), cy + s * (rMid - rLen))
            p.lineTo(cx + c * rMid - px * rWid, cy + s * rMid - py * rWid)
            p.close()
            polys.add(SensorPoly(25 + i, p))
        }
        return polys
    }

    private fun buildChevrons(flatPts: FloatArray, spacingNorm: Float): List<ChevronSample> {
        val n = flatPts.size / 2
        if (n < 2) return emptyList()
        val cum = FloatArray(n)
        var total = 0f
        for (i in 1 until n) {
            val dx = flatPts[i * 2] - flatPts[(i - 1) * 2]
            val dy = flatPts[i * 2 + 1] - flatPts[(i - 1) * 2 + 1]
            total += hypot(dx, dy)
            cum[i] = total
        }
        if (total < 1e-4f) return emptyList()
        val count = max(4, min(28, (total / spacingNorm).roundToInt()))
        val out = ArrayList<ChevronSample>(count)
        var segIdx = 0
        for (k in 0 until count) {
            val u = 0.07f + (k.toFloat() / max(1, count - 1)) * 0.86f
            val target = u * total
            while (segIdx < n - 2 && cum[segIdx + 1] < target) segIdx++
            val l0 = cum[segIdx]
            val l1 = cum[segIdx + 1]
            val t = if (l1 > l0) (target - l0) / (l1 - l0) else 0f
            val x0 = flatPts[segIdx * 2]
            val y0 = flatPts[segIdx * 2 + 1]
            val x1 = flatPts[(segIdx + 1) * 2]
            val y1 = flatPts[(segIdx + 1) * 2 + 1]
            out.add(
                ChevronSample(
                    u = u,
                    x = x0 + (x1 - x0) * t,
                    y = y0 + (y1 - y0) * t,
                    angle = atan2(y1 - y0, x1 - x0),
                )
            )
        }
        return out
    }

    // ---------------------------------------------------------------------------------------
    // Color / draw helpers
    // ---------------------------------------------------------------------------------------

    /** Hex → ARGB, resolved by a constant `when` table (no per-call parseColor / no String parsing). */
    private fun rgb(hex: String): Int = when (hex) {
        "#070C18" -> 0xFF070C18.toInt()
        "#0f172a" -> 0xFF0F172A.toInt()
        "#13203A" -> 0xFF13203A.toInt()
        "#22d3ee" -> 0xFF22D3EE.toInt()
        "#334155" -> 0xFF334155.toInt()
        "#38bdf8" -> 0xFF38BDF8.toInt()
        "#475569" -> 0xFF475569.toInt()
        "#4ade80" -> 0xFF4ADE80.toInt()
        "#94a3b8" -> 0xFF94A3B8.toInt()
        "#c5d0e4" -> 0xFFC5D0E4.toInt()
        "#dbe3f1" -> 0xFFDBE3F1.toInt()
        "#e0f2fe" -> 0xFFE0F2FE.toInt()
        "#e2e8f0" -> 0xFFE2E8F0.toInt()
        "#eef2fa" -> 0xFFEEF2FA.toInt()
        "#f472b6" -> 0xFFF472B6.toInt()
        "#f4f6fb" -> 0xFFF4F6FB.toInt()
        "#f8fafc" -> 0xFFF8FAFC.toInt()
        "#f97316" -> 0xFFF97316.toInt()
        "#facc15" -> 0xFFFACC15.toInt()
        "#fb7185" -> 0xFFFB7185.toInt()
        "#fb923c" -> 0xFFFB923C.toInt()
        "#fde047" -> 0xFFFDE047.toInt()
        "#ff5500" -> 0xFFFF5500.toInt()
        "#ff5ca8" -> 0xFFFF5CA8.toInt()
        "#ff6b1a" -> 0xFFFF6B1A.toInt()
        "#ffffff" -> 0xFFFFFFFF.toInt()
        else -> Color.parseColor(hex)
    }
    private fun argb(a: Float, r: Int, g: Int, b: Int): Int =
        Color.argb((a.coerceIn(0f, 1f) * 255f).roundToInt(), r, g, b)

    private fun deg(rad: Float): Float = Math.toDegrees(rad.toDouble()).toFloat()

    private fun setFillColor(color: Int, alpha: Float = 1f): Paint {
        fillPaint.shader = null
        fillPaint.color = color
        // Multiply the caller's alpha with the color's own embedded alpha. Paint.setAlpha()
        // REPLACES the ARGB alpha byte, so a plain assignment clobbered argb(...) colors —
        // e.g. the BGA dim rgba(6,10,18,bg_dim) was drawn fully opaque, hiding the video.
        fillPaint.alpha = (((color ushr 24)) * alpha.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
        return fillPaint
    }

    private fun setStrokeColor(color: Int, width: Float, alpha: Float = 1f): Paint {
        strokePaint.shader = null
        strokePaint.pathEffect = null
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.color = color
        strokePaint.alpha = (((color ushr 24)) * alpha.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
        strokePaint.strokeWidth = width
        return strokePaint
    }

    /** Web `textBaseline = 'middle'` + `textAlign = 'center'`. */
    private fun drawTextCentered(canvas: Canvas, text: String, x: Float, centerY: Float, paint: Paint) {
        val baseline = centerY - (paint.ascent() + paint.descent()) * 0.5f
        canvas.drawText(text, x, baseline, paint)
    }

    private fun drawBitmapCentered(canvas: Canvas, bmp: Bitmap, cx: Float, cy: Float, w: Float, h: Float, alpha: Float = 1f) {
        bmpPaint.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        rA.set(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
        canvas.drawBitmap(bmp, null, rA, bmpPaint)
        bmpPaint.alpha = 255
    }

    private fun drawCircleFill(canvas: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Float = 1f) {
        canvas.drawCircle(x, y, r, setFillColor(color, alpha))
    }

    private fun drawCircleStroke(canvas: Canvas, x: Float, y: Float, r: Float, color: Int, width: Float, alpha: Float = 1f) {
        canvas.drawCircle(x, y, r, setStrokeColor(color, width, alpha))
    }

    // ---- per-frame primitive slide-head counter (open addressing, no allocation) ----

    private fun slideCountInc(key: Long) {
        var idx = (key xor (key ushr 32)).toInt() and (SLIDE_MAP_SIZE - 1)
        while (true) {
            val k = slideCountKeys[idx]
            if (k == key) {
                slideCountVals[idx] = slideCountVals[idx] + 1
                return
            }
            if (k == EMPTY_KEY) {
                slideCountKeys[idx] = key
                slideCountVals[idx] = 1
                return
            }
            idx = (idx + 1) and (SLIDE_MAP_SIZE - 1)
        }
    }

    private fun slideCountGet(key: Long): Int {
        var idx = (key xor (key ushr 32)).toInt() and (SLIDE_MAP_SIZE - 1)
        while (true) {
            val k = slideCountKeys[idx]
            if (k == key) return slideCountVals[idx]
            if (k == EMPTY_KEY) return 0
            idx = (idx + 1) and (SLIDE_MAP_SIZE - 1)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Static layer (web: rebuildStaticLayer)
    // ---------------------------------------------------------------------------------------

    private fun rebuildStaticLayer(showKeyHints: Boolean) {
        val w = width
        val h = height
        val dpr = mapper.densityScale
        val pw = (w * dpr).roundToInt().coerceAtLeast(1)
        val ph = (h * dpr).roundToInt().coerceAtLeast(1)
        var bmp = staticLayer
        if (bmp == null || bmp.width != pw || bmp.height != ph) {
            bmp?.let { if (!it.isRecycled) it.recycle() }
            bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            staticLayer = bmp
        }
        val canvas = Canvas(bmp)
        val cx = mapper.centerX
        val cy = mapper.centerY
        val R = mapper.ringRadius
        val screenR = R * SCREEN_OUTER_R

        canvas.save()
        canvas.scale(dpr, dpr)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        // 1. Bright Daylight Backdrop (MiaM1ku Light)
        canvas.drawRect(0f, 0f, w, h, setFillColor(rgb("#f4f6fb")))
        val maxDim = max(w, h)
        val aura1 = RadialGradient(
            w * 0.2f, h * 0.16f, maxDim * 0.58f,
            intArrayOf(argb(0.18f, 56, 189, 248), argb(0f, 244, 246, 251)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        fillPaint.shader = aura1; fillPaint.color = Color.WHITE; fillPaint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, fillPaint)
        val aura2 = RadialGradient(
            w * 0.84f, h * 0.82f, maxDim * 0.55f,
            intArrayOf(argb(0.14f, 244, 114, 182), argb(0f, 244, 246, 251)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        fillPaint.shader = aura2; fillPaint.color = Color.WHITE; fillPaint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, fillPaint)
        fillPaint.shader = null

        // 2. Authentic maimai DX White Cabinet Outer Housing Ring (baked ONCE with soft drop shadow)
        val housingGrad = LinearGradient(
            cx - R * 1.4f, cy - R * 1.4f, cx + R * 1.4f, cy + R * 1.4f,
            intArrayOf(rgb("#eef2fa"), rgb("#dbe3f1"), rgb("#c5d0e4")),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        fillPaint.shader = housingGrad
        fillPaint.color = Color.WHITE
        fillPaint.alpha = 255
        fillPaint.setShadowLayer(20f * 1f, 0f, 5f, argb(0.20f, 22, 32, 60))
        canvas.drawCircle(cx, cy, R * BEZEL_HOUSING_OUTER, fillPaint)
        fillPaint.clearShadowLayer()
        fillPaint.shader = null

        // Recessed dark bezel trench where the 8 physical buttons sit
        canvas.drawCircle(cx, cy, R * (BTN_OUTER_R + 0.015f), setFillColor(rgb("#334155")))

        // Punch a razor-clean transparent circular window for the BGA layer
        canvas.drawCircle(cx, cy, screenR, clearPaint)

        // Subtle inner bezel glass rim around the circular cutout
        canvas.drawCircle(cx, cy, screenR, setStrokeColor(argb(0.72f, 15, 23, 42), 2.5f))

        // Subtle concentric & radial playfield guide lines baked once inside the transparent screen
        val guides = Path()
        for (frac in floatArrayOf(0.25f, 0.58f, 0.85f)) {
            guides.addCircle(cx, cy, R * frac, Path.Direction.CW)
        }
        for (i in 0 until 8) {
            val a = BUTTON_ANGLES[i]
            guides.moveTo(cx + cos(a) * R * 0.25f, cy + sin(a) * R * 0.25f)
            guides.lineTo(cx + cos(a) * R, cy + sin(a) * R)
        }
        canvas.drawPath(guides, setStrokeColor(argb(0.11f, 148, 197, 255), 1f))

        // 3. 8 Chunky Raised White Physical Arcade Buttons
        val labelSize = max(11f, (R * 0.085f).roundToInt().toFloat())
        for (i in 0 until 8) {
            val a0 = (-Math.PI / 2 + i * (Math.PI / 4) + BTN_HALF_GAP.toDouble()).toFloat()
            val a1 = (-Math.PI / 2 + (i + 1) * (Math.PI / 4) - BTN_HALF_GAP.toDouble()).toFloat()
            val midA = (a0 + a1) * 0.5f

            val path = buildCurvedButtonPath(cx, cy, R * BTN_INNER_R, R * BTN_OUTER_R, a0, a1)
            val capGrad = LinearGradient(
                cx + cos(midA) * R * BTN_INNER_R, cy + sin(midA) * R * BTN_INNER_R,
                cx + cos(midA) * R * BTN_OUTER_R, cy + sin(midA) * R * BTN_OUTER_R,
                intArrayOf(rgb("#ffffff"), rgb("#f8fafc"), rgb("#e2e8f0")),
                floatArrayOf(0f, 0.65f, 1f), Shader.TileMode.CLAMP
            )
            fillPaint.shader = capGrad
            fillPaint.color = Color.WHITE
            fillPaint.alpha = 255
            canvas.drawPath(path, fillPaint)
            fillPaint.shader = null

            canvas.drawPath(path, setStrokeColor(argb(0.96f, 255, 255, 255), max(1.5f, R * 0.012f)))

            val seam = buildCurvedButtonPath(
                cx, cy, R * (BTN_INNER_R + 0.025f), R * (BTN_OUTER_R - 0.022f), a0 + 0.012f, a1 - 0.012f
            )
            canvas.drawPath(seam, setStrokeColor(argb(0.36f, 148, 163, 184), 1f))

            val labelR = R * ((BTN_INNER_R + BTN_OUTER_R) * 0.5f)
            val lx = cx + cos(midA) * labelR
            val ly = cy + sin(midA) * labelR
            textPaint.typeface = sansBold
            textPaint.textSize = labelSize
            textPaint.color = rgb("#475569")
            textPaint.alpha = 255
            drawTextCentered(canvas, if (showKeyHints) "${i + 1} (${BUTTON_KEYS[i]})" else "${i + 1}", lx, ly, textPaint)
        }

        canvas.restore()
        staticDirty = false
        lastKeyHints = showKeyHints
    }

    // ---------------------------------------------------------------------------------------
    // Main per-frame render (web: render())
    // ---------------------------------------------------------------------------------------

    fun render(
        canvas: Canvas,
        snap: FrameSnapshot?,
        settings: PlayerSettings,
        touches: List<InputDispatcher.TouchPoint>,
        showKeyHints: Boolean,
    ) {
        syncLayout()
        if (!skinsPreloaded) preloadSkins()
        val nowNs = System.nanoTime()
        if (lastFpsStamp > 0L) {
            val frameMs = (nowNs - lastFpsStamp) / 1_000_000f
            if (frameMs > 0.5f && frameMs < 250f) {
                val inst = 1000f / frameMs
                fpsSmooth = fpsSmooth * 0.9f + inst * 0.1f
            }
        }
        lastFpsStamp = nowNs

        if (!mapper.isReady) return
        if (staticDirty || lastKeyHints != showKeyHints) rebuildStaticLayer(showKeyHints)

        val cx = mapper.centerX
        val cy = mapper.centerY
        val R = mapper.ringRadius
        val screenR = mapper.screenRadius
        val noteScale = max(0.7f, min(1.45f, settings.noteScale.toFloat().let { if (it <= 0f) 1.05f else it }))

        // 1. Clear only the circular glass window (the opaque static layer blitted below overwrites
        //    everything outside it, so a full-screen CLEAR was pure overdraw), then draw the dark
        //    glass / BGA bitmap underlay and the static layer. All clips/shader are cached per layout.
        canvas.save()
        canvas.clipPath(holeClip)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        canvas.restore()
        if (!transparentHole) {
            val sh = glassShader
            if (sh != null) {
                fillPaint.shader = sh
                fillPaint.color = Color.WHITE
                fillPaint.alpha = 255
                canvas.drawCircle(cx, cy, screenR, fillPaint)
                fillPaint.shader = null
            }

            val bga = if (settings.showBga) bgaFrameProvider?.invoke() else null
            if (bgaFrameProvider != null) {
                bgaDiagTotal++
                if (bga == null) bgaDiagNull++
                if (bgaDiagTotal % 600 == 0) {
                    Log.i(
                        "MaiPerf",
                        "bgaDiag total=$bgaDiagTotal null=$bgaDiagNull showBga=${settings.showBga} " +
                            "dim=${settings.bgDim} w=$width h=$height"
                    )
                }
            }
            if (bga != null && !bga.isRecycled) {
                canvas.save()
                canvas.clipPath(bgaClip)
                val bw = bga.width.toFloat().coerceAtLeast(1f)
                val bh = bga.height.toFloat().coerceAtLeast(1f)
                val sc = max(width / bw, height / bh)
                val dw = bw * sc
                val dh = bh * sc
                rA.set((width - dw) * 0.5f, (height - dh) * 0.5f, (width + dw) * 0.5f, (height + dh) * 0.5f)
                bmpPaint.alpha = 255
                canvas.drawBitmap(bga, null, rA, bmpPaint)
                canvas.restore()
            }
        }
        // web: #stageBgaDim overlay — rgba(6, 10, 18, settings.bg_dim) over the BGA stage.
        // Drawn before the static layer, so it dims the circular glass window in both modes:
        //  · bitmap mode   → over the BGA bitmap / dark glass fallback
        //  · transparent   → a translucent dark circle composited over the BGA surface behind us
        //                    (the static layer's opaque housing is drawn on top afterwards).
        if (settings.showBga) {
            val dim = settings.bgDim.toFloat().coerceIn(0f, 1f)
            if (dim > 0.001f) {
                canvas.drawCircle(cx, cy, screenR, setFillColor(argb(dim, 6, 10, 18)))
            }
        }
        val staticBmp = staticLayer
        if (staticBmp != null && !staticBmp.isRecycled) {
            rA.set(0f, 0f, width, height)
            bmpPaint.alpha = 255
            canvas.drawBitmap(staticBmp, null, rA, bmpPaint)
        }

        // 2. Dynamic LED button press & judgment flash overlays
        drawDynamicButtonLeds(
            canvas, cx, cy, R,
            snap?.activeButtonMask ?: 0,
            snap?.effects ?: emptyList(),
            showKeyHints
        )

        // 3. Real 33-zone ITO capacitive sensor highlight
        val sensorLo = snap?.activeSensorMaskLo ?: 0L
        val sensorHi = snap?.activeSensorMaskHi ?: 0L
        if (settings.showSensors || sensorLo != 0L || sensorHi != 0L) {
            drawSensorPolygons(canvas, cx, cy, R, sensorLo, sensorHi, settings.showSensors)
        }

        // 4. Cached Center HUD
        if (snap != null) {
            drawCenterHudCached(canvas, cx, cy, R, snap, settings.centerDisplay)
        }

        // 5. Official Judgment Ring (outline.png) cleanly inside the 1.125R glass screen
        drawJudgmentRing(canvas, cx, cy, R, snap?.activeButtonMask ?: 0)

        // 6. Notes in canonical arcade layer order:
        //    Slides → EACH guide arcs → Holds → Touch/TouchHolds → Taps/Stars
        if (snap != null && snap.notes.isNotEmpty()) {
            slidesBuf.clear()
            holdsBuf.clear()
            touchBuf.clear()
            tapsBuf.clear()
            java.util.Arrays.fill(slideCountKeys, EMPTY_KEY)

            for (n in snap.notes) {
                when (n.kind) {
                    "Slide" -> {
                        slidesBuf.add(n)
                        slideCountInc(slideKey(n.button, n.time))
                    }
                    "Hold" -> holdsBuf.add(n)
                    "Touch", "TouchHold" -> touchBuf.add(n)
                    else -> tapsBuf.add(n)
                }
            }

            for (i in slidesBuf.indices) drawSlide(canvas, cx, cy, R, noteScale, slidesBuf[i])

            drawEachGuideArcs(canvas, cx, cy, R, tapsBuf, holdsBuf)

            for (i in holdsBuf.indices) drawHold(canvas, cx, cy, R, noteScale, holdsBuf[i])
            for (i in touchBuf.indices) drawTouchNote(canvas, cx, cy, R, noteScale, touchBuf[i])
            for (i in tapsBuf.indices) drawTap(canvas, cx, cy, R, noteScale, tapsBuf[i])
        }

        // 7. Judgment Popups, Hit Bursts & Fireworks
        if (snap != null && snap.effects.isNotEmpty()) {
            for (eff in snap.effects) drawEffect(canvas, cx, cy, R, noteScale, eff, settings.showFastLate)
        }

        // 8. Live Touch Finger Points
        if (settings.showTouchPoints && touches.isNotEmpty()) {
            for (pt in touches) {
                val px = cx + pt.x * R
                val py = cy + pt.y * R
                val rad = R * 0.09f
                drawCircleFill(canvas, px, py, rad, argb(0.22f, 56, 189, 248))
                drawCircleStroke(canvas, px, py, rad, argb(0.88f, 125, 211, 252), 2f)
            }
        }

        // 9. Optional Compact FPS Pill (top-right corner)
        if (settings.showFps) {
            val fpsVal = fpsSmooth.roundToInt()
            val pillW = 68f
            val pillH = 22f
            val px = width - pillW - 10f
            val py = 10f
            rA.set(px, py, px + pillW, py + pillH)
            canvas.drawRoundRect(rA, 11f, 11f, setFillColor(argb(0.62f, 15, 23, 42)))
            textPaint.typeface = monoBold
            textPaint.textSize = 11f
            textPaint.color = when {
                fpsVal >= 55 -> rgb("#4ade80")
                fpsVal >= 38 -> rgb("#facc15")
                else -> rgb("#fb7185")
            }
            textPaint.alpha = 255
            drawTextCentered(canvas, "$fpsVal FPS", px + pillW * 0.5f, py + pillH * 0.5f + 0.5f, textPaint)
        }
    }

    // ---------------------------------------------------------------------------------------
    // 2. Dynamic button LEDs (web: drawDynamicButtonLeds)
    // ---------------------------------------------------------------------------------------

    private fun drawDynamicButtonLeds(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        activeButtonMask: Int,
        effects: List<JudgeEffect>,
        showKeyHints: Boolean,
    ) {
        java.util.Arrays.fill(ledFlashSet, false)
        ledFlashAlpha.fill(0f)

        for (eff in effects) {
            val b = eff.button
            if (b == null || b < 0 || b >= 8 || eff.age > 0.26f) continue
            if (eff.judgment == "Miss") continue
            val alpha = max(0f, 1f - eff.age / 0.26f)
            if (alpha > ledFlashAlpha[b]) {
                ledFlashAlpha[b] = alpha
                ledFlashSet[b] = true
                ledFlashColor[b] = when (eff.judgment) {
                    "CriticalPerfect" -> COL_YELLOW
                    "PerfectHigh", "PerfectLow" -> COL_ORANGE
                    "Good" -> COL_GREEN
                    else -> COL_PINK
                }
            }
        }

        val labelSize = max(11f, (R * 0.085f).roundToInt().toFloat())
        for (i in 0 until 8) {
            val active = (activeButtonMask and (1 shl i)) != 0
            val hasFlash = ledFlashSet[i]
            if (!active && !hasFlash) continue

            val a0 = (-Math.PI / 2 + i * (Math.PI / 4) + BTN_HALF_GAP.toDouble()).toFloat()
            val a1 = (-Math.PI / 2 + (i + 1) * (Math.PI / 4) - BTN_HALF_GAP.toDouble()).toFloat()
            val midA = (a0 + a1) * 0.5f

            val path = buttonPaths[i] ?: buildCurvedButtonPath(cx, cy, R * BTN_INNER_R, R * BTN_OUTER_R, a0, a1)
            if (hasFlash) {
                canvas.drawPath(path, setFillColor(ledFlashColor[i], 0.38f + ledFlashAlpha[i] * 0.55f))
            } else {
                canvas.drawPath(path, setFillColor(COL_CYAN, 0.85f))
            }
            canvas.drawPath(path, setStrokeColor(COL_WHITE, 2f))

            val labelR = R * ((BTN_INNER_R + BTN_OUTER_R) * 0.5f)
            textPaint.typeface = sansBold
            textPaint.textSize = labelSize
            textPaint.color = COL_WHITE
            textPaint.alpha = 255
            drawTextCentered(
                canvas,
                if (showKeyHints) "${i + 1} (${BUTTON_KEYS[i]})" else "${i + 1}",
                cx + cos(midA) * labelR, cy + sin(midA) * labelR, textPaint
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // 3. Sensor polygons (web: drawSensorPolygons)
    // ---------------------------------------------------------------------------------------

    private fun sensorActive(index: Int, lo: Long, hi: Long): Boolean =
        if (index < 32) ((lo ushr index) and 1L) != 0L else ((hi ushr (index - 32)) and 1L) != 0L

    private fun drawSensorPolygons(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        lo: Long,
        hi: Long,
        showAllOutlines: Boolean,
    ) {
        for (sp in sensorPolys) {
            val active = sensorActive(sp.index, lo, hi)
            if (active) {
                canvas.drawPath(sp.path, setFillColor(argb(0.24f, 56, 189, 248)))
                canvas.drawPath(sp.path, setStrokeColor(argb(0.65f, 125, 211, 252), 1.6f))
            } else if (showAllOutlines) {
                canvas.drawPath(sp.path, setStrokeColor(argb(0.20f, 148, 163, 184), 1f))
            }
        }

        val sensorList = sensors
        if (showAllOutlines && sensorList.isNotEmpty()) {
            textPaint.typeface = sansRegular
            textPaint.textSize = max(9f, (R * 0.042f).roundToInt().toFloat())
            for (s in sensorList) {
                val active = sensorActive(s.index, lo, hi)
                textPaint.color = if (active) rgb("#e0f2fe") else argb(0.45f, 148, 163, 184)
                textPaint.alpha = 255
                drawTextCentered(canvas, s.name, cx + s.x * R, cy + s.y * R, textPaint)
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // 4. Cached Center HUD (web: drawCenterHudCached)
    // ---------------------------------------------------------------------------------------

    private fun drawCenterHudCached(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        snap: FrameSnapshot,
        mode: CenterDisplayMode,
    ) {
        val sc = snap.score
        var topLabel = "ACHIEVEMENT"
        var mainText = String.format(Locale.US, "%.4f%%", sc.achievement)
        var mainColor = "#f8fafc"
        var subText = if (sc.combo > 0) "${sc.combo} COMBO" else sc.rank

        when (mode) {
            CenterDisplayMode.ACH_SUB_101 -> {
                topLabel = "THEORETICAL MAX"
                mainText = String.format(Locale.US, "%.4f%%", sc.achievementSub101)
                mainColor = if (sc.achievementSub101 >= 100.5) "#fde047" else "#f8fafc"
                subText = if (sc.combo > 0) "${sc.combo} COMBO" else sc.clearLamp
            }
            CenterDisplayMode.COMBO -> {
                topLabel = if (sc.clearLamp == "AP+" || sc.clearLamp == "AP") "ALL PERFECT" else "COMBO"
                mainText = "${sc.combo}"
                mainColor = if (sc.clearLamp.startsWith("AP")) "#fde047" else "#38bdf8"
                subText = String.format(Locale.US, "%.2f%%", sc.achievement)
            }
            CenterDisplayMode.DX_SCORE -> {
                val stars = "✦".repeat(sc.dxStars.coerceIn(0, 16))
                topLabel = "DX SCORE $stars"
                mainText = "${sc.dxScore} / ${sc.maxDxScore}"
                mainColor = "#4ade80"
                subText = String.format(Locale.US, "%.2f%%", sc.achievement)
            }
            CenterDisplayMode.ACH_ADD -> Unit
        }

        val key = "$mode|$mainText|$subText|$mainColor"
        if (key != lastHudKey) {
            lastHudKey = key
            val dpr = mapper.densityScale
            val pw = ceil(hudW * dpr).toInt().coerceAtLeast(1)
            val ph = ceil(hudH * dpr).toInt().coerceAtLeast(1)
            var bmp = hudBitmap
            if (bmp == null || bmp.width != pw || bmp.height != ph) {
                bmp?.let { if (!it.isRecycled) it.recycle() }
                bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                hudBitmap = bmp
            }
            val hctx = Canvas(bmp)
            hctx.save()
            hctx.scale(dpr, dpr)
            hctx.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

            val topFont = max(9f, min(14f, (R * 0.056f).roundToInt().toFloat()))
            val mainFont = max(15f, min(34f, (R * 0.125f).roundToInt().toFloat()))
            val subFont = max(10f, min(18f, (R * 0.068f).roundToInt().toFloat()))
            val lineGap = max(R * 0.155f, mainFont * 0.94f)

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.alpha = 255
            textPaint.typeface = sansBold
            textPaint.textSize = topFont
            textPaint.color = argb(0.75f, 203, 213, 225)
            drawTextCentered(hctx, topLabel, hudW * 0.5f, hudH * 0.5f - lineGap, textPaint)

            textPaint.typeface = monoBold
            textPaint.textSize = mainFont
            textPaint.color = rgb(mainColor)
            drawTextCentered(hctx, mainText, hudW * 0.5f, hudH * 0.5f, textPaint)

            textPaint.typeface = sansBold
            textPaint.textSize = subFont
            textPaint.color = argb(0.86f, 226, 232, 240)
            drawTextCentered(hctx, subText, hudW * 0.5f, hudH * 0.5f + lineGap, textPaint)
            hctx.restore()
        }

        val bmp = hudBitmap ?: return
        if (bmp.isRecycled) return
        rA.set(cx - hudW * 0.5f, cy - hudH * 0.5f, cx + hudW * 0.5f, cy + hudH * 0.5f)
        bmpPaint.alpha = 255
        canvas.drawBitmap(bmp, null, rA, bmpPaint)
    }

    // ---------------------------------------------------------------------------------------
    // 5. Judgment ring (web: drawJudgmentRing)
    // ---------------------------------------------------------------------------------------

    private fun drawJudgmentRing(canvas: Canvas, cx: Float, cy: Float, R: Float, activeButtonMask: Int) {
        val outlineImg = getSkin("outline")
        if (outlineImg != null) {
            val drawSize = R * OUTLINE_DRAW_DIAMETER_RATIO
            rA.set(cx - drawSize * 0.5f, cy - drawSize * 0.5f, cx + drawSize * 0.5f, cy + drawSize * 0.5f)
            bmpPaint.alpha = 255
            canvas.drawBitmap(outlineImg, null, rA, bmpPaint)
        } else {
            canvas.drawCircle(cx, cy, R, setStrokeColor(argb(0.88f, 241, 245, 249), max(3f, R * 0.022f)))
        }

        if (activeButtonMask != 0) {
            for (i in 0 until 8) {
                if ((activeButtonMask and (1 shl i)) == 0) continue
                val a = BUTTON_ANGLES[i]
                val bx = cx + cos(a) * R
                val by = cy + sin(a) * R
                drawCircleFill(canvas, bx, by, R * 0.045f, rgb("#38bdf8"))
                drawCircleStroke(canvas, bx, by, R * 0.045f, rgb("#ffffff"), 2f)
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Guide arcs (web: drawEachGuideArcs)
    // ---------------------------------------------------------------------------------------

    private fun drawEachGuideArcs(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        taps: List<RenderNote>,
        holds: List<RenderNote>,
    ) {
        for (i in 0 until guideCount) guideBuckets[i].clear()
        guideCount = 0
        addEachGuides(taps)
        addEachGuides(holds)
        if (guideCount == 0) return

        val lineWidth = max(2.2f, R * 0.016f)
        for (gi in 0 until guideCount) {
            val g = guideBuckets[gi]
            if (g.size < 2) continue
            val p = g[0].progress
            val moveP = max(0f, (p - 0.25f) / 0.75f)
            val arcR = (0.25f + min(1f, moveP) * 0.75f) * R
            val alpha = min(0.88f, max(0f, p * 3.0f))
            java.util.Arrays.fill(guidePresent, false)
            for (n in g) guidePresent[((n.button % 8) + 8) % 8] = true
            var prev = -1
            for (b in 0 until 8) {
                if (!guidePresent[b]) continue
                if (prev >= 0) {
                    val a0 = BUTTON_ANGLES[prev]
                    val a1 = BUTTON_ANGLES[b]
                    val ccw = a1 - a0 > Math.PI.toFloat()
                    rA.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
                    val startDeg = deg(a0)
                    val sweepDeg = if (ccw) -(360f - deg(a1 - a0)) else deg(a1 - a0)
                    canvas.drawArc(rA, startDeg, sweepDeg, false, setStrokeColor(argb(alpha, 253, 224, 71), lineWidth))
                }
                prev = b
            }
        }
    }

    private fun addEachGuides(list: List<RenderNote>) {
        for (n in list) {
            if (!n.isEach || n.progress < 0f || n.progress > 1.05f) continue
            val key = Math.round(n.time * 400.0)
            var idx = -1
            for (i in 0 until guideCount) {
                if (guideKeys[i] == key) { idx = i; break }
            }
            if (idx < 0) {
                if (guideCount >= GUIDE_BUCKETS) continue
                idx = guideCount++
                guideKeys[idx] = key
                guideBuckets[idx].clear()
            }
            guideBuckets[idx].add(n)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Taps / Stars (web: drawTap)
    // ---------------------------------------------------------------------------------------

    private fun drawFallbackStar(canvas: Canvas, radius: Float, fill: Int, alpha: Float = 1f) {
        val p = starPath
        p.reset()
        for (i in 0 until 10) {
            val rr = if (i % 2 == 0) radius else radius * 0.46f
            val a = (i * Math.PI / 5 - Math.PI / 2).toFloat()
            if (i == 0) p.moveTo(cos(a) * rr, sin(a) * rr) else p.lineTo(cos(a) * rr, sin(a) * rr)
        }
        p.close()
        canvas.drawPath(p, setFillColor(fill, alpha))
        canvas.drawPath(p, setStrokeColor(COL_WHITE, 2.4f, alpha))
    }

    private fun drawTap(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        noteScale: Float,
        note: RenderNote,
    ) {
        val px = cx + note.x * R
        val py = cy + note.y * R
        // Official maimai DX spawn-then-fly: grows 0.2 -> 1.0 during p ∈ [0, 0.25], then travels at 100% size
        val spawnScale = if (note.progress < 0.25f) {
            max(0.2f, min(1.0f, 0.2f + (max(0f, note.progress) / 0.25f) * 0.8f))
        } else 1.0f
        val alpha = max(0f, min(1f, (note.progress + 0.06f) * 5.0f))

        if (note.isStar) {
            val size = R * 0.285f * noteScale * spawnScale
            val isDouble = slideCountGet(slideKey(note.button, note.time)) >= 2
            val starKey: String = if (note.isBreak) {
                if (isDouble) "star_break_double" else "star_break"
            } else if (note.isEach) {
                if (isDouble) "star_each_double" else "star_each"
            } else {
                if (isDouble) "star_double" else "star"
            }
            val img = getSkin(starKey)
            val exImg = if (note.isEx) getSkin("star_ex") else null

            canvas.save()
            canvas.translate(px, py)
            canvas.rotate(deg(note.starAngle))
            if (exImg != null) {
                val es = size * 1.14f
                drawBitmapCentered(canvas, exImg, 0f, 0f, es, es, alpha)
            }
            if (img != null) {
                drawBitmapCentered(canvas, img, 0f, 0f, size, size, alpha)
            } else {
                drawFallbackStar(
                    canvas, size * 0.5f,
                    if (note.isBreak) COL_TAP_ORANGE else if (note.isEach) COL_YELLOW else COL_CYAN,
                    alpha
                )
            }
            canvas.restore()
            return
        }

        val size = R * 0.258f * noteScale * spawnScale
        val tapKey: String = if (note.isBreak) "tap_break" else if (note.isEach) "tap_each" else "tap"
        val img = getSkin(tapKey)
        val exImg = if (note.isEx) getSkin("tap_ex") else null

        if (exImg != null) {
            val es = size * 1.14f
            drawBitmapCentered(canvas, exImg, px, py, es, es, alpha)
        }
        if (img != null) {
            drawBitmapCentered(canvas, img, px, py, size, size, alpha)
        } else {
            val nr = size * 0.48f
            drawCircleFill(
                canvas, px, py, nr,
                if (note.isBreak) COL_TAP_ORANGE else if (note.isEach) COL_YELLOW else COL_TAP_PINK, alpha
            )
            drawCircleStroke(canvas, px, py, nr, COL_WHITE, max(2f, nr * 0.2f), alpha)
            drawCircleFill(canvas, px, py, nr * 0.55f, COL_DARK, alpha)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Holds (web: drawHold / drawHold3Slice)
    // ---------------------------------------------------------------------------------------

    private fun drawHold(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        noteScale: Float,
        note: RenderNote,
    ) {
        val a = BUTTON_ANGLES[((note.button % 8) + 8) % 8]
        val headMove = max(0f, min(1f, (note.progress - 0.25f) / 0.75f))
        val tailMove = max(0f, min(1f, (note.tailProgress - 0.25f) / 0.75f))
        val headR = (0.25f + headMove * 0.75f) * R
        val tailR = (0.25f + tailMove * 0.75f) * R
        val spawnScale = if (note.progress < 0.25f) {
            max(0.25f, min(1.0f, 0.25f + (max(0f, note.progress) / 0.25f) * 0.75f))
        } else 1.0f

        val w = R * 0.258f * noteScale * spawnScale
        val len = max(w * 0.65f, headR - tailR + w * 0.5f)
        val midR = (headR + tailR) * 0.5f

        val isDropped = note.holdRatio > 0.015f && !note.isHolding
        val holdKey: String = if (isDropped) "hold_off" else if (note.isBreak) {
            if (note.isHolding) "hold_break_on" else "hold_break"
        } else if (note.isEach) {
            if (note.isHolding) "hold_each_on" else "hold_each"
        } else {
            if (note.isHolding) "hold_on" else "hold"
        }

        val img = getSkin(holdKey)
        val exImg = if (note.isEx) getSkin("hold_ex") else null

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(deg(a + Math.PI.toFloat() / 2f))

        val yTop = -midR - len * 0.5f
        if (img != null) {
            if (exImg != null) {
                drawHold3Slice(canvas, exImg, -w * 0.54f, yTop - w * 0.04f, w * 1.08f, len + w * 0.08f)
            }
            drawHold3Slice(canvas, img, -w * 0.5f, yTop, w, len)
        } else {
            rA.set(-w * 0.45f, yTop, w * 0.45f, yTop + len)
            canvas.drawRoundRect(
                rA, w * 0.35f, w * 0.35f,
                setFillColor(
                    if (isDropped) argb(0.4f, 148, 163, 184) else argb(0.45f, 255, 92, 168)
                )
            )
            canvas.drawRoundRect(
                rA, w * 0.35f, w * 0.35f,
                setStrokeColor(
                    if (isDropped) COL_SLATE else if (note.isEach) COL_YELLOW else COL_TAP_PINK, 3f
                )
            )
        }

        if (note.isHolding) {
            drawCircleStroke(canvas, 0f, -headR, w * 0.52f, argb(0.9f, 254, 240, 138), 3f)
        }
        canvas.restore()
    }

    private fun drawHold3Slice(
        canvas: Canvas,
        img: Bitmap,
        dx: Float,
        dy: Float,
        dw: Float,
        dh: Float,
    ) {
        val capH = min(dh * 0.48f, dw * (HOLD_CAP_SRC.toFloat() / HOLD_SRC_W.toFloat()))
        val midH = max(0f, dh - capH * 2f)
        bmpPaint.alpha = 255

        sA.set(0, 0, HOLD_SRC_W, HOLD_CAP_SRC)
        rA.set(dx, dy, dx + dw, dy + capH)
        canvas.drawBitmap(img, sA, rA, bmpPaint)

        if (midH > 0.5f) {
            sA.set(0, HOLD_CAP_SRC, HOLD_SRC_W, HOLD_CAP_SRC + HOLD_MID_SRC)
            rA.set(dx, dy + capH, dx + dw, dy + capH + midH)
            canvas.drawBitmap(img, sA, rA, bmpPaint)
        }

        sA.set(0, HOLD_SRC_H - HOLD_CAP_SRC, HOLD_SRC_W, HOLD_SRC_H)
        rA.set(dx, dy + dh - capH, dx + dw, dy + dh)
        canvas.drawBitmap(img, sA, rA, bmpPaint)
    }

    // ---------------------------------------------------------------------------------------
    // Slides (web: drawSlide / drawChevronList)
    // ---------------------------------------------------------------------------------------

    private fun drawSlide(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        noteScale: Float,
        note: RenderNote,
    ) {
        val cached = slideCache[note.id] ?: return

        val slideKey = if (note.isBreak) "slide_break" else if (note.isEach) "slide_each" else "slide"
        val chevImg = getSkin(slideKey)

        val chevH = R * 0.195f * noteScale
        val chevW = chevH * (70f / 94f)
        val baseAlpha = max(0.18f, note.slideAlpha)
        val fallbackColor = if (note.isBreak) COL_SLIDE_ORANGE else if (note.isEach) COL_YELLOW else COL_CYAN

        if (cached.wifiLeft.isNotEmpty()) {
            drawChevronList(canvas, cx, cy, R, cached.wifiLeft, note.slideClearedU, chevImg, chevW * 0.78f, chevH * 0.78f, baseAlpha * 0.85f, fallbackColor)
            drawChevronList(canvas, cx, cy, R, cached.wifiRight, note.slideClearedU, chevImg, chevW * 0.78f, chevH * 0.78f, baseAlpha * 0.85f, fallbackColor)
        }

        drawChevronList(canvas, cx, cy, R, cached.main, note.slideClearedU, chevImg, chevW, chevH, baseAlpha, fallbackColor)

        if (note.slideStarU >= 0f) {
            val sx = cx + note.x * R
            val sy = cy + note.y * R
            val starSize = R * 0.285f * noteScale * (if (note.slideStarU > 0f) 1.05f else 0.92f)
            val starKey = if (note.isBreak) "star_break" else if (note.isEach) "star_each" else "star"
            val starImg = getSkin(starKey)
            val alpha = min(1f, baseAlpha + 0.15f)

            canvas.save()
            canvas.translate(sx, sy)
            canvas.rotate(deg(note.starAngle + note.slideStarU * 8f))
            if (starImg != null) {
                drawBitmapCentered(canvas, starImg, 0f, 0f, starSize, starSize, alpha)
            } else {
                drawFallbackStar(
                    canvas, starSize * 0.5f,
                    if (note.isBreak) COL_SLIDE_ORANGE else if (note.isEach) COL_YELLOW else COL_CYAN,
                    alpha
                )
            }
            canvas.restore()
        }
    }

    private fun drawChevronList(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        list: List<ChevronSample>,
        clearedU: Float,
        img: Bitmap?,
        w: Float,
        h: Float,
        alpha: Float,
        fallbackColor: Int,
    ) {
        val a = alpha.coerceIn(0f, 1f)
        for (c in list) {
            if (c.u < clearedU) continue
            val px = cx + c.x * R
            val py = cy + c.y * R
            canvas.save()
            canvas.translate(px, py)
            if (img != null) {
                canvas.rotate(deg(c.angle + Math.PI.toFloat()))
                drawBitmapCentered(canvas, img, 0f, 0f, w, h, a)
            } else {
                canvas.rotate(deg(c.angle))
                val p = chevronPath
                p.reset()
                p.moveTo(-w * 0.45f, -h * 0.4f)
                p.lineTo(w * 0.35f, 0f)
                p.lineTo(-w * 0.45f, h * 0.4f)
                canvas.drawPath(p, setStrokeColor(fallbackColor, max(2.5f, R * 0.022f), a))
            }
            canvas.restore()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Touch / TouchHold notes (web: drawTouchNote)
    // ---------------------------------------------------------------------------------------

    private fun drawTouchNote(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        noteScale: Float,
        note: RenderNote,
    ) {
        val px = cx + note.x * R
        val py = cy + note.y * R
        val p = max(0f, min(1f, note.progress))
        val isHold = note.kind == "TouchHold"
        val isDropped = isHold && note.holdRatio > 0.015f && !note.isHolding

        val borderSize = R * 0.40f * noteScale
        val petalW = R * 0.175f * noteScale
        val petalH = petalW * (82f / 112f)
        val spread = (1.0f - p) * R * 0.165f * noteScale + petalH * 0.58f

        canvas.save()
        canvas.translate(px, py)

        val borderImg = if (isHold) {
            getSkin(if (isDropped) "touchhold_off" else "touchhold_border")
        } else {
            getSkin(if (note.isEach) "touch_border_each" else "touch_border")
        }
        if (borderImg != null) {
            drawBitmapCentered(
                canvas, borderImg, 0f, 0f, borderSize, borderSize,
                if (isDropped) 0.55f else 0.42f + p * 0.55f
            )
        }

        val petalsAlpha = if (isDropped) 0.45f else min(1f, p * 2.4f)
        val singlePetalImg = if (isHold) null else getSkin(if (note.isEach) "touch_each" else "touch")

        for (k in 0 until 4) {
            val petalImg = if (isHold) getSkin("touchhold_$k") else singlePetalImg
            canvas.save()
            canvas.rotate(
                deg(
                    if (isHold) (-3f * Math.PI.toFloat() / 4f + k * Math.PI.toFloat() / 2f)
                    else (k * Math.PI.toFloat() / 2f)
                )
            )
            if (petalImg != null) {
                rA.set(-petalW * 0.5f, spread - petalH * 0.5f, petalW * 0.5f, spread + petalH * 0.5f)
                bmpPaint.alpha = (petalsAlpha * 255f).roundToInt()
                canvas.drawBitmap(petalImg, null, rA, bmpPaint)
                bmpPaint.alpha = 255
            } else {
                val tri = touchTriPath
                tri.reset()
                tri.moveTo(0f, spread - petalH * 0.45f)
                tri.lineTo(-petalW * 0.45f, spread + petalH * 0.45f)
                tri.lineTo(petalW * 0.45f, spread + petalH * 0.45f)
                tri.close()
                canvas.drawPath(tri, setFillColor(if (note.isEach) COL_YELLOW else COL_MINT, petalsAlpha))
            }
            canvas.restore()
        }

        val ptImg = getSkin(if (note.isEach) "touch_point_each" else "touch_point")
        val ptSize = R * 0.068f * noteScale
        if (ptImg != null) {
            drawBitmapCentered(canvas, ptImg, 0f, 0f, ptSize, ptSize)
        } else {
            drawCircleFill(canvas, 0f, 0f, ptSize * 0.4f, COL_WHITE)
        }

        if (isHold && (note.holdRatio > 0f || note.isHolding)) {
            val rr = borderSize * 0.54f
            rA.set(-rr, -rr, rr, rr)
            val sweep = 360f * max(0.05f, note.holdRatio)
            canvas.drawArc(
                rA, -90f, sweep, false,
                setStrokeColor(if (note.isHolding) COL_GREEN else COL_TANGERINE, max(4f, R * 0.028f))
            )
        }

        if (note.hasFireworks) {
            val rr = borderSize * 0.58f
            val pnt = setStrokeColor(COL_PINK, 2.2f)
            pnt.pathEffect = DashPathEffect(floatArrayOf(5f, 5f), 0f)
            canvas.drawCircle(0f, 0f, rr, pnt)
            pnt.pathEffect = null
        }

        canvas.restore()
    }

    // ---------------------------------------------------------------------------------------
    // Judgment popups / bursts / fireworks (web: drawEffect)
    // ---------------------------------------------------------------------------------------

    private fun drawEffect(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        R: Float,
        noteScale: Float,
        eff: JudgeEffect,
        showFastLate: Boolean,
    ) {
        val t = min(1f, eff.age / 0.52f)
        val alpha = 1f - t * t
        val popScale = if (t < 0.14f) 0.72f + (t / 0.14f) * 0.36f else 1.08f - (t - 0.14f) * 0.12f
        val px = cx + eff.x * R
        val py = cy + eff.y * R

        var burstColor = COL_YELLOW
        var judgeKey = if (eff.isBreak) "judge_cp_break" else "judge_cp"
        when (eff.judgment) {
            "PerfectHigh", "PerfectLow" -> {
                burstColor = COL_ORANGE
                judgeKey = if (eff.isBreak) "judge_p_break" else "judge_p"
            }
            "GreatHigh", "GreatMid", "GreatLow" -> {
                burstColor = COL_PINK
                judgeKey = "judge_great"
            }
            "Good" -> {
                burstColor = COL_GREEN
                judgeKey = "judge_good"
            }
            "Miss" -> {
                burstColor = COL_SLATE
                judgeKey = "judge_miss"
            }
        }

        if (eff.judgment != "Miss") {
            val burstR = R * (0.09f + t * (if (eff.isBreak) 0.3f else 0.21f)) * noteScale
            drawCircleStroke(canvas, px, py, burstR, burstColor, max(2f, (1f - t) * (if (eff.isBreak) 8f else 5f)), alpha)
        }

        if (eff.hasFireworks) {
            val fwR = R * (0.12f + t * 0.44f)
            val pr = max(2f, R * 0.02f * (1f - t))
            for (k in 0 until 12) {
                val a = (k / 12f) * Math.PI.toFloat() * 2f + t * 0.4f
                val c = if (k % 2 == 0) COL_PINK else COL_CYAN
                drawCircleFill(canvas, px + cos(a) * fwR, py + sin(a) * fwR, pr, c, alpha)
            }
        }

        val pull = if (hypot(eff.x, eff.y) > 0.7f) 0.78f else 1.0f
        val tx = cx + eff.x * R * pull
        val ty = cy + eff.y * R * pull - t * R * 0.04f

        val jImg = getSkin(judgeKey)
        val jW = R * (if (eff.isBreak) 0.40f else 0.35f) * noteScale * popScale
        val jH = jW * (82f / 223f)
        if (jImg != null) {
            drawBitmapCentered(canvas, jImg, tx, ty, jW, jH, alpha)
        } else {
            textPaint.typeface = sansBold
            textPaint.textSize = max(11f, (R * 0.06f).roundToInt().toFloat())
            textPaint.color = burstColor
            textPaint.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
            drawTextCentered(canvas, if (eff.judgment == "CriticalPerfect") "CRITICAL" else eff.label, tx, ty, textPaint)
        }

        if (eff.isBreak && eff.breakScore > 0) {
            val bImg = getBreakScore(eff.breakScore)
            if (bImg != null) {
                val bw = R * 0.34f * noteScale * popScale
                val bh = bw * (bImg.height.toFloat() / max(1, bImg.width).toFloat())
                drawBitmapCentered(canvas, bImg, tx, ty + jH * 0.45f + bh * 0.5f, bw, bh, alpha)
            }
        }

        if (showFastLate && eff.fastLate != "Exact" && eff.judgment != "CriticalPerfect" && eff.judgment != "Miss") {
            val flImg = getSkin(if (eff.fastLate == "Fast") "fast" else "late")
            val fw = R * 0.25f * noteScale
            val fh = fw * (82f / 223f)
            if (flImg != null) {
                drawBitmapCentered(canvas, flImg, tx, ty - jH * 0.5f - fh * 0.85f + fh * 0.5f, fw, fh, alpha)
            }
        }
    }
}

/** All skin keys (same list as src/skin.ts). */
private val ALL_SKIN_KEYS: List<String> = listOf(
    "outline",
    "tap", "tap_each", "tap_break", "tap_ex",
    "hold", "hold_on", "hold_off", "hold_each", "hold_each_on", "hold_break", "hold_break_on", "hold_ex",
    "star", "star_double", "star_each", "star_each_double", "star_break", "star_break_double", "star_ex",
    "slide", "slide_each", "slide_break",
    "touch", "touch_each", "touch_point", "touch_point_each", "touch_border", "touch_border_each", "touch_just",
    "touchhold_0", "touchhold_1", "touchhold_2", "touchhold_3", "touchhold_border", "touchhold_off",
    "judge_cp", "judge_cp_break", "judge_p", "judge_p_break", "judge_great", "judge_good", "judge_miss",
    "fast", "late",
    "break_2600", "break_2550", "break_2500", "break_2000", "break_1500", "break_1250", "break_1000",
)

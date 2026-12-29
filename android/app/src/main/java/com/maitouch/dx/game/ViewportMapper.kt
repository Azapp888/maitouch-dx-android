package com.maitouch.dx.game

import android.graphics.RectF

/** Window inset pixels (px, not dp) that shrink the usable playfield. */
data class InsetsPx(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
) {
    companion object {
        val ZERO = InsetsPx()
    }
}

/**
 * 全机型圆盘适配核心 (all-device round playfield fitting).
 *
 * Mirrors src/renderer.ts `resize()`:
 *   ringRadius = min(availW, availH) / (BEZEL_HOUSING_OUTER * 2.02)   // 1.40 * 2.02 = 2.828
 *   center     = center of the available area after WindowInsets (systemBars | displayCutout)
 *   px→norm    = ((x - cx) / R, (y - cy) / R)   // r = 1.0 at the judgment ring
 *   scale      = min(displayDensity, 2.0)       // DPR capped at 2x (same as web `Math.min(dpr, 2)`)
 *
 * Coordinate spaces:
 *   • surface pixels ("px"): what MotionEvent / SurfaceView / Insets report. Fixed to the view size.
 *   • logical pixels ("logical"): surface px / scale. The renderer draws in this space after
 *     canvas.scale(scale, scale); it corresponds to CSS px in the web version.
 *
 * The available area is the full view minus insets, so the mapper is automatically correct for
 * portrait / landscape rotation, split-screen and multi-window (view simply becomes smaller),
 * foldables (inner display / hinge posture → view size + insets change → onSurfaceChanged), and
 * devices with display cutouts or gesture bars. Call [onSurfaceChanged] (GameSurfaceView does this
 * from surfaceChanged / onSizeChanged / onApplyWindowInsets) whenever any input changes; it is
 * cheap and thread-safe.
 */
class ViewportMapper {

    // ---- public state (safe to read from the render/input threads) ----
    @Volatile var surfaceWidthPx: Int = 0; private set
    @Volatile var surfaceHeightPx: Int = 0; private set
    /** Effective DPR used to convert px ↔ logical (capped at [DENSITY_CAP]). */
    @Volatile var densityScale: Float = 1f; private set
    /** Logical canvas size (= surface px / densityScale). */
    @Volatile var logicalWidth: Float = 0f; private set
    @Volatile var logicalHeight: Float = 0f; private set

    /** Logical-pixel bounds after inset subtraction (the "可用区"). */
    val available: RectF = RectF()
    val availablePx: RectF = RectF()
    @Volatile var insetLeftPx: Int = 0; private set
    @Volatile var insetTopPx: Int = 0; private set
    @Volatile var insetRightPx: Int = 0; private set
    @Volatile var insetBottomPx: Int = 0; private set

    /** Ring center in logical pixels. */
    @Volatile var centerX: Float = 0f; private set
    @Volatile var centerY: Float = 0f; private set
    /** Radius of r = 1.0 (judgment ring) in logical pixels. */
    @Volatile var ringRadius: Float = 0f; private set
    /** Radius of the glass screen (SCREEN_OUTER_R * ringRadius). */
    @Volatile var screenRadius: Float = 0f; private set
    /** Android display density (resources.displayMetrics.density), for reference only. */
    @Volatile var rawDensity: Float = 1f; private set

    /** Incremented whenever geometry actually changes. Renderer re-bakes on change. */
    @Volatile var version: Int = 0; private set

    @Synchronized
    fun onSurfaceChanged(widthPx: Int, heightPx: Int, insets: InsetsPx = currentInsets(), density: Float) {
        if (widthPx <= 0 || heightPx <= 0) return
        val scale = if (density.isFinite() && density > 0f) density.coerceIn(1f, DENSITY_CAP) else 1f
        val lw = widthPx.toFloat() / scale
        val lh = heightPx.toFloat() / scale

        // Insets can never eat the whole playfield (defensive: clamp to half the surface).
        val il = insets.left.coerceIn(0, widthPx / 2)
        val it = insets.top.coerceIn(0, heightPx / 2)
        val ir = insets.right.coerceIn(0, widthPx / 2)
        val ib = insets.bottom.coerceIn(0, heightPx / 2)
        val availPxW = (widthPx - il - ir).coerceAtLeast(1)
        val availPxH = (heightPx - it - ib).coerceAtLeast(1)
        val availW = availPxW / scale
        val availH = availPxH / scale

        val cx = (il + availPxW * 0.5f) / scale
        val cy = (it + availPxH * 0.5f) / scale
        // Full 1.40R cabinet housing fits edge-to-edge at ~98.5% of the min axis (web formula).
        val r = minOf(availW, availH) / (BEZEL_HOUSING_OUTER * FIT_AXIS_FACTOR)

        val changed = surfaceWidthPx != widthPx || surfaceHeightPx != heightPx ||
            densityScale != scale || insetLeftPx != il || insetTopPx != it ||
            insetRightPx != ir || insetBottomPx != ib ||
            centerX != cx || centerY != cy || ringRadius != r

        surfaceWidthPx = widthPx
        surfaceHeightPx = heightPx
        densityScale = scale
        logicalWidth = lw
        logicalHeight = lh
        rawDensity = if (density.isFinite() && density > 0f) density else 1f
        insetLeftPx = il
        insetTopPx = it
        insetRightPx = ir
        insetBottomPx = ib
        availablePx.set(il.toFloat(), it.toFloat(), (il + availPxW).toFloat(), (it + availPxH).toFloat())
        available.set(il / scale, it / scale, (il + availPxW) / scale, (it + availPxH) / scale)
        centerX = cx
        centerY = cy
        ringRadius = r
        screenRadius = r * SCREEN_OUTER_R
        if (changed) version++
    }

    /** Recomputes with new insets but the previous surface size/density. */
    fun updateInsets(insets: InsetsPx) {
        val w = surfaceWidthPx
        val h = surfaceHeightPx
        if (w > 0 && h > 0) {
            lastInsets = insets
            onSurfaceChanged(w, h, insets, rawDensity)
        } else {
            lastInsets = insets
        }
    }

    /** Insets supplied by the last [onSurfaceChanged]/[updateInsets] call. */
    @Volatile private var lastInsets: InsetsPx = InsetsPx.ZERO
    fun currentInsets(): InsetsPx = lastInsets

    /**
     * Surface pixel → normalized ring coordinates (r = 1.0 at the judgment ring).
     * Equivalent to MaiRenderer.clientToNormalized() in src/renderer.ts.
     */
    fun pxToNormalized(px: Float, py: Float, out: FloatArray = FloatArray(2)): FloatArray {
        val s = densityScale
        val r = ringRadius
        out[0] = (px / s - centerX) / r
        out[1] = (py / s - centerY) / r
        return out
    }

    fun pxToNormalizedX(px: Float): Float = (px / densityScale - centerX) / ringRadius
    fun pxToNormalizedY(py: Float): Float = (py / densityScale - centerY) / ringRadius

    /** Normalized ring coordinates → logical pixels. */
    fun normalizedToLogical(nx: Float, ny: Float, out: FloatArray = FloatArray(2)): FloatArray {
        out[0] = centerX + nx * ringRadius
        out[1] = centerY + ny * ringRadius
        return out
    }

    /** Normalized ring coordinates → surface pixels. */
    fun normalizedToPx(nx: Float, ny: Float, out: FloatArray = FloatArray(2)): FloatArray {
        out[0] = (centerX + nx * ringRadius) * densityScale
        out[1] = (centerY + ny * ringRadius) * densityScale
        return out
    }

    /** True once a valid layout exists (ringRadius > 0). */
    val isReady: Boolean get() = ringRadius > 1f

    companion object {
        /** Maximum effective DPR (web: devicePixelRatio capped at 2, 1.5 on touch devices). */
        const val DENSITY_CAP = 2.0f

        // ---- geometry constants kept verbatim from src/renderer.ts ----
        const val SCREEN_OUTER_R = 1.125f
        const val BTN_INNER_R = 1.138f
        const val BTN_OUTER_R = 1.368f
        const val BEZEL_HOUSING_OUTER = 1.40f
        const val BTN_HALF_GAP = 0.048f
        /** 2 / 0.980612 — measured ring pixel ratio inside outline.png. */
        const val OUTLINE_DRAW_DIAMETER_RATIO = 2f / 0.980612f
        /** ringRadius = min(availW, availH) / (BEZEL_HOUSING_OUTER * FIT_AXIS_FACTOR). */
        const val FIT_AXIS_FACTOR = 2.02f
    }
}

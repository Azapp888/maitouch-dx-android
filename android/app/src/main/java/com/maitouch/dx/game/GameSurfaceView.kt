package com.maitouch.dx.game

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.AttributeSet
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets

/**
 * Playfield SurfaceView: dedicated render thread + Choreographer vsync + `lockCanvas()`.
 *
 * Threading model
 *  – UI thread: touch events ([InputDispatcher.onTouchEvent]), key events, inset/size changes,
 *    mapper updates, lifecycle.
 *  – Render thread ("MaiTouch-Render" HandlerThread with its own Looper): a Choreographer
 *    FrameCallback fires on every vsync; measured frame delta (frameTimeNanos diff) is passed to
 *    [GameLoop.step] (→ engine.step(..., dt, ...)), then the newest snapshot is drawn with
 *    lockCanvas()/unlockCanvasAndPost().
 *
 * Coordinates
 *  – The canvas from lockCanvas() is in surface pixels. We scale it by `mapper.densityScale`
 *    (display density capped at 2×) so everything is drawn in logical pixels; the mapper converts
 *    touch px → normalized ring coordinates, so input and rendering always agree.
 *
 * BGA options
 *  (a) Transparent-hole mode (matches the web DOM `<video>` underlay):
 *        setTransparentHole(true) BEFORE attach; place a BGA SurfaceView (BgaSurfaceHost, its
 *        surface cropped to the playfield box) behind this view in the same window
 *        (Box { AndroidView(bga) ; AndroidView(game) }). The view is
 *        setZOrderMediaOverlay(true) + PixelFormat.TRANSLUCENT: its surface sits above the BGA
 *        surface but still behind the window. The 1.125R circular window is transparent and the
 *        opaque housing (static layer) masks everything else, so the video can only appear
 *        inside the glass circle. Compose HUD drawn after the surface in the window remains
 *        above everything (the centred pause prompt is visible over the circle).
 *  (b) Bitmap mode (default): setBgaFrameProvider { bitmap } — the renderer draws the bitmap
 *        center-cropped inside the circular window beneath the notes (e.g. a decoded video frame
 *        or jacket art). With no provider a dark glass gradient fills the window.
 */
class GameSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : SurfaceView(context, attrs, defStyleAttr), SurfaceHolder.Callback {

    private companion object {
        const val TAG = "MaiSurfaceView"
        const val PERF_TAG = "MaiPerf"
        const val PERF_WINDOW_NS = 5_000_000_000L
    }

    private var loop: GameLoop? = null
    private var renderer: MaiRenderer? = null

    @Volatile private var showKeyHints = false
    @Volatile private var transparentHoleRequested = false
    @Volatile private var bgaProvider: (() -> Bitmap?)? = null

    // ---- render thread state ----
    @Volatile private var running = false
    @Volatile private var resumed = false
    @Volatile private var surfaceReady = false
    @Volatile private var threadToken = 0
    private var renderThread: HandlerThread? = null
    private var renderHandler: Handler? = null
    @Volatile private var choreographer: Choreographer? = null
    private var lastFrameNanos = 0L

    // ---- perf instrumentation (logcat tag "MaiPerf", one summary line every PERF_WINDOW_NS) ----
    private var perfStartNs = 0L
    private var perfFrames = 0
    private var perfStepNs = 0L
    private var perfLockNs = 0L
    private var perfDrawNs = 0L
    private var perfUnlockNs = 0L
    private var perfIntervalNs = 0L
    private var perfPrevFrameNs = 0L

    // ---- layout / insets state ----
    @Volatile private var insetsPx: InsetsPx = InsetsPx.ZERO
    @Volatile private var lastSensorsRef: List<SensorMeta>? = null

    init {
        holder.addCallback(this)
        // Keep the surface above sibling SurfaceViews (BGA) but below the window (Compose HUD).
        setZOrderMediaOverlay(true)
        isFocusable = true
        isFocusableInTouchMode = true
        keepScreenOn = true
    }

    // ---------------------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------------------

    /**
     * Binds the shared [GameLoop]. Safe to call once, from the UI thread, after the view is
     * created (e.g. inside `AndroidView(factory = { ... })`).
     */
    fun attach(gameLoop: GameLoop, showKeyHints: Boolean = false) {
        this.loop = gameLoop
        this.showKeyHints = showKeyHints
        val r = MaiRenderer(context.assets, gameLoop.mapper)
        r.transparentHole = transparentHoleRequested
        r.bgaFrameProvider = bgaProvider
        renderer = r
        if (!transparentHoleRequested) holder.setFormat(PixelFormat.OPAQUE)
        Log.i("MaiPerf", "attach providerSet=${bgaProvider != null} transparentHole=$transparentHoleRequested")

        gameLoop.onSlidePathsChanged = { paths -> r.setSlidePaths(paths) }
        r.setSlidePaths(gameLoop.slidePaths)
        lastSensorsRef = null
        updateViewport()
        startRenderThreadIfNeeded()
    }

    /** Show "1 (E)"-style key hints on the buttons (keyboard devices only; default false). */
    fun setShowKeyHints(enabled: Boolean) {
        showKeyHints = enabled
    }

    /**
     * (a) Transparent circular window so a BGA SurfaceView behind this view shows through.
     * Call BEFORE [attach] / before the surface is created (changing format later takes effect
     * on the next surface creation). Default false.
     */
    fun setTransparentHole(enabled: Boolean) {
        transparentHoleRequested = enabled
        renderer?.transparentHole = enabled
        holder.setFormat(if (enabled) PixelFormat.TRANSLUCENT else PixelFormat.OPAQUE)
    }

    /** (b) Optional BGA bitmap source drawn inside the glass window when not in transparent mode. */
    fun setBgaFrameProvider(provider: (() -> Bitmap?)?) {
        bgaProvider = provider
        renderer?.bgaFrameProvider = provider
    }

    /** Activity onResume / DisposableEffect: start rendering. Idempotent; window visibility also triggers this. */
    fun onResume() {
        resumed = true
        updateViewport()
        startRenderThreadIfNeeded()
    }

    /** Activity onPause: stop the render thread and drop held touches/keys. Idempotent. */
    fun onPause() {
        resumed = false
        stopRenderThread()
        loop?.input?.clearAll()
    }

    /** Activity onDestroy: stop rendering and release the offscreen Bitmaps. */
    fun onDestroy() {
        resumed = false
        stopRenderThread()
        runCatching { loop?.input?.clearAll() }
        renderer?.release()
        renderer = null
        loop = null
    }

    // ---------------------------------------------------------------------------------------
    // Lifecycle / surface
    // ---------------------------------------------------------------------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (windowVisibility == View.VISIBLE) resumed = true
        startRenderThreadIfNeeded()
    }

    override fun onDetachedFromWindow() {
        resumed = false
        stopRenderThread()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) {
            resumed = true
            startRenderThreadIfNeeded()
        } else {
            resumed = false
            stopRenderThread()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateViewport()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        insetsPx = readInsets(insets)
        updateViewport()
        return super.onApplyWindowInsets(insets)
    }

    @Suppress("DEPRECATION")
    private fun readInsets(insets: WindowInsets): InsetsPx {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return InsetsPx(i.left, i.top, i.right, i.bottom)
        }
        var l = insets.systemWindowInsetLeft
        var t = insets.systemWindowInsetTop
        var r = insets.systemWindowInsetRight
        var b = insets.systemWindowInsetBottom
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val cutout = insets.displayCutout
            if (cutout != null) {
                l = maxOf(l, cutout.safeInsetLeft)
                t = maxOf(t, cutout.safeInsetTop)
                r = maxOf(r, cutout.safeInsetRight)
                b = maxOf(b, cutout.safeInsetBottom)
            }
        }
        return InsetsPx(l, t, r, b)
    }

    private fun updateViewport() {
        val lp = loop ?: return
        val w = width
        val h = height
        if (w > 0 && h > 0) {
            lp.mapper.onSurfaceChanged(w, h, insetsPx, resources.displayMetrics.density)
        } else {
            lp.mapper.updateInsets(insetsPx)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        requestHighRefreshRate(holder)
        startRenderThreadIfNeeded()
    }

    /**
     * Asks the display for its highest supported refresh rate on our surface (API 30+). Without
     * this some devices / emulators keep the display pinned to a low rate (e.g. 15 Hz when the
     * emulator window is not foreground), which caps the render loop at that vsync.
     */
    private fun requestHighRefreshRate(holder: SurfaceHolder) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
            val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return
            val best = display.supportedModes.maxByOrNull { it.refreshRate } ?: return
            val rate = best.refreshRate
            if (!rate.isFinite() || rate <= 0f) return
            val compat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
            } else {
                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
            }
            holder.surface.setFrameRate(rate, compat)
            Log.i(TAG, "requested display frame rate ${rate}Hz")
        } catch (t: Throwable) {
            Log.w(TAG, "setFrameRate failed: ${t.message}")
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = true
        updateViewport()
        startRenderThreadIfNeeded()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        stopRenderThread()
    }

    // ---------------------------------------------------------------------------------------
    // Render thread
    // ---------------------------------------------------------------------------------------

    private fun startRenderThreadIfNeeded() {
        if (running || !resumed || !surfaceReady || loop == null || renderer == null) return
        val token = ++threadToken
        val thread = HandlerThread("MaiTouch-Render")
        thread.start()
        val handler = Handler(thread.looper)
        renderThread = thread
        renderHandler = handler
        running = true
        lastFrameNanos = 0L
        perfStartNs = 0L
        perfPrevFrameNs = 0L
        perfFrames = 0
        perfStepNs = 0L
        perfLockNs = 0L
        perfDrawNs = 0L
        perfUnlockNs = 0L
        perfIntervalNs = 0L
        handler.post {
            try {
                val ch = Choreographer.getInstance()
                choreographer = ch
                val callback = object : Choreographer.FrameCallback {
                    override fun doFrame(frameTimeNanos: Long) {
                        if (!running || token != threadToken) return
                        drawFrame(frameTimeNanos)
                        if (running && token == threadToken) ch.postFrameCallback(this)
                    }
                }
                ch.postFrameCallback(callback)
            } catch (t: Throwable) {
                Log.e(TAG, "render thread init failed", t)
                running = false
            }
        }
    }

    private fun stopRenderThread() {
        if (!running && renderThread == null) return
        running = false
        threadToken++
        val thread = renderThread
        val handler = renderHandler
        renderThread = null
        renderHandler = null
        choreographer = null
        if (handler != null && thread != null) {
            handler.post {
                try {
                    thread.quitSafely()
                } catch (_: Throwable) {
                }
            }
            try {
                thread.join(800)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun drawFrame(frameTimeNanos: Long) {
        val frameStartNs = System.nanoTime()
        val lp = loop ?: return
        val r = renderer ?: return

        // Measured frame delta (seconds), same clamp as web frameLoop.
        val dt = if (lastFrameNanos == 0L) {
            1.0 / 60.0
        } else {
            ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).coerceIn(0.001, 0.05)
        }
        lastFrameNanos = frameTimeNanos

        // 1. Advance the engine (songTime comes from the audio clock; dt is passed through).
        val snap = try {
            lp.step(dt)
        } catch (t: Throwable) {
            Log.e(TAG, "step failed", t)
            lp.lastSnapshot
        }
        val stepEndNs = System.nanoTime()

        // 2. Sync sensor labels lazily (list identity change).
        val sensors = lp.sensors
        if (sensors !== lastSensorsRef) {
            lastSensorsRef = sensors
            r.setSensors(sensors)
        }

        // 3. Draw the frame. Hardware canvas (API 26+) renders through HWUI/Skia on the GPU —
        //    the previous lockCanvas() software path rasterised a full 1080p frame on the CPU.
        if (!holder.surface.isValid) return
        var canvas: Canvas? = null
        try {
            canvas = holder.lockHardwareCanvas()
        } catch (t: Throwable) {
            Log.w(TAG, "lockHardwareCanvas failed: ${t.message}")
        }
        val c = canvas ?: return
        val lockEndNs = System.nanoTime()
        var renderEndNs = lockEndNs
        var unlockEndNs = lockEndNs
        try {
            val m = lp.mapper
            val scale = m.densityScale
            c.save()
            c.scale(scale, scale)
            r.render(c, snap, lp.settings, lp.input.visualTouches(), showKeyHints)
            c.restore()
            renderEndNs = System.nanoTime()
        } catch (t: Throwable) {
            Log.e(TAG, "render failed", t)
        } finally {
            try {
                holder.unlockCanvasAndPost(c)
            } catch (t: Throwable) {
                Log.w(TAG, "unlockCanvasAndPost failed: ${t.message}")
            }
            unlockEndNs = System.nanoTime()
        }
        recordPerf(frameStartNs, stepEndNs, lockEndNs, renderEndNs, unlockEndNs)
    }

    /** Accumulates per-frame phase timings and logs an average breakdown every 5 seconds. */
    private fun recordPerf(
        frameStartNs: Long,
        stepEndNs: Long,
        lockEndNs: Long,
        renderEndNs: Long,
        unlockEndNs: Long,
    ) {
        if (perfStartNs == 0L) {
            perfStartNs = frameStartNs
            perfPrevFrameNs = frameStartNs
            return
        }
        if (perfPrevFrameNs != 0L) perfIntervalNs += frameStartNs - perfPrevFrameNs
        perfPrevFrameNs = frameStartNs
        perfStepNs += (stepEndNs - frameStartNs).coerceAtLeast(0L)
        perfLockNs += (lockEndNs - stepEndNs).coerceAtLeast(0L)
        perfDrawNs += (renderEndNs - lockEndNs).coerceAtLeast(0L)
        perfUnlockNs += (unlockEndNs - renderEndNs).coerceAtLeast(0L)
        perfFrames++
        val elapsed = unlockEndNs - perfStartNs
        if (elapsed >= PERF_WINDOW_NS && perfFrames > 0) {
            val n = perfFrames.toFloat()
            val fps = if (perfIntervalNs > 0L) n * 1_000_000_000.0 / perfIntervalNs else 0.0
            Log.i(
                PERF_TAG,
                String.format(
                    java.util.Locale.US,
                    "frames=%d fps=%.1f step=%.2fms lock=%.2fms draw=%.2fms unlock=%.2fms total=%.2fms interval=%.2fms",
                    perfFrames, fps,
                    perfStepNs / n / 1e6, perfLockNs / n / 1e6, perfDrawNs / n / 1e6,
                    perfUnlockNs / n / 1e6, elapsed / n / 1e6,
                    if (perfFrames > 0) perfIntervalNs / n / 1e6 else 0.0,
                )
            )
            perfStartNs = unlockEndNs
            perfPrevFrameNs = unlockEndNs
            perfFrames = 0
            perfStepNs = 0L
            perfLockNs = 0L
            perfDrawNs = 0L
            perfUnlockNs = 0L
            perfIntervalNs = 0L
        }
    }

    // ---------------------------------------------------------------------------------------
    // Input
    // ---------------------------------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val lp = loop ?: return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!isFocused) requestFocus()
        }
        return lp.input.onTouchEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val lp = loop
        if (lp != null && lp.input.onKeyDown(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        val lp = loop
        if (lp != null && lp.input.onKeyUp(keyCode, event)) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) runCatching { loop?.input?.clearAll() }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

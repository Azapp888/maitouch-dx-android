package com.maitouch.dx.game

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.AttributeSet
import android.util.Log
import android.view.Choreographer
import android.view.KeyEvent
import android.view.MotionEvent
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
 *        setTransparentHole(true) BEFORE attach; place a BGA SurfaceView (media3 PlayerView)
 *        behind this view in the same window (e.g. Box { AndroidView(bga) ; AndroidView(game) }).
 *        The view is setZOrderMediaOverlay(true) + PixelFormat.TRANSLUCENT, so its surface sits
 *        on top of the BGA surface but still behind the window — Compose HUD composables drawn in
 *        the window remain above everything and the circular 1.125R window stays see-through.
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
        startRenderThreadIfNeeded()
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

        // 2. Sync sensor labels lazily (list identity change).
        val sensors = lp.sensors
        if (sensors !== lastSensorsRef) {
            lastSensorsRef = sensors
            r.setSensors(sensors)
        }

        // 3. Draw the frame.
        if (!holder.surface.isValid) return
        var canvas: Canvas? = null
        try {
            canvas = holder.lockCanvas()
        } catch (t: Throwable) {
            Log.w(TAG, "lockCanvas failed: ${t.message}")
        }
        val c = canvas ?: return
        try {
            val m = lp.mapper
            val scale = m.densityScale
            c.save()
            c.scale(scale, scale)
            r.render(c, snap, lp.settings, lp.input.visualTouches(), showKeyHints)
            c.restore()
        } catch (t: Throwable) {
            Log.e(TAG, "render failed", t)
        } finally {
            try {
                holder.unlockCanvasAndPost(c)
            } catch (t: Throwable) {
                Log.w(TAG, "unlockCanvasAndPost failed: ${t.message}")
            }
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

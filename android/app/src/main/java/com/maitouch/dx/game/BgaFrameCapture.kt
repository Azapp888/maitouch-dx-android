package com.maitouch.dx.game

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import android.util.Log

/**
 * Reads the decoded BGA video frames back from a (hidden) [SurfaceView] with [PixelCopy] so
 * [MaiRenderer] can draw the video *inside* its own opaque surface (centre-cropped to the
 * 1.125R circular glass window).
 *
 * Why: the surface of a SurfaceView placed behind the app window is never visible through a
 * transparent hole in the window's own content on Android 12 (the window background covers it)
 * and its raw rect punches/leaks over the HUD rails. Capturing the frames into a Bitmap and
 * drawing them in the renderer gives exact circle clipping with a fully opaque playfield surface
 * (no translucent compositing, no z-order tricks).
 *
 * The capture loop runs on its own HandlerThread at roughly the display refresh rate and triple
 * buffers three ARGB bitmaps: the renderer reads [frame] while PixelCopy writes into the next
 * buffer, so no tearing / lock is needed on the render thread.
 */
class BgaFrameCapture(private val view: SurfaceView) {

    /** Latest complete video frame (or null until the first PixelCopy succeeds). */
    @Volatile var frame: Bitmap? = null
        private set

    private val thread = HandlerThread("MaiBgaCapture").apply { start() }
    private val handler = Handler(thread.looper)
    private val buffers = arrayOfNulls<Bitmap>(3)
    private var frontIdx = 0
    private var backIdx = 1
    private var spareIdx = 2
    private var w = 0
    private var h = 0
    private var running = false
    private var inFlight = false
    private var failures = 0
    private var successes = 0

    private val tick = Runnable { capture() }

    fun start() {
        if (running) return
        running = true
        handler.post(tick)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
        handler.post {
            for (i in buffers.indices) {
                buffers[i]?.let { if (!it.isRecycled) it.recycle() }
                buffers[i] = null
            }
            frame = null
            w = 0
            h = 0
        }
    }

    /** Stops the loop and releases the capture thread (view detached). */
    fun release() {
        stop()
        thread.quitSafely()
    }

    private fun schedule() {
        if (!running) return
        handler.postDelayed(tick, CAPTURE_INTERVAL_MS)
    }

    private fun capture() {
        if (!running) return
        if (inFlight) return
        val vw = view.width
        val vh = view.height
        if (vw <= 0 || vh <= 0 || !view.holder.surface.isValid) {
            schedule()
            return
        }
        if (vw != w || vh != h) {
            for (i in buffers.indices) {
                buffers[i]?.let { if (!it.isRecycled) it.recycle() }
                buffers[i] = null
            }
            frame = null
            w = vw
            h = vh
        }
        var target = buffers[backIdx]
        if (target == null || target.isRecycled || target.width != w || target.height != h) {
            target = try {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            } catch (t: Throwable) {
                Log.w(TAG, "capture bitmap alloc failed", t)
                schedule()
                return
            }
            buffers[backIdx] = target
        }
        inFlight = true
        try {
            PixelCopy.request(
                view,
                target,
                { result ->
                    inFlight = false
                    if (!running) return@request
                    if (result == PixelCopy.SUCCESS) {
                        // Publish the freshly written buffer; rotate three buffers so the one the
                        // renderer may still be drawing becomes the spare (not overwritten next).
                        val oldFront = frontIdx
                        frontIdx = backIdx
                        backIdx = spareIdx
                        spareIdx = oldFront
                        frame = buffers[frontIdx]
                        failures = 0
                        successes++
                        // Force HWUI to re-upload the bitmap: PixelCopy writes through JNI without
                        // bumping the bitmap's generation ID, so a hardware canvas would otherwise
                        // keep showing the first-ever uploaded (stale) frame. A no-op pixel write
                        // notifies pixels changed and invalidates the cached GPU texture.
                        try {
                            val px = target.getPixel(w / 2, h / 2)
                            target.setPixel(w / 2, h / 2, px)
                        } catch (_: Throwable) {
                        }
                        if (successes == 1 || successes % 120 == 0) {
                            val c = try {
                                Integer.toHexString(buffers[frontIdx]?.getPixel(w / 2, h / 2) ?: 0)
                            } catch (_: Throwable) {
                                "?"
                            }
                            val up = try {
                                Integer.toHexString(buffers[frontIdx]?.getPixel(w / 2, 160) ?: 0)
                            } catch (_: Throwable) {
                                "?"
                            }
                            val down = try {
                                Integer.toHexString(buffers[frontIdx]?.getPixel(w / 2, h - 160) ?: 0)
                            } catch (_: Throwable) {
                                "?"
                            }
                            Log.i(TAG, "captured ${w}x$h frame #$successes mid=$c up=$up down=$down")
                        }
                    } else {
                        failures++
                        if (failures == 1 || failures % 120 == 0) {
                            Log.w(TAG, "PixelCopy failed (result=$result, failures=$failures)")
                        }
                    }
                    schedule()
                },
                handler,
            )
        } catch (t: Throwable) {
            inFlight = false
            Log.w(TAG, "PixelCopy request failed: ${t.message}")
            schedule()
        }
    }

    companion object {
        private const val TAG = "MaiBgaCapture"
        private const val CAPTURE_INTERVAL_MS = 16L
        /** PixelCopy source format hint (ARGB_8888); PixelCopy itself needs no surface format. */
        const val FORMAT = PixelFormat.RGBA_8888
    }
}

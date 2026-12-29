package com.maitouch.dx.game

import android.view.KeyEvent
import android.view.MotionEvent

/**
 * Multi-touch + Bluetooth-keyboard input dispatcher.
 *
 * Pointer handling is equivalent to `MaiInputManager` in src/input.ts: every active pointer is
 * kept in a map keyed by pointer id and converted to normalized ring coordinates
 * (x = (px - cx) / R, y = (py - cy) / R) via [ViewportMapper]. `getFlatTouchXY()` returns the
 * FloatArray consumed by the Rust engine (`step(songTime, dt, touch_xy, key_mask)`), i.e. the
 * same `[x0, y0, x1, y1, ...]` layout as the web version.
 *
 * Android extras over the web version:
 *  – historical samples (MotionEvent.getHistoricalX/Y) are replayed for each pointer so fast
 *    slides are never sampled coarser than the hardware reports;
 *  – ACTION_POINTER_UP / ACTION_CANCEL / focus loss clean up state reliably;
 *  – Bluetooth keyboard keys E D C X Z A Q W and digits 1..8 map to buttons 1..8.
 */
class InputDispatcher(val mapper: ViewportMapper) {

    data class TouchPoint(val id: Int, var x: Float, var y: Float)

    private val lock = Any()
    /** pointerId -> normalized ring position, insertion-ordered like the JS Map. */
    private val active = LinkedHashMap<Int, TouchPoint>(12)

    @Volatile private var keyMask: Int = 0

    /** True after the first touch, so the renderer can hide keyboard key hints. */
    @Volatile var isTouchDevice: Boolean = false

    // Reusable conversion buffer (only touched under [lock]).
    private val m = FloatArray(2)

    /**
     * Feeds a MotionEvent into the pointer map. Returns true (the caller consumes the event).
     * Call from the UI thread.
     */
    fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                isTouchDevice = true
                val actionIndex = event.actionIndex
                synchronized(lock) {
                    // Refresh every pointer first (the new one included), then make sure the
                    // pointer that went down is present even if it was reported oddly.
                    for (i in 0 until event.pointerCount) {
                        setPoint(event.getPointerId(i), event.getX(i), event.getY(i))
                    }
                    setPoint(event.getPointerId(actionIndex), event.getX(actionIndex), event.getY(actionIndex))
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val pointerCount = event.pointerCount
                val historySize = event.historySize
                synchronized(lock) {
                    // Replay coalesced historical samples in chronological order (web:
                    // getCoalescedEvents) so fast slides keep their intermediate positions.
                    if (historySize > 0) {
                        for (h in 0 until historySize) {
                            for (i in 0 until pointerCount) {
                                val id = event.getPointerId(i)
                                if (!active.containsKey(id)) continue
                                setPoint(id, event.getHistoricalX(i, h), event.getHistoricalY(i, h))
                            }
                        }
                    }
                    for (i in 0 until pointerCount) {
                        setPoint(event.getPointerId(i), event.getX(i), event.getY(i))
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val upIndex = event.actionIndex
                val upId = event.getPointerId(upIndex)
                synchronized(lock) {
                    // Update remaining pointers to their final positions before dropping one.
                    for (i in 0 until event.pointerCount) {
                        if (i != upIndex) setPoint(event.getPointerId(i), event.getX(i), event.getY(i))
                    }
                    active.remove(upId)
                }
            }

            MotionEvent.ACTION_CANCEL -> clearPointers()
        }
        return true
    }

    private fun setPoint(pointerId: Int, px: Float, py: Float) {
        mapper.pxToNormalized(px, py, m)
        val existing = active[pointerId]
        if (existing != null) {
            existing.x = m[0]
            existing.y = m[1]
        } else {
            active[pointerId] = TouchPoint(pointerId, m[0], m[1])
        }
    }

    /** Normalized `[x0, y0, x1, y1, ...]` snapshot for one engine step (exact-length array). */
    fun flatTouchXY(): FloatArray {
        synchronized(lock) {
            val n = active.size
            if (n == 0) return EMPTY
            val out = FloatArray(n * 2)
            var idx = 0
            for (pt in active.values) {
                out[idx++] = pt.x
                out[idx++] = pt.y
            }
            return out
        }
    }

    /** Touch points for the renderer's finger overlay (web: getVisualTouches). */
    fun visualTouches(): List<TouchPoint> {
        synchronized(lock) {
            if (active.isEmpty()) return emptyList()
            // Copy so the render thread never observes a mutating map/list.
            return active.values.map { TouchPoint(it.id, it.x, it.y) }
        }
    }

    // ---------------- keyboard (Bluetooth keyboards / emulator) ----------------

    val keyButtonMask: Int get() = keyMask and 0xFF

    /** Returns true if the key was consumed as a maimai button (E D C X Z A Q W / 1..8). */
    fun onKeyDown(keyCode: Int, event: KeyEvent? = null): Boolean {
        val btn = keyCodeToButton(keyCode)
        if (btn < 0) return false
        if (event == null || event.repeatCount == 0) {
            keyMask = keyMask or (1 shl btn)
        }
        return true
    }

    fun onKeyUp(keyCode: Int, event: KeyEvent? = null): Boolean {
        val btn = keyCodeToButton(keyCode)
        if (btn < 0) return false
        keyMask = keyMask and (1 shl btn).inv()
        return true
    }

    /** Window focus lost / pause: drop all pointers and held keys. */
    fun clearAll() {
        clearPointers()
        keyMask = 0
    }

    private fun clearPointers() {
        synchronized(lock) { active.clear() }
    }

    companion object {
        private val EMPTY = FloatArray(0)

        /**
         * Web mapping (src/input.ts KEY_TO_BUTTON):
         *   E/1→1  D/2→2  C/3→3  X/4→4  Z/5→5  A/6→6  Q/7→7  W/8→8  (button index 0..7)
         */
        private val KEY_TO_BUTTON: Map<Int, Int> = mapOf(
            KeyEvent.KEYCODE_E to 0, KeyEvent.KEYCODE_1 to 0,
            KeyEvent.KEYCODE_D to 1, KeyEvent.KEYCODE_2 to 1,
            KeyEvent.KEYCODE_C to 2, KeyEvent.KEYCODE_3 to 2,
            KeyEvent.KEYCODE_X to 3, KeyEvent.KEYCODE_4 to 3,
            KeyEvent.KEYCODE_Z to 4, KeyEvent.KEYCODE_5 to 4,
            KeyEvent.KEYCODE_A to 5, KeyEvent.KEYCODE_6 to 5,
            KeyEvent.KEYCODE_Q to 6, KeyEvent.KEYCODE_7 to 6,
            KeyEvent.KEYCODE_W to 7, KeyEvent.KEYCODE_8 to 7,
        )

        /** Key characters shown by the renderer on buttons 1..8 (web BUTTON_KEYS). */
        val BUTTON_KEYS: Array<String> = arrayOf("E", "D", "C", "X", "Z", "A", "Q", "W")

        fun keyCodeToButton(keyCode: Int): Int = KEY_TO_BUTTON[keyCode] ?: -1
    }
}

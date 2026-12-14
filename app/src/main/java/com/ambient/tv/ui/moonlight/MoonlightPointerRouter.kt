package com.ambient.tv.ui.moonlight

import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import com.ambient.tv.moonlight.MoonlightStreamEngine
import com.ambient.tv.moonlight.MOONLIGHT_MOUSE_SOURCE_PHYSICAL
import com.ambient.tv.moonlight.MOONLIGHT_MOUSE_SOURCE_LOCAL_TOUCH
import kotlin.math.roundToInt

/** Touch contacts and mouse buttons are owned by one Activity and released on every UI handoff. */
internal class MoonlightPointerRouter(private val engine: MoonlightStreamEngine, private val owner: Any) {
    private val contacts = LinkedHashMap<Int, Pair<Float, Float>>()
    private var mouseButtons = 0
    private var mouseRemainderX = 0f
    private var mouseRemainderY = 0f
    private var scrollRemainder = 0f
    private var touchMouse = false
    private var touchFallback = false
    private var view: View? = null
    /** Phone touch control; see [com.ambient.tv.moonlight.MoonlightStreamProfile.touchMode]. */
    var touchMode: String = com.ambient.tv.moonlight.MoonlightStreamProfile.TOUCH_MOUSE
        set(value) {
            if (field != value) releaseTouch()
            field = value
        }
    /** Stream width divided by the surface width, for trackpad speed. */
    var streamScale: Float = 1f
    private var gestureMouse: MoonlightTouchMouse? = null

    fun attach(target: View) {
        if (view === target && gestureMouse != null) return
        // Cancel scheduled gestures and release the old view's input before replacing it.
        release()
        view = target
        val metrics = target.resources.displayMetrics
        val config = android.view.ViewConfiguration.get(target.context)
        gestureMouse = MoonlightTouchMouse(
            sink = object : MoonlightMouseSink {
                override fun position(x: Int, y: Int, width: Int, height: Int) = engine.sendMousePosition(owner, x, y, width, height)
                override fun move(dx: Int, dy: Int) = engine.sendMouseMove(owner, dx, dy)
                override fun button(button: Int, pressed: Boolean) =
                    engine.sendMouseButton(owner, pressed, button, source = MOONLIGHT_MOUSE_SOURCE_LOCAL_TOUCH)
                override fun scroll(clicks: Int) = engine.sendMouseScroll(owner, clicks)
            },
            slop = config.scaledTouchSlop.toFloat(),
            scrollStep = 24f * metrics.density,
            schedule = { delayMs, action ->
                val runnable = Runnable(action)
                target.postDelayed(runnable, delayMs)
                ({ target.removeCallbacks(runnable) })
            },
        )
    }
    fun release(target: View? = null) {
        if (target != null && target !== view) return
        releaseTouch()
        updateMouseButtons(0)
        mouseRemainderX = 0f; mouseRemainderY = 0f; scrollRemainder = 0f
        view?.let { if (it.hasPointerCapture()) it.releasePointerCapture() }
    }

    private fun releaseTouch() {
        gestureMouse?.cancel()
        contacts.forEach { (id, point) -> engine.sendTouchEvent(owner, 4, id, point.first, point.second, 0f) }
        contacts.clear()
        if (touchMouse) engine.sendMouseButton(owner, false, source = MOONLIGHT_MOUSE_SOURCE_LOCAL_TOUCH)
        touchMouse = false
        touchFallback = false
    }

    private fun updateMouseButtons(next: Int) {
        if (mouseButtons == next) return
        for (index in ANDROID_MOUSE_BITS.indices) {
            val bit = ANDROID_MOUSE_BITS[index]
            if ((mouseButtons and bit) != (next and bit))
                engine.sendMouseButton(owner, next and bit != 0, index + 1, source = MOONLIGHT_MOUSE_SOURCE_PHYSICAL)
        }
        mouseButtons = next
    }

    fun mouse(target: View, event: MotionEvent, captured: Boolean = false): Boolean {
        if (target !== view || !captured && !event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_BUTTON_PRESS,
            MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                if (captured) {
                    if (event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
                        var dx = mouseRemainderX
                        var dy = mouseRemainderY
                        for (i in 0 until event.historySize) {
                            dx += event.getHistoricalX(i)
                            dy += event.getHistoricalY(i)
                        }
                        dx += event.x; dy += event.y
                        if (dx.isFinite() && dy.isFinite()) {
                            val x = dx.roundToInt().coerceIn(-32767, 32767)
                            val y = dy.roundToInt().coerceIn(-32767, 32767)
                            mouseRemainderX = dx - x; mouseRemainderY = dy - y
                            if (x != 0 || y != 0) engine.sendMouseMove(owner, x, y)
                        }
                    }
                } else engine.sendMousePosition(owner, event.x.roundToInt(), event.y.roundToInt(),
                    target.width.coerceAtLeast(1), target.height.coerceAtLeast(1))
                updateMouseButtons(if (event.actionMasked == MotionEvent.ACTION_UP) 0 else event.buttonState)
                if (!captured && event.actionMasked == MotionEvent.ACTION_DOWN && target.hasFocus())
                    target.requestPointerCapture()
                return true
            }
            MotionEvent.ACTION_SCROLL -> {
                val scroll = scrollRemainder + event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if (scroll.isFinite()) {
                    val steps = scroll.toInt().coerceIn(-8, 8)
                    scrollRemainder = scroll - steps
                    if (steps != 0) engine.sendMouseScroll(owner, steps)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> { updateMouseButtons(0); return true }
            else -> return false
        }
    }

    fun touch(target: View, event: MotionEvent): Boolean {
        if (target !== view) return false
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) target.requestFocus()
            return mouse(target, event)
        }
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) { releaseTouch(); return true }
        val width = target.width.coerceAtLeast(1)
        val height = target.height.coerceAtLeast(1)
        val mouse = gestureMouse
        if (touchMode != com.ambient.tv.moonlight.MoonlightStreamProfile.TOUCH_NATIVE && mouse != null) {
            mouse.trackpad = touchMode == com.ambient.tv.moonlight.MoonlightStreamProfile.TOUCH_TRACKPAD
            mouse.scale = streamScale.takeIf { it.isFinite() && it > 0f } ?: 1f
            val index = event.actionIndex
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> mouse.down(event.getPointerId(0), event.x, event.y, event.eventTime, width, height)
                MotionEvent.ACTION_POINTER_DOWN -> mouse.pointerDown(event.getPointerId(index),
                    event.getX(index), event.getY(index), event.eventTime)
                MotionEvent.ACTION_MOVE -> mouse.move((0 until event.pointerCount).associate {
                    event.getPointerId(it) to (event.getX(it) to event.getY(it))
                }, width, height)
                MotionEvent.ACTION_POINTER_UP -> mouse.pointerUp(event.getPointerId(index), event.eventTime)
                MotionEvent.ACTION_UP -> mouse.up(event.getPointerId(0), event.eventTime)
                else -> return false
            }
            return true
        }
        fun send(index: Int, type: Byte) {
            val id = event.getPointerId(index)
            if (id !in 0..31) return
            val x = (event.getX(index) / width).coerceIn(0f, 1f)
            val y = (event.getY(index) / height).coerceIn(0f, 1f)
            if (type == 2.toByte()) contacts.remove(id)
            else if (type == 1.toByte() || id in contacts) contacts[id] = x to y
            else return
            if (!touchFallback) {
                val result = engine.sendTouchEvent(owner, type, id, x, y, event.getPressure(index))
                if (result == -5501) {
                    contacts.forEach { (other, point) ->
                        if (other != id) engine.sendTouchEvent(owner, 4, other, point.first, point.second, 0f)
                    }
                    touchFallback = true
                }
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> send(event.actionIndex, 1)
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) send(i, 3)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> send(event.actionIndex, 2)
            else -> return false
        }
        if (touchFallback) {
            contacts.values.firstOrNull()?.let { (x, y) ->
                engine.sendMousePosition(owner, (x * width).roundToInt(), (y * height).roundToInt(), width, height)
            }
            val down = contacts.isNotEmpty()
            if (down != touchMouse) engine.sendMouseButton(owner, down, source = MOONLIGHT_MOUSE_SOURCE_LOCAL_TOUCH)
            touchMouse = down
            if (!down) touchFallback = false
        }
        return true
    }

    private companion object {
        val ANDROID_MOUSE_BITS = intArrayOf(MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_TERTIARY,
            MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_BACK, MotionEvent.BUTTON_FORWARD)
    }
}

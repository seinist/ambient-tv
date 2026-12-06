package com.ambient.tv.ui.moonlight

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Where the touch mouse sends its input: the engine in the app, a recorder in tests. */
internal interface MoonlightMouseSink {
    fun position(x: Int, y: Int, width: Int, height: Int)
    fun move(dx: Int, dy: Int)
    /** Moonlight buttons: 1 left, 2 middle, 3 right. */
    fun button(button: Int, pressed: Boolean)
    /** Wheel clicks; positive scrolls up (away from the user). */
    fun scroll(clicks: Int)
}

/**
 * Turns a phone touchscreen into a mouse, for hosts whose desktop has no virtual touchscreen.
 *
 * Direct mode ([trackpad] false): the cursor jumps to the finger. A tap clicks there, moving
 * the finger drags with the left button held, a long press right-clicks.
 * Trackpad mode: moving a finger moves the cursor relatively ([scale] maps view to stream
 * pixels). A tap clicks, tap-and-a-half (tap, then touch again and move) drags, a long press
 * right-clicks.
 * Both: a two-finger tap right-clicks and two fingers dragged up or down scroll.
 *
 * All coordinates are view pixels; [slop] is the touch slop and [scrollStep] the finger travel
 * of one wheel click, both in pixels. [schedule] runs the long-press check and returns a cancel.
 */
internal class MoonlightTouchMouse(
    private val sink: MoonlightMouseSink,
    private val slop: Float,
    private val scrollStep: Float,
    private val schedule: (delayMs: Long, action: () -> Unit) -> (() -> Unit),
) {
    var trackpad = false
    /** Stream pixels per view pixel in trackpad mode. */
    var scale = 1f

    private var primary = -1
    private var gestureRevision = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downTime = 0L
    private var moved = false
    private var leftHeld = false
    private var longPressed = false
    private var cancelLongPress: (() -> Unit)? = null
    private var remainderX = 0f
    private var remainderY = 0f

    private val fingers = LinkedHashMap<Int, Pair<Float, Float>>()
    private var twoFinger = false
    private var twoFingerStart = 0L
    private var twoFingerMoved = false
    private var twoFingerY = 0f
    private var scrollTravel = 0f
    /** Ignore the remaining fingers of a gesture after a two-finger action. */
    private var finished = false

    private var lastTapTime = Long.MIN_VALUE / 2
    private var lastTapX = 0f
    private var lastTapY = 0f

    fun down(id: Int, x: Float, y: Float, time: Long, width: Int, height: Int) {
        if (leftHeld) release()
        reset(keepTap = true)
        fingers[id] = x to y
        primary = id
        downX = x; downY = y; lastX = x; lastY = y; downTime = time
        if (!trackpad) sink.position(x.roundToInt(), y.roundToInt(), width, height)
        else if (time - lastTapTime <= DOUBLE_TAP_MS && hypot(x - lastTapX, y - lastTapY) <= slop * 4) {
            // Tap-and-a-half: the second touch holds the button for a drag or a double click.
            press()
        }
        val revision = gestureRevision
        cancelLongPress = schedule(LONG_PRESS_MS) {
            if (revision == gestureRevision && primary == id && !moved && !twoFinger && !finished && fingers.size == 1) {
                longPressed = true
                if (leftHeld) release()
                click(BUTTON_RIGHT)
            }
        }
    }

    fun pointerDown(id: Int, x: Float, y: Float, time: Long) {
        if (finished || primary < 0) return
        fingers[id] = x to y
        if (fingers.size != 2) return
        stopLongPress()
        if (leftHeld) release()
        twoFinger = true
        twoFingerStart = time
        twoFingerMoved = false
        twoFingerY = midY()
        scrollTravel = 0f
    }

    fun move(points: Map<Int, Pair<Float, Float>>, width: Int, height: Int) {
        if (finished || primary < 0) return
        points.forEach { (id, point) -> if (id in fingers) fingers[id] = point }
        if (twoFinger) {
            val y = midY()
            val dy = y - twoFingerY
            twoFingerY = y
            scrollTravel += dy
            if (!twoFingerMoved && abs(scrollTravel) > slop) twoFingerMoved = true
            if (twoFingerMoved) {
                val clicks = (scrollTravel / scrollStep).toInt().coerceIn(-8, 8)
                if (clicks != 0) {
                    scrollTravel -= clicks * scrollStep
                    sink.scroll(clicks)
                }
            }
            return
        }
        val (x, y) = points[primary] ?: return
        if (!moved && hypot(x - downX, y - downY) > slop) {
            moved = true
            stopLongPress()
            if (!trackpad && !longPressed) press()
        }
        if (!moved || longPressed) return
        if (trackpad) {
            val dx = (x - lastX) * scale + remainderX
            val dy = (y - lastY) * scale + remainderY
            val ix = dx.roundToInt().coerceIn(-32767, 32767)
            val iy = dy.roundToInt().coerceIn(-32767, 32767)
            remainderX = dx - ix; remainderY = dy - iy
            if (ix != 0 || iy != 0) sink.move(ix, iy)
        } else sink.position(x.roundToInt(), y.roundToInt(), width, height)
        lastX = x; lastY = y
    }

    fun pointerUp(id: Int, time: Long) {
        if (primary < 0 || fingers.remove(id) == null) return
        if (twoFinger && !finished) {
            if (!twoFingerMoved && time - twoFingerStart <= TAP_MS * 2) click(BUTTON_RIGHT)
            finished = true
        }
        if (id == primary && !finished) {
            // The primary finger left while another stays: end the gesture cleanly.
            if (leftHeld) release()
            finished = true
        }
    }

    fun up(id: Int, time: Long) {
        // Focus/surface loss may cancel a gesture before Android delivers UP.
        if (primary < 0 || fingers.remove(id) == null) return
        val tap = !finished && !twoFinger && !moved && !longPressed && time - downTime <= TAP_MS
        stopLongPress()
        when {
            tap && leftHeld -> {
                // Second touch of tap-and-a-half without moving: completes a double click.
                release()
                lastTapTime = Long.MIN_VALUE / 2
            }
            tap -> {
                click(BUTTON_LEFT)
                lastTapTime = time; lastTapX = downX; lastTapY = downY
            }
            leftHeld -> release()
        }
        reset(keepTap = true)
    }

    /** Releases a held button and forgets the gesture (focus loss, OSD, surface teardown). */
    fun cancel() {
        stopLongPress()
        if (leftHeld) release()
        reset(keepTap = false)
    }

    private fun midY(): Float = fingers.values.take(2).map { it.second }.average().toFloat()

    private fun press() {
        if (leftHeld) return
        leftHeld = true
        sink.button(BUTTON_LEFT, true)
    }

    private fun release() {
        if (!leftHeld) return
        leftHeld = false
        sink.button(BUTTON_LEFT, false)
    }

    private fun click(button: Int) {
        sink.button(button, true)
        sink.button(button, false)
    }

    private fun stopLongPress() {
        cancelLongPress?.invoke()
        cancelLongPress = null
    }

    private fun reset(keepTap: Boolean) {
        gestureRevision++
        stopLongPress()
        fingers.clear()
        primary = -1
        moved = false
        longPressed = false
        twoFinger = false
        twoFingerMoved = false
        finished = false
        scrollTravel = 0f
        remainderX = 0f; remainderY = 0f
        if (!keepTap) lastTapTime = Long.MIN_VALUE / 2
    }

    companion object {
        const val BUTTON_LEFT = 1
        const val BUTTON_RIGHT = 3
        const val TAP_MS = 250L
        const val DOUBLE_TAP_MS = 300L
        const val LONG_PRESS_MS = 500L
    }
}

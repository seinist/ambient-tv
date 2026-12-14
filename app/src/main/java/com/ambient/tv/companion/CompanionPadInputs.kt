package com.ambient.tv.companion

import kotlin.math.abs
import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import com.ambient.tv.ui.gamepad.retro.RetroTouchFrame

/** Main-thread input union: releasing a touch must never release a physical controller hold. */
internal class CompanionPadInputs {
    var touchButtons: Int = 0
    var hardwareButtons: Int = 0
    var touchDirections: Int = 0
        private set
    private val touchAxes = FloatArray(4)
    private val hardwareAxes = FloatArray(4)
    private val hardwareTriggers = FloatArray(2)
    val buttons: Int get() = touchButtons or hardwareButtons

    /** Update all virtual inputs before publishing. Return true for an immediate edge packet. */
    fun touchFrame(frame: RetroTouchFrame): Boolean {
        val buttons = frame.buttons and 0xffff
        val directions = frame.digitalDirections and 0xff
        val leftActive = touchAxes[0] != 0f || touchAxes[1] != 0f
        val rightActive = touchAxes[2] != 0f || touchAxes[3] != 0f
        val edge = touchButtons != buttons || touchDirections != directions
        touchButtons = buttons
        touchDirections = directions
        touchStick(0, frame.leftX, frame.leftY)
        touchStick(1, frame.rightX, frame.rightY)
        return edge || leftActive != (touchAxes[0] != 0f || touchAxes[1] != 0f) ||
            rightActive != (touchAxes[2] != 0f || touchAxes[3] != 0f)
    }

    private fun axisValue(value: Float): Float = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f

    fun touchStick(index: Int, x: Float, y: Float) {
        if (index !in 0..1) return
        touchAxes[index * 2] = axisValue(x)
        touchAxes[index * 2 + 1] = axisValue(y)
    }

    fun hardwareAxis(index: Int, value: Float) {
        if (index in 0..3) hardwareAxes[index] = axisValue(value)
    }

    fun axis(index: Int): Float = if (abs(touchAxes[index]) >= abs(hardwareAxes[index]))
        touchAxes[index] else hardwareAxes[index]

    fun hardwareTrigger(index: Int, value: Float) {
        if (index in 0..1) hardwareTriggers[index] = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    }

    fun trigger(index: Int): Float {
        val mask = if (index == 0) RetroPadButton.L2.mask else RetroPadButton.R2.mask
        return if (touchButtons and mask != 0) 1f else hardwareTriggers[index]
    }

    /** Project only changed pad fields; preserve pointer, sensor and transport context. */
    fun snapshot(previous: CompanionGamepadState): CompanionGamepadState {
        val buttons = buttons
        val lx = axis(0)
        val ly = axis(1)
        val rx = axis(2)
        val ry = axis(3)
        val lt = trigger(0)
        val rt = trigger(1)
        if (previous.buttons == buttons && previous.leftX.compareTo(lx) == 0 &&
            previous.leftY.compareTo(ly) == 0 && previous.rightX.compareTo(rx) == 0 &&
            previous.rightY.compareTo(ry) == 0 && previous.leftTrigger?.compareTo(lt) == 0 &&
            previous.rightTrigger?.compareTo(rt) == 0 && previous.touchDirections == touchDirections) return previous
        return previous.copy(buttons = buttons, leftX = lx, leftY = ly,
            rightX = rx, rightY = ry, leftTrigger = lt, rightTrigger = rt,
            touchDirections = touchDirections)
    }

    /** Read each physical port once; keep the strongest-axis and stable tie rules. */
    fun updateHardware(portCount: Int, sample: (Int) -> com.ambient.tv.ui.gamepad.retro.RetroPortSnapshot) {
        var buttons = 0
        var lx = 0
        var ly = 0
        var rx = 0
        var ry = 0
        var lt = 0
        var rt = 0
        for (port in 0 until portCount) {
            val state = sample(port)
            buttons = buttons or state.buttons
            if (abs(state.leftX) > abs(lx)) lx = state.leftX
            if (abs(state.leftY) > abs(ly)) ly = state.leftY
            if (abs(state.rightX) > abs(rx)) rx = state.rightX
            if (abs(state.rightY) > abs(ry)) ry = state.rightY
            lt = maxOf(lt, state.leftTrigger)
            rt = maxOf(rt, state.rightTrigger)
        }
        hardwareButtons = buttons
        hardwareAxis(0, lx / 32767f)
        hardwareAxis(1, ly / 32767f)
        hardwareAxis(2, rx / 32767f)
        hardwareAxis(3, ry / 32767f)
        hardwareTrigger(0, lt / 32767f)
        hardwareTrigger(1, rt / 32767f)
    }

    fun clearTouch() { touchButtons = 0; touchDirections = 0; touchAxes.fill(0f) }
    fun clearHardware() { hardwareButtons = 0; hardwareAxes.fill(0f); hardwareTriggers.fill(0f) }
    fun clear() { clearTouch(); clearHardware() }
}

/** Hardware releases and digital/trigger transitions must bypass the periodic sampler. */
internal fun companionHardwarePadEdge(previous: CompanionGamepadState, next: CompanionGamepadState): Boolean =
    previous.buttons != next.buttons ||
        (previous.leftX != 0f && next.leftX == 0f) ||
        (previous.leftY != 0f && next.leftY == 0f) ||
        (previous.rightX != 0f && next.rightX == 0f) ||
        (previous.rightY != 0f && next.rightY == 0f) ||
        ((previous.leftTrigger ?: 0f) > 0f) != ((next.leftTrigger ?: 0f) > 0f) ||
        ((previous.rightTrigger ?: 0f) > 0f) != ((next.rightTrigger ?: 0f) > 0f)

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

    fun clearTouch() { touchButtons = 0; touchDirections = 0; touchAxes.fill(0f) }
    fun clearHardware() { hardwareButtons = 0; hardwareAxes.fill(0f); hardwareTriggers.fill(0f) }
    fun clear() { clearTouch(); clearHardware() }
}

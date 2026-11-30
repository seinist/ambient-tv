package com.ambient.tv.companion

import org.junit.Assert.*
import org.junit.Test

class CompanionPadInputsTest {
    @Test fun touchTriggersTemporarilyOverridePhysicalPressureAndClearIndependently() {
        val input = CompanionPadInputs()
        input.hardwareTrigger(0, .25f)
        input.hardwareTrigger(1, .75f)
        input.touchButtons = com.ambient.tv.ui.gamepad.retro.RetroPadButton.L2.mask
        assertEquals(1f, input.trigger(0), 0f)
        assertEquals(.75f, input.trigger(1), 0f)
        input.clearTouch()
        assertEquals(.25f, input.trigger(0), 0f)
        input.clearHardware()
        assertEquals(0f, input.trigger(0), 0f)
        assertEquals(0f, input.trigger(1), 0f)
    }

    @Test fun removingTouchOverlayPreservesHardwareHoldsAndViceVersa() {
        val input = CompanionPadInputs()
        input.touchButtons = 1 or 2
        input.hardwareButtons = 2 or 4
        assertEquals(7, input.buttons)
        input.clearTouch()
        assertEquals(6, input.buttons)
        input.touchButtons = 8
        input.clearHardware()
        assertEquals(8, input.buttons)
        input.clear()
        assertEquals(0, input.buttons)
    }

    @Test fun strongerAxisWinsAndReleaseReturnsToTheOtherInput() {
        val input = CompanionPadInputs()
        input.touchStick(0, .6f, -.4f)
        input.hardwareAxis(0, -.9f)
        input.hardwareAxis(1, .2f)
        assertEquals(-.9f, input.axis(0), 0f)
        assertEquals(-.4f, input.axis(1), 0f)
        input.clearHardware()
        assertEquals(.6f, input.axis(0), 0f)
        input.clearTouch()
        assertEquals(0f, input.axis(0), 0f)
        assertEquals(0f, input.axis(1), 0f)
    }

    @Test fun completeTouchFramesRetainHardwareAndDistinguishEdgesFromMotion() {
        val input = CompanionPadInputs()
        val frame = com.ambient.tv.ui.gamepad.retro.RetroTouchFrame(
            buttons = 1, leftX = .4f, rightY = -1f, digitalDirections = 0x40)
        input.hardwareButtons = 2
        input.hardwareAxis(0, -.8f)
        input.hardwareTrigger(0, .35f)
        assertTrue(input.touchFrame(frame))
        assertEquals(3, input.buttons)
        assertEquals(0x40, input.touchDirections)
        assertEquals(-.8f, input.axis(0), 0f)
        assertEquals(-1f, input.axis(3), 0f)
        assertFalse(input.touchFrame(frame.copy(leftX = .5f)))
        assertTrue(input.touchFrame(frame.copy(rightX = 1f, rightY = 0f, digitalDirections = 0x20)))
        assertEquals(1f, input.axis(2), 0f)
        assertEquals(0f, input.axis(3), 0f)
        assertTrue(input.touchFrame(com.ambient.tv.ui.gamepad.retro.RetroTouchFrame()))
        assertEquals(2, input.buttons)
        assertEquals(-.8f, input.axis(0), 0f)
        assertEquals(.35f, input.trigger(0), 0f)
        assertEquals(0, input.touchDirections)
        assertFalse(input.touchFrame(com.ambient.tv.ui.gamepad.retro.RetroTouchFrame()))
        input.touchFrame(frame)
        input.clearTouch()
        assertEquals(0, input.touchDirections)
        assertEquals(2, input.buttons)
        input.hardwareAxis(0, Float.NaN)
        input.touchStick(0, Float.POSITIVE_INFINITY, Float.NaN)
        assertEquals(0f, input.axis(0), 0f)
        assertEquals(0f, input.axis(1), 0f)
    }
}

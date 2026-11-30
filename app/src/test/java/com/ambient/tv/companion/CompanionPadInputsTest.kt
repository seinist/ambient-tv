package com.ambient.tv.companion

import org.junit.Assert.*
import org.junit.Test

class CompanionPadInputsTest {
    @Test fun hardwareAggregationUsesOneSamplePerPortAndKeepsStableTies() {
        val input = CompanionPadInputs()
        val ports = listOf(
            com.ambient.tv.ui.gamepad.retro.RetroPortSnapshot(1, 12000, -6000, 0, 9000, 3000, 1000),
            com.ambient.tv.ui.gamepad.retro.RetroPortSnapshot(2, -12000, 8000, -32768, -9000, 2000, 16000),
            com.ambient.tv.ui.gamepad.retro.RetroPortSnapshot(4, 0, 0, 0, 0, 18000, 0),
        )
        val reads = mutableListOf<Int>()
        input.updateHardware(ports.size) { reads += it; ports[it] }
        assertEquals(listOf(0, 1, 2), reads)
        assertEquals(7, input.buttons)
        assertEquals(12000 / 32767f, input.axis(0), 0f)
        assertEquals(8000 / 32767f, input.axis(1), 0f)
        assertEquals(-1f, input.axis(2), 0f)
        assertEquals(9000 / 32767f, input.axis(3), 0f)
        assertEquals(18000 / 32767f, input.trigger(0), 0f)
        assertEquals(16000 / 32767f, input.trigger(1), 0f)
        input.touchButtons = 8
        input.updateHardware(0) { error("unexpected sample") }
        assertEquals(8, input.buttons)
        assertEquals(0f, input.axis(2), 0f)
        assertEquals(0f, input.trigger(0), 0f)
    }

    @Test fun unchangedSnapshotIsReusedAndOtherInputFieldsSurviveProjection() {
        val input = CompanionPadInputs()
        val initial = CompanionGamepadState(pointer = CompanionPointerState(kind = "mouse", dx = .25f),
            motion = CompanionMotionState(mask = 1), sessionId = "game", contextRevision = 7L)
        val neutral = input.snapshot(initial)
        assertNotSame(initial, neutral)
        assertSame(neutral, input.snapshot(neutral))
        input.hardwareButtons = 1
        input.touchStick(0, .5f, -0f)
        val changed = input.snapshot(neutral)
        assertEquals(1, changed.buttons)
        assertEquals(.5f, changed.leftX, 0f)
        assertSame(initial.pointer, changed.pointer)
        assertSame(initial.motion, changed.motion)
        assertEquals(initial.sessionId, changed.sessionId)
        assertEquals(initial.contextRevision, changed.contextRevision)
        assertSame(changed, input.snapshot(changed))
    }

    @Test fun projectionPreservesDataClassSignedZeroAndLegacyTriggerSemantics() {
        val input = CompanionPadInputs()
        val previous = CompanionGamepadState(leftTrigger = -0f, rightTrigger = 0f)
        val next = input.snapshot(previous)
        assertNotSame(previous, next)
        assertEquals(0f.toBits(), next.leftTrigger!!.toBits())
        assertFalse(companionHardwarePadEdge(previous, next))
        assertSame(next, input.snapshot(next))
        input.touchStick(0, -0f, 0f)
        val signed = input.snapshot(next)
        assertNotSame(next, signed)
        assertEquals((-0f).toBits(), signed.leftX.toBits())
        assertFalse(companionHardwarePadEdge(next, signed))
    }

    @Test fun hardwareEdgesKeepReleaseAndTriggerTransitionsButNotAnalogTravel() {
        val neutral = CompanionGamepadState()
        val active = neutral.copy(leftX = .5f, rightY = -.5f)
        assertFalse(companionHardwarePadEdge(neutral, active))
        assertFalse(companionHardwarePadEdge(active, active.copy(leftX = .75f)))
        assertTrue(companionHardwarePadEdge(active, active.copy(leftX = 0f)))
        assertTrue(companionHardwarePadEdge(active, active.copy(rightY = 0f)))
        assertTrue(companionHardwarePadEdge(neutral, neutral.copy(buttons = 1)))
        assertTrue(companionHardwarePadEdge(neutral, neutral.copy(leftTrigger = .1f)))
        assertTrue(companionHardwarePadEdge(neutral.copy(rightTrigger = .1f), neutral))
        assertFalse(companionHardwarePadEdge(neutral.copy(leftTrigger = .1f), neutral.copy(leftTrigger = .8f)))
    }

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

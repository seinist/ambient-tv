package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class SdrHdrFrameGateTest {
    @Test fun callbackBurstIsOneTaskButEveryQueuedBufferIsPresented() {
        val gate = SdrHdrFrameGate()
        assertTrue(gate.available())
        assertFalse(gate.available())
        // Two buffers were queued: both are latched and shown in order, none stays behind or is dropped.
        assertEquals(2, gate.consume(connected = true))
        // Replaying the queued callback cannot submit further copies of that image.
        repeat(30) { assertEquals(0, gate.consume(connected = true)) }
        assertTrue(gate.available())
        assertEquals(1, gate.consume(connected = true))
    }

    @Test fun longBurstIsBoundedAboveAnyQueueDepth() {
        val gate = SdrHdrFrameGate()
        assertTrue(gate.available())
        repeat(30) { assertFalse(gate.available()) }
        assertEquals(8, gate.consume(connected = true))
    }

    @Test fun earlyCallbacksKeepTheirBuffersUntilTheWindowConnects() {
        val gate = SdrHdrFrameGate()
        assertTrue(gate.available())
        assertEquals(0, gate.consume(connected = false))
        assertTrue(gate.available())
        assertFalse(gate.available())
        assertEquals(0, gate.consume(connected = false))
        assertEquals(3, gate.consume(connected = true))
        assertEquals(0, gate.consume(connected = true))
    }

    @Test fun duplicateTimestampsDoNotRepeatSwapsAndBackwardsSeeksRemainValid() {
        val gate = SdrHdrFrameGate()
        assertTrue(gate.acceptTimestamp(25_000_000_000L))
        assertFalse(gate.acceptTimestamp(25_000_000_000L))
        assertTrue(gate.acceptTimestamp(1_000_000_000L))
        assertFalse(gate.acceptTimestamp(1_000_000_000L))
        gate.discontinuity()
        assertTrue(gate.acceptTimestamp(1_000_000_000L))
        repeat(3) { assertTrue(gate.acceptTimestamp(0L)) }
    }
}

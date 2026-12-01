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

    @Test fun unknownTimestampsDoNotEraseLastPositiveTimestamp() {
        val gate = SdrHdrFrameGate()
        for (timestamp in longArrayOf(1L, 127L, 128L, Long.MAX_VALUE)) {
            assertTrue(gate.acceptTimestamp(timestamp))
            for (unknown in longArrayOf(0L, -1L, Long.MIN_VALUE)) {
                assertTrue(gate.acceptTimestamp(unknown))
                assertFalse(gate.acceptTimestamp(timestamp))
            }
            gate.discontinuity()
            assertTrue(gate.acceptTimestamp(timestamp))
            assertFalse(gate.acceptTimestamp(timestamp))
            gate.discontinuity()
        }
    }

    @Test fun primitiveTimestampGateMatchesNullableReferenceAcrossMixedOperations() {
        val random = kotlin.random.Random(613)
        val gate = SdrHdrFrameGate()
        var remembered: Long? = null
        var pending = 0
        var scheduled = false
        repeat(100_000) {
            when (random.nextInt(8)) {
                0 -> { gate.discontinuity(); remembered = null }
                1 -> {
                    pending = (pending + 1).coerceAtMost(8)
                    val expected = !scheduled
                    scheduled = true
                    assertEquals(expected, gate.available())
                }
                2 -> {
                    val connected = random.nextBoolean()
                    scheduled = false
                    val expected = if (connected) pending else 0
                    if (connected) pending = 0
                    assertEquals(expected, gate.consume(connected))
                }
                else -> {
                    val timestamp = when (random.nextInt(7)) {
                        0 -> 0L
                        1 -> Long.MIN_VALUE
                        2 -> Long.MAX_VALUE
                        3 -> remembered ?: 1L
                        4 -> -1L
                        5 -> 128L
                        else -> random.nextLong(1L, Long.MAX_VALUE)
                    }
                    val expected = timestamp <= 0L || remembered != timestamp
                    if (timestamp > 0L && expected) remembered = timestamp
                    assertEquals(expected, gate.acceptTimestamp(timestamp))
                }
            }
        }
    }
}

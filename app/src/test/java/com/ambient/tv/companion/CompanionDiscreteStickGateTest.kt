package com.ambient.tv.companion

import org.junit.Assert.*
import org.junit.Test

class CompanionDiscreteStickGateTest {
    private fun CompanionDiscreteStickGate.right(hint: Int, x: Float, y: Float, now: Long) =
        update(hint shl 4, 0f, 0f, x, y, now)

    @Test fun rapidCTapKeepsFullTravelAndDistinctNeutralGap() {
        val gate = CompanionDiscreteStickGate()
        gate.right(1, -1f, 0f, 100)
        assertEquals(-1f, gate.axis(2, -1f), 0f)
        gate.right(0, 0f, 0f, 101)
        gate.right(1, -1f, 0f, 102)
        gate.right(0, 0f, 0f, 103)
        assertEquals(-1f, gate.axis(2, 0f), 0f)
        assertEquals(32L, gate.nextReleaseDelay(103))
        gate.settle(135)
        assertEquals(0f, gate.axis(2, 0f), 0f)
        assertEquals(17L, gate.nextReleaseDelay(135))
        gate.settle(152)
        assertEquals(-1f, gate.axis(2, 0f), 0f)
        gate.settle(187)
        assertEquals(0f, gate.axis(2, 0f), 0f)
        assertNull(gate.nextReleaseDelay(187))
    }

    @Test fun keypadTransitionsNeverCombineUnrelatedVectorsIntoDiagonal() {
        val gate = CompanionDiscreteStickGate()
        gate.right(1, -1f, 0f, 100)
        gate.right(4, 0f, -1f, 102)
        assertEquals(-1f, gate.axis(2, 0f), 0f)
        assertEquals(0f, gate.axis(3, -1f), 0f)
        gate.settle(135)
        assertEquals(0f, gate.axis(2, 0f), 0f)
        assertEquals(-1f, gate.axis(3, -1f), 0f)
        gate.right(0, 0f, 0f, 136)
        gate.settle(170)
        assertEquals(0f, gate.axis(3, 0f), 0f)
    }

    @Test fun actualDiagonalsAndIndependentSticksRetainTheirOwnTiming() {
        val gate = CompanionDiscreteStickGate()
        gate.update(0x52, 1f, 0f, -1f, -1f, 100)
        gate.update(0x50, 0f, 0f, -1f, -1f, 103)
        assertEquals(1f, gate.axis(0, 0f), 0f)
        assertEquals(-1f, gate.axis(2, -1f), 0f)
        assertEquals(-1f, gate.axis(3, -1f), 0f)
        gate.settle(135)
        assertEquals(0f, gate.axis(0, 0f), 0f)
        assertEquals(-1f, gate.axis(2, -1f), 0f)
        gate.update(0, 0f, 0f, 0f, 0f, 140)
        assertEquals(0f, gate.axis(2, 0f), 0f)
        assertEquals(0f, gate.axis(3, 0f), 0f)
        assertNull(gate.nextReleaseDelay(140))
    }

    @Test fun ordinaryAnalogAndUnsubstantiatedHintsNeverCreateRetainedMovement() {
        for (hint in 0..15) {
            for (x in listOf(-.9f, -.3f, 0f, .3f, .9f)) {
                for (y in listOf(-.8f, 0f, .8f)) {
                    val gate = CompanionDiscreteStickGate()
                    gate.right(hint, x, y, 100)
                    assertEquals(x, gate.axis(2, x), 0f)
                    assertEquals(y, gate.axis(3, y), 0f)
                    gate.right(0, 0f, 0f, 101)
                    assertEquals(0f, gate.axis(2, 0f), 0f)
                    assertEquals(0f, gate.axis(3, 0f), 0f)
                    assertNull(gate.nextReleaseDelay(101))
                }
            }
        }
        for (hint in listOf(0, 2, 3)) {
            val gate = CompanionDiscreteStickGate()
            gate.right(hint, -1f, 0f, 100)
            gate.right(0, 0f, 0f, 101)
            assertEquals(0f, gate.axis(2, 0f), 0f)
        }
    }

    @Test fun unrelatedAnalogComponentKeepsFollowingLatestSampleDuringPulse() {
        val gate = CompanionDiscreteStickGate()
        gate.right(1, -1f, .2f, 100)
        gate.right(0, .4f, -.6f, 101)
        assertEquals(-1f, gate.axis(2, .4f), 0f)
        assertEquals(-.6f, gate.axis(3, -.6f), 0f)
        gate.settle(135)
        assertEquals(.4f, gate.axis(2, .4f), 0f)
        assertEquals(-.6f, gate.axis(3, -.6f), 0f)
    }

    @Test fun backlogIsBoundedAndHardClearDropsEveryRetainedVector() {
        val gate = CompanionDiscreteStickGate()
        gate.right(1, -1f, 0f, 100)
        repeat(32) { index ->
            if (index % 2 == 0) gate.right(0, 0f, 0f, 100)
            else gate.right(1, -1f, 0f, 100)
        }
        assertTrue(runCatching { gate.right(0, 0f, 0f, 100) }.isFailure)
        gate.clear()
        gate.settle(10000)
        assertEquals(0f, gate.axis(2, 0f), 0f)
        assertNull(gate.nextReleaseDelay(10000))
        gate.right(2, 1f, 0f, 10001)
        assertEquals(1f, gate.axis(2, 1f), 0f)
    }
}

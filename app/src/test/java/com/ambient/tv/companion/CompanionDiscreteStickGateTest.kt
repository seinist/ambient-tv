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

    @Test fun allFourEventVectorSequencesReplayInOrderOnBothSticks() {
        val zero = 0f to 0f
        val vectors = (-1..1).flatMap { x -> (-1..1).map { y -> x.toFloat() to y.toFloat() } }
        fun hint(v: Pair<Float, Float>): Int =
            (if (v.first < 0f) 1 else if (v.first > 0f) 2 else 0) or
                (if (v.second < 0f) 4 else if (v.second > 0f) 8 else 0)
        fun compressed(samples: List<Pair<Float, Float>>) = buildList {
            add(zero)
            for (sample in samples) if (last() != sample) add(sample)
        }

        for (a in vectors) for (b in vectors) for (c in vectors) for (d in vectors) {
            val left = listOf(a, b, c, d, zero)
            val right = listOf(d, c, b, a, zero)
            val gate = CompanionDiscreteStickGate()
            val actual = Array(2) { mutableListOf(0L to zero) }
            var now = 100L
            var rawLeft = zero
            var rawRight = zero
            fun observe() {
                val samples = listOf(
                    gate.axis(0, rawLeft.first) to gate.axis(1, rawLeft.second),
                    gate.axis(2, rawRight.first) to gate.axis(3, rawRight.second),
                )
                for (i in 0..1) if (actual[i].last().second != samples[i]) {
                    val previous = actual[i].last()
                    if (actual[i].size > 1) {
                        assertTrue(now - previous.first >= if (previous.second == zero) 17L else 35L)
                    }
                    actual[i].add(now to samples[i])
                }
            }
            for (i in left.indices) {
                rawLeft = left[i]
                rawRight = right[i]
                gate.update(hint(rawLeft) or (hint(rawRight) shl 4),
                    rawLeft.first, rawLeft.second, rawRight.first, rawRight.second, now)
                observe()
            }
            repeat(10) {
                val delay = gate.nextReleaseDelay(now) ?: return@repeat
                assertTrue(delay in 1L..35L)
                now += delay
                gate.settle(now)
                observe()
            }
            assertNull(gate.nextReleaseDelay(now))
            assertEquals(compressed(left), actual[0].map { it.second })
            assertEquals(compressed(right), actual[1].map { it.second })
        }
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

package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class Media3RenderSampleTest {
    @Test fun baselineAndWindowExcludeWarmupCounts() {
        val sample = Media3RenderSample(3)
        val identity = Any()
        for (tick in 1..9) {
            assertEquals(tick >= 3, sample.observe(identity, tick * 2L, tick * 18L))
            val result = sample.finishIfReady(6)
            if (tick < 9) assertNull(result)
            else assertEquals(Media3RenderSample.Result(12, 108), result)
        }
        assertFalse(sample.observe(identity, 20, 180))
    }

    @Test fun replacementAndCounterRegressionRestartWarmupAtEveryPosition() {
        for (replace in listOf(false, true)) for (position in 1..9) {
            val sample = Media3RenderSample(3)
            val first = Any()
            for (tick in 1..position) {
                sample.observe(first, tick * 100L, tick * 200L)
                sample.finishIfReady(6)
            }
            // New decoder may already have larger counts; same-object reset may drop only one count.
            val next = if (replace) Any() else first
            val drop = if (replace) 20_000L else 0L
            val render = 30_000L
            for (tick in 0..8) {
                assertEquals(tick >= 2, sample.observe(next, drop + tick * 2L, render + tick * 18L))
                val result = sample.finishIfReady(6)
                if (tick < 8) assertNull(result)
                else assertEquals(Media3RenderSample.Result(12, 108), result)
            }
        }
    }

    @Test fun missingCountersAndInvalidCountsRequireFreshWarmup() {
        for (invalid in listOf(null, -1L to 500L, 500L to -1L)) {
            val sample = Media3RenderSample(3)
            val identity = Any()
            repeat(8) {
                sample.observe(identity, it.toLong(), it * 2L)
                assertNull(sample.finishIfReady(6))
            }
            if (invalid == null) sample.reset()
            else assertFalse(sample.observe(identity, invalid.first, invalid.second))
            assertNull(sample.finishIfReady(6))
            for (tick in 1..9) {
                sample.observe(identity, 100L + tick, 100L + 10 * tick)
                val result = sample.finishIfReady(6)
                if (tick < 9) assertNull(result)
                else assertEquals(Media3RenderSample.Result(6, 60), result)
            }
        }
    }

    @Test fun noFramesNeverSettlesButAllDroppedFramesAreEvidence() {
        val sample = Media3RenderSample(3)
        val identity = Any()
        repeat(90) {
            sample.observe(identity, 500, 1000)
            assertNull(sample.finishIfReady(6))
        }
        for (tick in 1..9) {
            sample.observe(identity, 500L + tick * 10, 1000)
            val result = sample.finishIfReady(6)
            if (tick < 9) assertNull(result)
            else assertEquals(Media3RenderSample.Result(60, 0), result)
        }
    }

    @Test fun variableSampleLengthRetainsExistingLivePreferenceSemantics() {
        val sample = Media3RenderSample(3)
        val identity = Any()
        for (tick in 1..6) {
            sample.observe(identity, 0, tick * 10L)
            assertNull(sample.finishIfReady(20))
        }
        sample.observe(identity, 0, 70)
        assertEquals(Media3RenderSample.Result(0, 40), sample.finishIfReady(4))
    }
}

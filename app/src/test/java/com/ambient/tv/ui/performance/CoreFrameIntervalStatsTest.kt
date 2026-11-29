package com.ambient.tv.ui.performance

import org.junit.Assert.*
import org.junit.Test

class CoreFrameIntervalStatsTest {
    @Test fun exactSlowestPercentUsesRealFrameIntervals() {
        val samples = LongArray(200) { 16_000_000 }
        samples[0] = 100_000_000
        samples[199] = 50_000_000
        val stats = coreFrameIntervalStats(samples)!!
        assertEquals(200, stats.samples)
        assertEquals(1000.0 / 75.0, stats.onePercentLowFps!!, 0.0001)
        assertEquals(16.0, stats.p99Ms, 0.0001)
        assertEquals(100.0, stats.maxMs, 0.0001)
    }
    @Test fun missingOrWarmupSamplesStayUnknown() {
        assertNull(coreFrameIntervalStats(longArrayOf(0, -1)))
        assertNull(coreFrameIntervalStats(LongArray(99) { 16_000_000 })!!.onePercentLowFps)
        assertEquals(50.0, coreFrameIntervalStats(LongArray(100) { 20_000_000 })!!.onePercentLowFps!!, 0.0001)
    }
}

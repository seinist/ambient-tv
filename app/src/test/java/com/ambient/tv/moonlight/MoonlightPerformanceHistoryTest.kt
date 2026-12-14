package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightPerformanceHistoryTest {
    @Test fun unknownIntervalsRemainGapsAndHistoryIsBounded() {
        val history = MoonlightPerformanceHistory()
        repeat(300) { i -> history.record(1, "session", i * 1000L, null) }
        val points = history.gap(300_000L)
        assertEquals(121, points.size)
        assertEquals(180_000L, points.first().realtimeMs)
        assertTrue(points.all { point -> MoonlightGraphMetric.entries.all { point.value(it) == null } })
        assertEquals(1, history.record(2, "new-session", 301_000L, null).size)
        assertEquals(1, history.record(2, "different-measurement", 302_000L, null).size)
        history.clear()
        assertTrue(history.gap(303_000L).isEmpty())
    }

    @Test fun staleOrFutureEngineSamplesAreNotShown() {
        assertTrue(moonlightPerformanceSampleFresh(1_000_000_000L, 4_000_000_000L))
        assertFalse(moonlightPerformanceSampleFresh(1_000_000_000L, 4_000_000_001L))
        assertFalse(moonlightPerformanceSampleFresh(2_000_000_000L, 1_000_000_000L))
        assertFalse(moonlightPerformanceSampleFresh(0L, 1_000_000_000L))
    }

    @Test fun emptyHistoryStopsAgingAfterGap() {
        val history = MoonlightPerformanceHistory()
        history.record(1, "session", 1000, null)
        assertTrue(history.advanceGap(4000).isEmpty())
    }

    @Test fun graphMetricUnitsAndEstimationAreExplicit() {
        assertTrue(MoonlightGraphMetric.RTT.milliseconds)
        assertFalse(MoonlightGraphMetric.NETWORK_GAP.estimated)
        assertTrue(MoonlightGraphMetric.CALLBACK_DEFICIT.estimated)
        assertFalse(MoonlightGraphMetric.OUTPUT_DISCARD.milliseconds)
        assertEquals(6, MoonlightGraphMetric.entries.map { it.key }.distinct().size)
    }
}

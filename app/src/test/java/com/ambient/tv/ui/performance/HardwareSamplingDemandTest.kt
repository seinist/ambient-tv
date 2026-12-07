package com.ambient.tv.ui.performance

import org.junit.Assert.*
import org.junit.Test

class HardwareSamplingDemandTest {
    @Test fun hiddenHardwareCardDoesNotRequestCountersFromSavedDetailLevel() {
        val demand = hardwareSamplingDemand(false, { true }, emptyList(), false, true)
        assertEquals(HardwareSamplingDemand(false, false, false, false, false, false,
            false, false, false, true), demand)
    }

    @Test fun graphOnlyDemandIncludesItsInputsButNotUnrelatedClocks() {
        val demand = hardwareSamplingDemand(true, { false }, listOf("app_ram", "core:7"), false, false)
        assertEquals(HardwareSamplingDemand(false, true, true, false, true, false,
            false, true, false, false), demand)
    }

    @Test fun coreCardKeepsItsOwnUtilizationAndClockContract() {
        val demand = hardwareSamplingDemand(false, { true }, emptyList(), true, false)
        assertEquals(HardwareSamplingDemand(false, false, false, false, true, false,
            false, true, true, false), demand)
    }

    @Test fun gpuClockDoesNotRequireGpuUtilization() {
        val demand = hardwareSamplingDemand(true, { it == "gpuClock" }, emptyList(), false, false)
        assertEquals(HardwareSamplingDemand(false, false, false, false, false, false,
            true, false, false, false), demand)
    }

    @Test fun pssCacheReadsOnlyOnDemandAndRearmsAfterHiddenSample() {
        val cache = PssSampleCache()
        var reads = 0
        repeat(100) {
            assertNull(cache.sample(false, it * 500L) { error("Hidden PSS read") })
        }
        assertEquals(10L, cache.sample(true, 50_000) { reads++; 10L })
        assertEquals(10L, cache.sample(true, 54_999) { error("Early read") })
        assertNull(cache.sample(true, 55_000) { reads++; null })
        assertNull(cache.sample(true, 55_001) { error("Failed read is also rate limited") })
        assertNull(cache.sample(false, 55_002) { error("Hidden PSS read") })
        assertEquals(20L, cache.sample(true, 55_003) { reads++; 20L })
        assertEquals(3, reads)
    }

    @Test fun mediaDemandMatchesTheHardwareMetricCatalog() {
        val hardwareIds = setOf("appCpu", "appRam", "systemCpu", "gpu", "ram", "thermal", "gpuClock")
        val specs = com.ambient.tv.ui.player.statisticsMetrics(com.ambient.tv.ui.player.StatisticsCardKind.HARDWARE)
        for (spec in specs) {
            assertEquals(spec.id, spec.id !in hardwareIds,
                hardwareMediaMetricsRequested(true) { it == spec.id })
            assertFalse(hardwareMediaMetricsRequested(false) { it == spec.id })
        }
        assertFalse(hardwareMediaMetricsRequested(true) { false })
        assertFalse(hardwareMediaMetricsRequested(false) { true })
    }

    @Test fun mediaDemandMatchesOnlyDisplayedMetrics() {
        val selected = setOf("appCpu", "output", "target", "dropped", "buffer", "audioBitrate", "processing")
        val video = mediaPerformanceDemand(2, true, true, selected::contains)
        assertEquals(setOf("output", "target", "dropped", "buffer", "audioBitrate", "processing"), video.metrics)
        assertTrue(video.frameCounters)
        assertTrue(video.frameWindow)
        assertFalse(video.media3Events)
        val dedicatedFps = mediaPerformanceDemand(2, true, false, selected::contains)
        assertEquals(setOf("dropped", "buffer", "audioBitrate", "processing"), dedicatedFps.metrics)
        assertTrue(dedicatedFps.frameCounters)
        assertFalse(dedicatedFps.frameWindow)
        val audio = mediaPerformanceDemand(2, false, true, selected::contains)
        assertEquals(setOf("buffer", "audioBitrate"), audio.metrics)
        assertFalse(audio.frameCounters)
        assertFalse(mediaPerformanceDemand(0, true, false) { true }.hasMetrics)
    }

}

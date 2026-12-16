package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackProcessingTrackTest {
    private val off: (String) -> String = { "$it off" }

    @Test fun firstSampleIsABaselineWithoutMarker() {
        val track = PlaybackProcessingTrack(60_000L)
        assertTrue(track.record(1_000L, listOf("gpu-next / Vulkan", "deband"), off))
        assertEquals(listOf("gpu-next / Vulkan", "deband"), track.current)
        assertTrue(track.markers.isEmpty())
        assertFalse(track.record(2_000L, listOf("gpu-next / Vulkan", "deband"), off))
    }

    @Test fun changesBecomeMarkers() {
        val track = PlaybackProcessingTrack(60_000L)
        track.record(0L, listOf("gpu-next / Vulkan"), off)
        track.record(1_000L, listOf("gpu-next / Vulkan", "SVP 23.976 → 60 fps"), off)
        track.record(2_000L, listOf("gpu-next / Vulkan", "SVP 23.976 → 60 fps", "deband", "denoise"), off)
        track.record(3_000L, listOf("gpu-next / Vulkan"), off)
        assertEquals(listOf("SVP 23.976 → 60 fps", "deband +1", "SVP 23.976 → 60 fps off").map { it.take(24) },
            track.markers.map { it.label })
        assertEquals(listOf(1_000L, 2_000L, 3_000L), track.markers.map { it.realtimeMs })
    }

    @Test fun oldMarkersLeaveTheWindowAndBreaksStartANewBaseline() {
        val track = PlaybackProcessingTrack(10_000L)
        track.record(0L, listOf("a"), off)
        track.record(1_000L, listOf("a", "b"), off)
        assertEquals(1, track.markers.size)
        assertTrue(track.record(20_000L, null, off))
        assertTrue(track.markers.isEmpty())
        track.breakTrack()
        track.record(21_000L, listOf("c"), off)
        assertTrue(track.markers.isEmpty())
        assertEquals(listOf("c"), track.current)
    }

    @Test fun appliedStagesSplitIntoChips() {
        val chips = appliedProcessingChips(AppliedVideoProcessing(
            videoFilters = "denoise, sharpen GPU (CAS)", deinterlacer = "off", upscaler = "n/a", frameInterpolation = "SVP 25 → 50 fps"))
        assertEquals(listOf("denoise", "sharpen GPU (CAS)", "SVP 25 → 50 fps"), chips)
        assertTrue(appliedProcessingChips(AppliedVideoProcessing()).isEmpty())
    }
}

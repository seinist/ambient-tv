package com.ambient.tv.ui.player

import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.ui.player.backend.mpvSmoothingDisplayRateCap
import com.ambient.tv.ui.player.backend.mpvSmoothingKeepsDisplayRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothingTargetCapTest {
    private fun mode(w: Int, h: Int, hz: Float) = SupportedDisplayMode(DisplayRefreshRateMatcher.modeKey(w, h, hz), 0, w, h, hz)
    private val modes = listOf(mode(3840, 2160, 120f), mode(3840, 2160, 60f), mode(3840, 2160, 50f),
        mode(1920, 1080, 120f), mode(1920, 1080, 59.94f))

    @Test
    fun capHoldsAFastDisplayAtSixty() {
        assertEquals(mode(3840, 2160, 60f), DisplayRefreshRateMatcher.capRefreshRate(modes, mode(3840, 2160, 120f), 60f))
        assertEquals(mode(1920, 1080, 59.94f), DisplayRefreshRateMatcher.capRefreshRate(modes, mode(1920, 1080, 120f), 60f))
    }

    @Test
    fun noCapOrSlowDisplayStaysUnchanged() {
        val selected = mode(3840, 2160, 120f)
        assertSame(selected, DisplayRefreshRateMatcher.capRefreshRate(modes, selected, null))
        val sixty = mode(3840, 2160, 60f)
        assertSame(sixty, DisplayRefreshRateMatcher.capRefreshRate(modes, sixty, 60f))
        // No permitted mode within the cap at that resolution: keep the selection.
        val lone = mode(2560, 1440, 120f)
        assertSame(lone, DisplayRefreshRateMatcher.capRefreshRate(modes + lone, lone, 60f))
        assertNull(DisplayRefreshRateMatcher.capRefreshRate(modes, null, 60f))
    }

    @Test
    fun maxSixtyTargetKeepsTheDisplayRateWithACap() {
        val o = MpvImageOptions(smoothing = true, smoothingTarget = "max60").normalized()
        assertEquals("max60", o.smoothingTarget)
        assertTrue(mpvSmoothingKeepsDisplayRate(o, liveStream = false, audioOnly = false))
        assertEquals(60f, mpvSmoothingDisplayRateCap(o, liveStream = false, audioOnly = false))
        assertNull(mpvSmoothingDisplayRateCap(o.copy(smoothingTarget = "display"), false, false))
        assertNull(mpvSmoothingDisplayRateCap(o.copy(smoothing = false), false, false))
        assertNull(mpvSmoothingDisplayRateCap(o, liveStream = true, audioOnly = false))
    }

    @Test
    fun entryLabelsCoverEveryTarget() {
        assertEquals(com.ambient.tv.R.string.svp_max_60, mpvSmoothingTargetLabel("max60"))
        assertEquals(com.ambient.tv.R.string.mpv_smoothing_target_double, mpvSmoothingTargetLabel("double"))
        assertEquals(com.ambient.tv.R.string.svp_display_rate, mpvSmoothingTargetLabel("display"))
        assertEquals(com.ambient.tv.R.string.mpv_smoothing_sphinx, mpvSmoothingFilterLabel("sphinx"))
    }

    @Test
    fun smoothingStateNamesWhatHoldsIt() {
        fun state(smoothing: Boolean = true, svp: Boolean = false, gpu: Boolean = true, live: Boolean = false,
            encoded: Boolean = false, applied: Boolean = false, source: Double? = 23.976, display: Double? = 60.0) =
            com.ambient.tv.ui.player.backend.mpvSmoothingState(smoothing, svp, gpu, live, encoded, applied, source, display)
        assertEquals(com.ambient.tv.ui.player.backend.MpvSmoothingState.OFF, state(smoothing = false))
        // Either/or: SVP selected wins over everything else.
        assertEquals(com.ambient.tv.ui.player.backend.MpvSmoothingState.SVP_SELECTED, state(svp = true, applied = true))
        assertEquals(com.ambient.tv.ui.player.backend.MpvSmoothingState.NO_GPU, state(gpu = false))
        assertEquals(com.ambient.tv.ui.player.backend.MpvSmoothingState.LIVE, state(live = true))
        assertEquals(com.ambient.tv.ui.player.backend.MpvSmoothingState.PASSTHROUGH, state(encoded = true))
        assertEquals(com.ambient.tv.ui.player.backend.MpvSmoothingState.RUNNING, state(applied = true))
        assertEquals(com.ambient.tv.ui.player.backend.MpvSmoothingState.STARTING, state(source = null))
        assertEquals(com.ambient.tv.ui.player.backend.MpvSmoothingState.RATES_MATCH, state(source = 60.0))
    }

    @Test
    fun fpsLabelsDropWholeNumberDecimals() {
        assertEquals("60", smoothingFps(60.0))
        assertEquals("24", smoothingFps(23.999))
        assertTrue(smoothingFps(23.976).startsWith("23") && smoothingFps(23.976).endsWith("98"))
    }
}

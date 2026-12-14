package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class InterpolationCadenceModeTest {
    private fun mode(w: Int, h: Int, hz: Float) = SupportedDisplayMode(DisplayRefreshRateMatcher.modeKey(w, h, hz), 0, w, h, hz)
    private val uhd60 = mode(3840, 2160, 60f)
    private val tv = listOf(mode(3840, 2160, 23.976f), mode(3840, 2160, 24f), mode(3840, 2160, 25f),
        mode(3840, 2160, 50f), mode(3840, 2160, 59.94f), uhd60, mode(1920, 1080, 50f))

    private fun pick(fps: Float, modes: List<SupportedDisplayMode> = tv, current: Float = 60f) =
        DisplayRefreshRateMatcher.interpolationCadenceMode(modes, uhd60, fps, current)

    @Test
    fun cheapestCleanMultipleAtTheSameResolution() {
        assertEquals(50f, pick(25f)!!.refreshRate)               // 2×: 25 synthesized/s instead of ~55
        assertEquals(59.94f, pick(23.976f)!!.refreshRate)        // 2.5× on the NTSC rate, not drifting 60.00
        assertEquals(60f, pick(24f)!!.refreshRate)               // 2.5×
        assertEquals(59.94f, pick(29.97f)!!.refreshRate)         // 2×
        // A 2× NTSC mode beats 2.5×: 24 synthesized/s instead of 48.
        assertEquals(47.952f, pick(23.976f, tv + mode(3840, 2160, 47.952f))!!.refreshRate)
        // Never the source rate itself (nothing to interpolate) nor another resolution.
        assertEquals(3840, pick(25f)!!.width)
    }

    @Test
    fun noCleanCadenceOrNoRateKeepsTheSelection() {
        assertSame(uhd60, pick(50f))          // 100 Hz would raise the load: kept
        assertSame(uhd60, pick(0f))
        assertSame(uhd60, pick(23.976f, listOf(uhd60)))
        // A faster display is never chosen above max(current, 60 Hz).
        assertSame(uhd60, pick(60f, tv + mode(3840, 2160, 120f)))
    }

    @Test
    fun sourceTargetIsAStoredRateChoice() {
        assertEquals(5, com.ambient.tv.data.local.SvpOptions(rateDivisor = 5).normalized().rateDivisor)
        assertEquals(1, com.ambient.tv.data.local.SvpOptions(rateDivisor = 6).normalized().rateDivisor)
        // SVP fills the (new) display rate.
        assertEquals(50.0, com.ambient.tv.ui.player.backend.svpOutputFps(50.0, com.ambient.tv.data.local.SvpOptions(rateDivisor = 5))!!, 0.001)
    }
}

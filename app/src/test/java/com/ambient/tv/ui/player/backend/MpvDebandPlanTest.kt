package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvDebandPlanTest {
    private fun plan(chosen: String = "medium", high: Boolean = false, hdr: Boolean = false, lowEnd: Boolean = false,
                     source: Pair<Int, Int> = 1920 to 1080, surface: Pair<Int, Int> = 1920 to 1080) =
        mpvDebandPlan(chosen, high, hdr, lowEnd, source.first, source.second, surface.first, surface.second)

    @Test fun eightBitSourcesKeepTheChosenDeband() {
        assertEquals(MpvDebandPlan("medium", 16, null), plan())
        assertEquals(MpvDebandPlan("strong", 16, null), plan("strong", source = 3840 to 2160))
        assertEquals(MpvDebandPlan("off", 16, null), plan("off"))
    }

    @Test fun highBitDepthAndHdrSourcesSkipDeband() {
        assertEquals(MpvDebandPlan("off", 16, "high-bit-depth"), plan(high = true))
        assertEquals(MpvDebandPlan("off", 16, "high-bit-depth"), plan("strong", hdr = true))
    }

    @Test fun lowEndSkipsHalfSizeDownscalesAndNarrowsTheRadius() {
        assertEquals(MpvDebandPlan("medium", 8, null), plan(lowEnd = true))
        assertEquals(MpvDebandPlan("off", 8, "4k-source"), plan(lowEnd = true, source = 3840 to 2160))
        // Also when the 4K source is drawn 1:1 into a 4K buffer.
        assertEquals("4k-source", plan(lowEnd = true, source = 3840 to 2160, surface = 3840 to 2160).reason)
        assertEquals("4k-source", plan(lowEnd = true, source = 4096 to 2160, surface = 3840 to 2160).reason)
        // 1080p drawn into a quarter-size window is still a downscale.
        assertEquals("downscaled", plan(lowEnd = true, surface = 960 to 540).reason)
        // A moderate downscale (1440p on 1080p) and an upscale keep it.
        assertEquals("medium", plan(lowEnd = true, source = 2560 to 1440).deband)
        assertEquals("medium", plan(lowEnd = true, source = 1280 to 720).deband)
        // Unknown geometry keeps the choice until sizes arrive.
        assertEquals("medium", plan(lowEnd = true, source = 0 to 0).deband)
        // Capable GPUs keep deband on a 4K source.
        assertNull(plan(source = 3840 to 2160).reason)
    }

    @Test fun highBitDepthIsDetectedFromFormatsOrProfile() {
        assertTrue(mpvHighBitDepthSource(listOf("p010"), null))
        assertTrue(mpvHighBitDepthSource(listOf("mediacodec", "yuv420p10"), null))
        assertTrue(mpvHighBitDepthSource(listOf(null, "yuv420p10le"), null))
        assertTrue(mpvHighBitDepthSource(emptyList(), "Main 10"))
        assertTrue(mpvHighBitDepthSource(emptyList(), "High 10"))
        assertTrue(mpvHighBitDepthSource(emptyList(), "Profile 2"))
        assertFalse(mpvHighBitDepthSource(listOf("nv12", "yuv420p", "mediacodec", "rgba"), "Main"))
        assertFalse(mpvHighBitDepthSource(emptyList(), "Profile 0"))
        assertFalse(mpvHighBitDepthSource(emptyList(), "High"))
        assertFalse(mpvHighBitDepthSource(listOf(null), null))
    }
}

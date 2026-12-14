package com.ambient.tv.ui.moonlight

import com.ambient.tv.ui.player.SupportedDisplayMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonlightDisplayConfirmationTest {
    private val target = SupportedDisplayMode("3840x2160@60.000", 1, 3840, 2160, 60f, setOf(2))
    private val other = SupportedDisplayMode("1920x1080@60.000", 2, 1920, 1080, 60f, setOf(2))

    @Test fun matchingModeStillRequiresSystemEnabledHdr10WhenRequested() {
        for (requireHdr in listOf(false, true)) {
            for (hdrEnabled in listOf(false, true)) {
                for (mode in listOf(null, target, other)) {
                    val result = MoonlightDisplayResult(mode, hdr10 = hdrEnabled)
                    val expected = mode == target && (!requireHdr || hdrEnabled)
                    if (expected) assertTrue(result.confirms(target, requireHdr))
                    else assertFalse(result.confirms(target, requireHdr))
                }
            }
        }
    }

    @Test fun advertisedModeHdrCapabilityDoesNotOverrideSystemRestrictions() {
        assertFalse(MoonlightDisplayResult(target, hdr10 = false).confirms(target, true))
        assertTrue(MoonlightDisplayResult(target, hdr10 = false).confirms(target, false))
    }
}

package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvSvpHalfResidentTest {
    @Test
    fun maliWithSvpResidentAndNativeSupportUsesHalfSize() {
        assertTrue(mpvSvpHalfResident(svpResident = true, vulkanDevice = "Mali-G57 MC2", nativeSupported = true))
        assertTrue(mpvSvpHalfResident(svpResident = true, vulkanDevice = "ARM MALI-G710", nativeSupported = true))
    }

    @Test
    fun otherGpusAndRoutesKeepFullSize() {
        assertFalse(mpvSvpHalfResident(svpResident = true, vulkanDevice = "NVIDIA Tegra X1 (nvgpu)", nativeSupported = true))
        assertFalse(mpvSvpHalfResident(svpResident = true, vulkanDevice = "Adreno (TM) 730", nativeSupported = true))
        // Zero-copy without SVP keeps the full picture.
        assertFalse(mpvSvpHalfResident(svpResident = false, vulkanDevice = "Mali-G57 MC2", nativeSupported = true))
        // Older native libraries without the half route.
        assertFalse(mpvSvpHalfResident(svpResident = true, vulkanDevice = "Mali-G57 MC2", nativeSupported = false))
    }
}

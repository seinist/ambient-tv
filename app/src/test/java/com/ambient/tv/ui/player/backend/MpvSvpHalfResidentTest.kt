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

    @Test
    fun halfRouteDropsVoShadersOnlyWhileSvpRuns() {
        val o = com.ambient.tv.data.local.MpvImageOptions(sharpening = "cas", deband = "medium", svpMode = "light")
        val budget = mpvSvpGpuBudget(o, halfRoute = true)
        org.junit.Assert.assertEquals("off", budget.sharpening)
        org.junit.Assert.assertEquals("off", budget.deband)
        org.junit.Assert.assertEquals("bilinear", budget.scaler)
        org.junit.Assert.assertEquals(o, mpvSvpGpuBudget(o, halfRoute = false))
        val noSvp = o.copy(svpMode = "off")
        org.junit.Assert.assertEquals(noSvp, mpvSvpGpuBudget(noSvp, halfRoute = true))
    }

    @Test
    fun svpPriorityDropsEveryExtraOnlyWhileSvpInterpolates() {
        val o = com.ambient.tv.data.local.MpvImageOptions(sharpening = "cas", deband = "medium", denoise = "light",
            deblock = "medium", superResolution = true, filmGrain = "light", scaler = "lanczos",
            chromaScaler = "lanczos", brightness = 3, svpMode = "balanced",
            svp = com.ambient.tv.data.local.SvpOptions(priority = true))
        val budget = mpvSvpGpuBudget(o, halfRoute = false, svpInterpolates = true)
        org.junit.Assert.assertEquals(listOf("off", "off", "off", "off", "off"),
            listOf(budget.sharpening, budget.deband, budget.denoise, budget.deblock, budget.filmGrain))
        assertFalse(budget.superResolution)
        assertFalse(budget.sigmoid)
        org.junit.Assert.assertEquals(listOf("bilinear", "bilinear", "bilinear"),
            listOf(budget.scaler, budget.chromaScaler, budget.downscaler))
        // Colour adjustments are not GPU extras.
        org.junit.Assert.assertEquals(3, budget.brightness)
        // SVP planned but not interpolating this source, or the option off: unchanged.
        org.junit.Assert.assertEquals(o, mpvSvpGpuBudget(o, halfRoute = false, svpInterpolates = false))
        val without = o.copy(svp = o.svp.copy(priority = false))
        org.junit.Assert.assertEquals(without, mpvSvpGpuBudget(without, halfRoute = false, svpInterpolates = true))
    }

    @Test
    fun processingScaleOverridesTheAutomaticChoice() {
        assertFalse(mpvSvpHalfResident(true, "Mali-G57 MC2", true, processingScale = 1))
        assertTrue(mpvSvpHalfResident(true, "NVIDIA Tegra X1 (nvgpu)", true, processingScale = 2))
        assertFalse(mpvSvpHalfResident(true, "NVIDIA Tegra X1 (nvgpu)", true, processingScale = 0))
        assertFalse(mpvSvpHalfResident(false, "Mali-G57 MC2", true, processingScale = 2))
    }
}

package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.MpvImageOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvGpuRenderPathTest {
    private val plain = MpvImageOptions(deband = "off", sigmoid = false, scaler = "bilinear", chromaScaler = "bilinear",
        downscaler = "bilinear")

    private fun path(
        options: MpvImageOptions = plain,
        source: Pair<Int, Int> = 3840 to 2160,
        surface: Pair<Int, Int> = 3840 to 2160,
        zeroCopy: Boolean = true,
        sharpen: String = "0",
        shaders: List<String> = emptyList(),
        sdr: Boolean = true,
        other: Boolean = false,
        mali: Boolean = true,
        linearDownscaling: Boolean = true,
        vo: String = "gpu",
    ) = mpvGpuRenderPath(vo, source.first, source.second, surface.first, surface.second, zeroCopy, options, sharpen,
        shaders, sdr, other, mali, linearDownscaling)

    @Test fun nativeSizeWithoutRendererFeaturesRunsInOnePass() {
        val p = path()
        assertTrue(p.singlePass)
        assertEquals("yes", p.dumbMode)
        // No intermediates exist in a single pass; the format stays mpv's own choice.
        assertEquals("auto", p.fboFormat)
        // Scaler kernels and sigmoid are idle at 1:1, so the user's quality choices do not block it.
        assertTrue(path(options = MpvImageOptions(deband = "off")).singlePass)
        // HDR tone mapping keeps the normal route (peak measurement).
        assertFalse(path(sdr = false).singlePass)
    }

    @Test fun anythingSinglePassWouldDropKeepsTheNormalRoute() {
        assertFalse(path(surface = 1920 to 1080).singlePass)
        assertFalse(path(source = 1920 to 1080).singlePass)
        assertFalse(path(source = 3840 to 1600).singlePass)
        assertFalse(path(source = 0 to 0).singlePass)
        // Copy-back frames need the chosen chroma upscaler.
        assertFalse(path(options = MpvImageOptions(deband = "off"), zeroCopy = false).singlePass)
        assertTrue(path(zeroCopy = false).singlePass)
        assertFalse(path(options = plain.copy(deband = "light")).singlePass)
        assertFalse(path(sharpen = "0.2").singlePass)
        assertFalse(path(shaders = listOf("cas")).singlePass)
        assertFalse(path(other = true).singlePass)
        assertFalse(path(vo = "gpu-next").singlePass)
        assertEquals("auto", path(vo = "gpu-next").dumbMode)
    }

    @Test fun compactIntermediatesOnlyWhereTenBitsHoldThePicture() {
        // 1080p -> 4K upscaling on Mali, SDR, gamma light: rgb10_a2.
        assertEquals("rgb10_a2", path(source = 1920 to 1080).fboFormat)
        assertEquals("rgb10_a2", path(options = MpvImageOptions(sigmoid = false), source = 1920 to 1080).fboFormat)
        // Sigmoid upscaling and linear downscaling work in linear light: keep float.
        assertEquals("auto", path(options = MpvImageOptions(), source = 1920 to 1080).fboFormat)
        assertEquals("auto", path(source = 3840 to 2160, surface = 1920 to 1080).fboFormat)
        assertEquals("rgb10_a2", path(source = 3840 to 2160, surface = 1920 to 1080, linearDownscaling = false).fboFormat)
        // HDR, user shaders, other GPUs and other renderers keep float.
        assertEquals("auto", path(source = 1920 to 1080, sdr = false).fboFormat)
        assertEquals("auto", path(source = 1920 to 1080, shaders = listOf("fsrcnnx")).fboFormat)
        assertEquals("auto", path(source = 1920 to 1080, mali = false).fboFormat)
        assertEquals("auto", path(source = 1920 to 1080, other = true).fboFormat)
        assertEquals("auto", path(source = 1920 to 1080, vo = "gpu-next").fboFormat)
        assertEquals("auto", path(source = 0 to 0).fboFormat)
        // Fixed point would clip a sharp chroma upscaler's overshoot or sharpening input earlier.
        assertEquals("auto", path(options = plain.copy(chromaScaler = "lanczos"), source = 1920 to 1080, zeroCopy = false).fboFormat)
        assertEquals("rgb10_a2", path(options = plain.copy(chromaScaler = "lanczos"), source = 1920 to 1080).fboFormat)
        assertEquals("auto", path(source = 1920 to 1080, sharpen = "0.2").fboFormat)
    }
}

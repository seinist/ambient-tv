package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AppPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class MpvLowEndRenderTargetTest {
    private val uhd = 3840 to 2160
    private fun target(
        key: String = AppPreferences.GPU_RENDER_AUTO,
        gpu: Boolean = true,
        panel: Boolean = false,
        plain: Boolean = true,
        source: Pair<Int, Int>? = uhd,
    ) = mpvRenderTargetMode(key, gpu, panel, plain, source)

    @Test fun plainFourKSourceOnLowEndFollowsTheSource() {
        assertEquals(VideoRenderTargetMode.VIDEO, target())
        assertEquals(VideoRenderTargetMode.VIDEO, target(source = 4096 to 2160))
    }

    @Test fun everythingElseKeepsTheExistingTarget() {
        // Below 4K, unknown size, heavy processing, no GPU output: unchanged.
        assertEquals(gpuRenderTargetMode(AppPreferences.GPU_RENDER_AUTO, true, false, followsVideoSize = true), target(source = 1920 to 1080))
        assertEquals(VideoRenderTargetMode.WINDOW, target(source = 2560 to 1440))
        assertEquals(VideoRenderTargetMode.WINDOW, target(source = null))
        assertEquals(VideoRenderTargetMode.WINDOW, target(plain = false))
        assertEquals(VideoRenderTargetMode.UI, target(gpu = false))
        // Panel (Vulkan Auto, chosen processing on capable devices) stays at the panel.
        assertEquals(VideoRenderTargetMode.DISPLAY, target(panel = true))
        // An explicit choice is never overridden.
        assertEquals(VideoRenderTargetMode.UI, target(key = AppPreferences.GPU_RENDER_UI))
        assertEquals(VideoRenderTargetMode.DISPLAY, target(key = AppPreferences.GPU_RENDER_PANEL, panel = true))
        assertEquals(VideoRenderTargetMode.VIDEO, target(key = AppPreferences.GPU_RENDER_VIDEO, plain = false))
    }
}

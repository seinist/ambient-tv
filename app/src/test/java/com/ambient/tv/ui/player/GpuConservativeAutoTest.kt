package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AppPreferences
import org.junit.Assert.*
import org.junit.Test

class GpuConservativeAutoTest {
    @Test fun affectedFirmwareConservativeAutoDoesNotOverrideExplicitPanel() {
        assertFalse(gpuRenderAtPanelResolution(AppPreferences.GPU_RENDER_AUTO, true, true, true,
            preferPanelInAuto = true, conservativeAuto = true))
        assertFalse(gpuRenderAtPanelResolution(AppPreferences.GPU_RENDER_AUTO, true, false, true,
            conservativeAuto = true))
        assertTrue(gpuRenderAtPanelResolution(AppPreferences.GPU_RENDER_PANEL, true, true, true,
            preferPanelInAuto = true, conservativeAuto = true))
        assertTrue(gpuRenderAtPanelResolution(AppPreferences.GPU_RENDER_AUTO, true, true, true,
            preferPanelInAuto = true))
        assertFalse(gpuRenderAtPanelResolution(AppPreferences.GPU_RENDER_PANEL, false, true, true,
            conservativeAuto = true))
    }
}

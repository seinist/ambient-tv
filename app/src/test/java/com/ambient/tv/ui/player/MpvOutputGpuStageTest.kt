package com.ambient.tv.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvOutputGpuStageTest {
    @Test
    fun directNeverHasGpuStage() {
        assertFalse(mpvOutputHasGpuStage("direct", true))
        assertFalse(mpvOutputHasGpuStage("direct", null))
    }

    @Test
    fun automaticFollowsRunningPlayer() {
        assertFalse(mpvOutputHasGpuStage("auto", false))
        assertTrue(mpvOutputHasGpuStage("auto", true))
        // Not reported yet: keep the GPU rows instead of hiding them on a guess.
        assertTrue(mpvOutputHasGpuStage("auto", null))
    }

    @Test
    fun explicitGpuOutputsAlwaysHaveGpuStage() {
        assertTrue(mpvOutputHasGpuStage("gpu", false))
        assertTrue(mpvOutputHasGpuStage("vulkan", null))
    }
}

package com.ambient.tv.ui.games

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameVulkanLleRspTest {
    @Test
    fun n64VulkanCoresFallBackOnlyOn32Bit() {
        assertTrue(gameVulkanNeedsLleRsp("mupen64plus_next_gles3", process64Bit = false))
        assertTrue(gameVulkanNeedsLleRsp("parallel_n64", process64Bit = false))
        assertFalse(gameVulkanNeedsLleRsp("mupen64plus_next_gles3", process64Bit = true))
        assertFalse(gameVulkanNeedsLleRsp("parallel_n64", process64Bit = true))
    }

    @Test
    fun otherVulkanCoresAreUnaffected() {
        assertFalse(gameVulkanNeedsLleRsp("mednafen_psx_hw", process64Bit = false))
        assertFalse(gameVulkanNeedsLleRsp("melondsds", process64Bit = false))
    }
}

package com.ambient.tv.diagnostics

import com.ambient.tv.ui.settings.decoderLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCapabilityProfileTest {
    private fun vk(major: Int, minor: Int) = (major shl 22) or (minor shl 12)

    private fun profile(vulkanApi: Int = vk(1, 1), glEs: Int = 32) = DeviceCapabilityProfile(
        fingerprint = "f", abis = listOf("armeabi-v7a"), abi64 = false, glEs = glEs, vulkanApi = vulkanApi,
        vulkanLevel = 0, decoders = listOf(DecoderCapability("vp9", true, true, true, true)),
        dolbyVisionDecoder = false, hdrTypes = emptyList(), maxRefreshHz = 60f,
    )

    @Test fun gamesNeedVulkanOnePointOne() {
        assertEquals(CapabilityLevel.UNSUPPORTED, profile(vulkanApi = 0).gameVulkan)
        assertEquals(CapabilityLevel.UNSUPPORTED, profile(vulkanApi = vk(1, 0)).gameVulkan)
        assertEquals(CapabilityLevel.SUPPORTED, profile(vulkanApi = vk(1, 1)).gameVulkan)
        assertEquals(CapabilityLevel.SUPPORTED, profile(vulkanApi = vk(1, 3)).gameVulkan)
        assertEquals(1, profile(vulkanApi = vk(1, 3)).vulkanMajor)
        assertEquals(3, profile(vulkanApi = vk(1, 3)).vulkanMinor)
    }

    @Test fun glesLevels() {
        assertEquals(CapabilityLevel.SUPPORTED, profile(glEs = 32).gameGles)
        assertEquals(CapabilityLevel.LIMITED, profile(glEs = 30).gameGles)
        assertEquals(CapabilityLevel.UNSUPPORTED, profile(glEs = 20).gameGles)
    }

    @Test fun decoderLevels() {
        assertEquals(CapabilityLevel.UNSUPPORTED, decoderLevel(DecoderCapability("av1", false, false, false, false)))
        assertEquals(CapabilityLevel.LIMITED, decoderLevel(DecoderCapability("hevc", true, true, false, true)))
        assertEquals(CapabilityLevel.SUPPORTED, decoderLevel(DecoderCapability("hevc", true, true, true, true)))
        assertEquals(CapabilityLevel.SUPPORTED, decoderLevel(DecoderCapability("h264", true, false, false, false)))
    }

    @Test fun logLineNamesTheFacts() {
        val line = profile(vulkanApi = vk(1, 1), glEs = 32).logLine()
        assertTrue(line, line.contains("gles=3.2"))
        assertTrue(line, line.contains("vulkan=1.1"))
        assertTrue(line, line.contains("vp9=hw+4k+4k60+10bit"))
        assertTrue(line, line.contains("abi=armeabi-v7a"))
    }
}

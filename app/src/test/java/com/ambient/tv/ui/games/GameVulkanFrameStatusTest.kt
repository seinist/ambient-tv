package com.ambient.tv.ui.games

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameVulkanFrameStatusTest {
    @Test fun noNativeBufferNeverClaimsActiveVulkanOrHdrPrecision() {
        val beforeStart = GameVulkanFrameStatus()
        assertFalse(beforeStart.active)
        assertFalse(beforeStart.fp16)
        assertFalse(beforeStart.rgba8Fallback)
        assertEquals("Vulkan → GLES · pending", beforeStart.badge(requestedVulkan = true))
        assertEquals("OpenGL ES", beforeStart.badge(requestedVulkan = false))
    }

    @Test fun actualFramePrecisionOverridesRequestedPrecision() {
        val rgba8 = GameVulkanFrameStatus(1)
        val fp16 = GameVulkanFrameStatus(1 or 2 or 4)
        val fallback = GameVulkanFrameStatus(1 or 4 or 8)
        assertTrue(rgba8.active)
        assertFalse(rgba8.fp16)
        assertEquals("Vulkan → GLES · RGBA8", rgba8.badge(requestedVulkan = true))
        assertTrue(fp16.fp16)
        assertTrue(fp16.fp16Requested)
        assertFalse(fp16.rgba8Fallback)
        assertEquals("Vulkan → GLES · FP16", fp16.badge(requestedVulkan = true))
        assertFalse(fallback.fp16)
        assertTrue(fallback.fp16Requested)
        assertTrue(fallback.rgba8Fallback)
        assertEquals("Vulkan → GLES · RGBA8 fallback", fallback.badge(requestedVulkan = true))
        assertEquals("OpenGL ES", fp16.badge(requestedVulkan = false))
    }

    @Test fun nativeSourceWithoutBridgeIsNotReportedAsAnAllocatedGlesBuffer() {
        val deferred = GameVulkanFrameStatus(1 or 2 or 4 or 16 or 64 or 128 or 256)
        assertTrue(deferred.active)
        assertTrue(deferred.primaryBridgeDeferred)
        assertFalse(deferred.hasAllocatedBridge)
        assertEquals(0, deferred.bridgeCopies)
        assertEquals("Vulkan · FP16 · zero-copy", deferred.badge(requestedVulkan = true))
        assertFalse(GameVulkanFrameStatus(1 or 256).primaryBridgeDeferred)
        assertTrue(GameVulkanFrameStatus(1 or 16).hasAllocatedBridge)
    }

    @Test fun bridgeCopyCountRequiresAnAcceptedSubmission() {
        assertEquals(null, GameVulkanFrameStatus(1).bridgeCopies)
        assertEquals(null, GameVulkanFrameStatus(16 or 32).bridgeCopies)
        assertEquals(null, GameVulkanFrameStatus(1 or 32).bridgeCopies)
        assertEquals(2, GameVulkanFrameStatus(1 or 16).bridgeCopies)
        assertEquals(0, GameVulkanFrameStatus(1 or 16 or 64 or 128).bridgeCopies)
        assertEquals(null, GameVulkanFrameStatus(1 or 128).bridgeCopies)
        assertEquals(1, GameVulkanFrameStatus(1 or 16 or 32).bridgeCopies)
        assertEquals(1, GameVulkanFrameStatus(1 or 2 or 4 or 16 or 32).bridgeCopies)
    }

    @Test fun nativeSourceCopyRequiresAcceptedBridgeSubmission() {
        assertFalse(GameVulkanFrameStatus(64).directNativeSource)
        assertFalse(GameVulkanFrameStatus(1 or 64).directNativeSource)
        assertFalse(GameVulkanFrameStatus(1 or 16).directNativeSource)
        assertTrue(GameVulkanFrameStatus(1 or 16 or 64).directNativeSource)
    }

    @Test fun unknownFutureBitsCannotTurnOnAFeatureWithoutItsBaseBit() {
        val unknown = GameVulkanFrameStatus(2 or 4 or 8 or 0x100)
        assertFalse(unknown.active)
        assertFalse(unknown.fp16)
        assertFalse(unknown.rgba8Fallback)
    }

    @Test fun videoStatusLogLineSaysWhenTheCoreHasNotDeliveredAFrame() {
        assertEquals("Game Vulkan video core=mupen transport=Vulkan → GLES · pending bits=0 core_frame=none",
            gameVulkanVideoStatusLogLine("mupen", GameVulkanFrameStatus(0), GameVulkanCoreSourceFormat(0)))
        assertEquals("Game Vulkan video core=mupen transport=Vulkan → GLES · RGBA8 bits=49 core_frame=R8G8B8A8 UNORM · 8-bit",
            gameVulkanVideoStatusLogLine("mupen", GameVulkanFrameStatus(1 or 16 or 32), GameVulkanCoreSourceFormat(37)))
    }
}

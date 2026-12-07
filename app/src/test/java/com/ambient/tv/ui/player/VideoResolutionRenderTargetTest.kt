package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.display.PictureTestPattern
import com.ambient.tv.ui.player.backend.parseVideoSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

/** Render resolution "Video": the GPU works at the source size and the display scales up. */
class VideoResolutionRenderTargetTest {
    @Test fun bufferFollowsTheSourceButNeverExceedsThePanel() {
        // 1080p on a 4K panel: a quarter of the pixels.
        assertEquals(1920 to 1080, sourceVideoRenderSize(3840, 2160, 1920, 1080))
        // Scope picture: the rectangle is already letterboxed, its shape stays.
        assertEquals(1920 to 800, sourceVideoRenderSize(3840, 1600, 1920, 800))
        // 4K and larger sources stay at the panel size.
        assertEquals(3840 to 2160, sourceVideoRenderSize(3840, 2160, 3840, 2160))
        assertEquals(3840 to 2160, sourceVideoRenderSize(3840, 2160, 7680, 4320))
        // A small picture-in-picture rectangle is not enlarged to the source size.
        assertEquals(640 to 360, sourceVideoRenderSize(640, 360, 1920, 1080))
        // SD keeps the rectangle's shape (anamorphic sources) and even dimensions.
        val sd = sourceVideoRenderSize(2880, 2160, 720, 576)!!
        assertEquals(0, sd.first % 2); assertEquals(0, sd.second % 2)
        assertEquals(768 to 576, sd)
        assertNull(sourceVideoRenderSize(0, 2160, 1920, 1080))
        assertEquals(3840 to 2160, sourceVideoRenderSize(3840, 2160, 0, 0))
    }

    @Test fun videoTargetIsOnlyForGpuOutputAndNeverCountsAsPanel() {
        val video = AppPreferences.GPU_RENDER_VIDEO
        assertTrue(video in AppPreferences.GPU_RENDER_RESOLUTIONS)
        assertEquals(VideoRenderTargetMode.VIDEO, gpuRenderTargetMode(video, gpuOutput = true, atDisplayResolution = false, followsVideoSize = true))
        assertEquals(VideoRenderTargetMode.VIDEO, gpuRenderTargetMode(video, gpuOutput = true, atDisplayResolution = true, followsVideoSize = true))
        // VLC and Media3 do not report a source size: they stay at the window size, never 4K.
        assertEquals(VideoRenderTargetMode.WINDOW, gpuRenderTargetMode(video, gpuOutput = true, atDisplayResolution = false))
        // Direct MediaCodec output keeps its native plane.
        assertEquals(VideoRenderTargetMode.UI, gpuRenderTargetMode(video, gpuOutput = false, atDisplayResolution = false, followsVideoSize = true))
        assertFalse(gpuRenderAtPanelResolution(video, gpuOutput = true, lowEndDevice = false, userImageProcessing = true, preferPanelInAuto = true))
        assertTrue(VideoRenderTargetMode.VIDEO.fixesBuffer(uiScaled = false))
        assertEquals("Video 1920×1080", gpuRenderResolutionLabel(true, false, 1920, 1080, videoResolution = true))
    }

    @Test fun transientDecoderSizesDoNotResizeTheBuffer() {
        val filter = com.ambient.tv.ui.player.backend.StableVideoSize()
        assertEquals(null, filter.offer(null))
        assertEquals(1920 to 1080, filter.offer(1920 to 1080))
        assertEquals(1920 to 1080, filter.offer(1280 to 720))
        assertEquals(1920 to 1080, filter.offer(null))
        assertEquals(1920 to 1080, filter.offer(1920 to 1080))
        assertEquals(1920 to 1080, filter.offer(1280 to 720))
        assertEquals(1920 to 1080, filter.offer(1280 to 720))
        assertEquals(1280 to 720, filter.offer(1280 to 720))
    }

    @Test fun engineVideoSizeParses() {
        assertEquals(1920 to 1080, parseVideoSize("1920×1080"))
        assertNull(parseVideoSize(null))
        assertNull(parseVideoSize("1920x1080"))
        assertNull(parseVideoSize("0×1080"))
        assertNull(parseVideoSize("a×b"))
    }

    @Test fun testPictureWritesEveryRowWithinTheBuffer() {
        val pattern = PictureTestPattern(64, 48)
        // Row stride wider than the picture, as real buffers have.
        val luma = ByteBuffer.allocate(80 * 48)
        pattern.writeLuma(luma, 80, 48, shift = 5)
        assertEquals(235, luma.get(0).toInt() and 0xFF)            // bars: bright at this phase
        assertTrue((luma.get(80 * 20).toInt() and 0xFF) in setOf(40, 220)) // one-pixel detail
        assertEquals(0, luma.get(64).toInt())                      // padding stays untouched
        // The scroll wraps without reading past a row.
        pattern.writeLuma(luma, 80, 48, shift = pattern.period - 1)
        val rgba = ByteBuffer.allocate(64 * 4 * 48)
        pattern.writeRgba(rgba, 64 * 4, 48, shift = 0)
        assertEquals(0xFF, rgba.get(3).toInt() and 0xFF)
        assertEquals(255, rgba.get(0).toInt() and 0xFF)            // 235 video white is full white in RGB
        // A short buffer (fewer rows than announced) must not overflow.
        pattern.writeLuma(ByteBuffer.allocate(80 * 10), 80, 48, shift = 0)
        val chroma = ByteBuffer.allocate(5000)
        pattern.writeNeutralChroma(chroma)
        assertEquals(128, chroma.get(0).toInt() and 0xFF)
        assertEquals(128, chroma.get(4999).toInt() and 0xFF)
    }
}

package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvVideoSyncTest {
    @Test fun mpvSmoothingIsItsOwnModeAndStandsInForSvp() {
        fun wanted(smoothing: Boolean = true, svp: Boolean = false, needed: Boolean = true, interpolating: Boolean = false,
                   below: Boolean = true, gpu: Boolean = true, encoded: Boolean = false, live: Boolean = false, fullRate: Boolean = true) =
            mpvSmoothingWanted(smoothing, svp, needed, interpolating, below, gpu, encoded, live, fullRate)
        // Without SVP: whenever the source is slower than the display.
        assertTrue(wanted())
        assertFalse("off by default", wanted(smoothing = false))
        assertFalse("source already at display rate", wanted(below = false))
        assertFalse("direct surface", wanted(gpu = false))
        assertFalse("bitstream cannot be re-timed", wanted(encoded = true))
        assertFalse("live stream", wanted(live = true))
        // With SVP: only while SVP is needed but does not interpolate, at the display-rate target.
        assertTrue(wanted(svp = true))
        assertFalse("SVP interpolates", wanted(svp = true, interpolating = true))
        assertFalse("SVP not needed for this source", wanted(svp = true, needed = false))
        assertFalse("lower SVP target: the TV smooths the rest", wanted(svp = true, fullRate = false))
        // The former SVP sub-option becomes the separate mode.
        val migrated = com.ambient.tv.data.local.MpvImageOptions(svp = com.ambient.tv.data.local.SvpOptions(blend = true)).normalized()
        assertTrue(migrated.smoothing)
        assertFalse(migrated.svp.blend)
        assertFalse(com.ambient.tv.data.local.MpvImageOptions().normalized().smoothing)
        assertEquals("oversample", com.ambient.tv.data.local.MpvImageOptions().normalized().smoothingFilter)
        assertEquals("mitchell", com.ambient.tv.data.local.MpvImageOptions(smoothingFilter = "mitchell").normalized().smoothingFilter)
        assertEquals("oversample", com.ambient.tv.data.local.MpvImageOptions(smoothingFilter = "gaussian").normalized().smoothingFilter)
        // The smoothing needs display-resample timing even without "sync to display" and with SVP in the chain.
        assertEquals("display-resample", mpvVideoSync(syncToDisplay = false, gpuOutput = true, encodedAudio = false, svpActive = true, blend = true))
        assertEquals("audio", mpvVideoSync(syncToDisplay = false, gpuOutput = true, encodedAudio = true, svpActive = false, blend = true))
        assertEquals("audio", mpvVideoSync(syncToDisplay = true, gpuOutput = true, encodedAudio = false, svpActive = false, liveStream = true, blend = true))
    }

    @Test fun displayResampleOnlyOnGpuWithPcmAndWithoutSvp() {
        assertEquals("display-resample", mpvVideoSync(syncToDisplay = true, gpuOutput = true, encodedAudio = false, svpActive = false))
        assertEquals("audio", mpvVideoSync(syncToDisplay = false, gpuOutput = true, encodedAudio = false, svpActive = false))
        assertEquals("direct surface has no mpv vsync timing", "audio",
            mpvVideoSync(syncToDisplay = true, gpuOutput = false, encodedAudio = false, svpActive = false))
        assertEquals("bitstream cannot be resampled", "audio",
            mpvVideoSync(syncToDisplay = true, gpuOutput = true, encodedAudio = true, svpActive = false))
        assertEquals("SVP re-times frames itself", "audio",
            mpvVideoSync(syncToDisplay = true, gpuOutput = true, encodedAudio = false, svpActive = true))
    }

    @Test fun liveStreamsNeverResampleTheirClockToTheDisplay() {
        assertEquals("audio", mpvVideoSync(
            syncToDisplay = true, gpuOutput = true, encodedAudio = false,
            svpActive = false, liveStream = true,
        ))
        assertEquals("audio", mpvVideoSync(
            syncToDisplay = true, gpuOutput = false, encodedAudio = false,
            svpActive = false, liveStream = true,
        ))
        assertEquals("display-resample", mpvVideoSync(
            syncToDisplay = true, gpuOutput = true, encodedAudio = false,
            svpActive = false, liveStream = false,
        ))
    }
}

class MpvSmoothingTargetTest {
    private val on = com.ambient.tv.data.local.MpvImageOptions(smoothing = true)

    @org.junit.Test fun displayTargetKeepsTheDisplayRate() {
        org.junit.Assert.assertTrue(mpvSmoothingKeepsDisplayRate(on, liveStream = false, audioOnly = false))
        org.junit.Assert.assertFalse(mpvSmoothingKeepsDisplayRate(on.copy(smoothing = false), false, false))
        org.junit.Assert.assertFalse(mpvSmoothingKeepsDisplayRate(on, liveStream = true, audioOnly = false))
        org.junit.Assert.assertEquals(1f, mpvSmoothingDisplayRateMultiplier(on, false, false))
    }

    @org.junit.Test fun doubleTargetAsksForTwiceTheSourceRate() {
        val double = on.copy(smoothingTarget = "double")
        org.junit.Assert.assertFalse(mpvSmoothingKeepsDisplayRate(double, false, false))
        org.junit.Assert.assertEquals(2f, mpvSmoothingDisplayRateMultiplier(double, false, false))
        org.junit.Assert.assertEquals(1f, mpvSmoothingDisplayRateMultiplier(double.copy(smoothing = false), false, false))
    }

    @org.junit.Test fun thresholdAndNormalization() {
        org.junit.Assert.assertEquals("0.01", mpvSmoothingThreshold(on))
        org.junit.Assert.assertEquals("-1", mpvSmoothingThreshold(on.copy(smoothingAlways = true)))
        val odd = on.copy(smoothingFilter = "gaussian", smoothingTarget = "triple").normalized()
        org.junit.Assert.assertEquals("oversample", odd.smoothingFilter)
        org.junit.Assert.assertEquals("display", odd.smoothingTarget)
        org.junit.Assert.assertEquals("catmull_rom", on.copy(smoothingFilter = "catmull_rom").normalized().smoothingFilter)
        org.junit.Assert.assertEquals("sphinx", on.copy(smoothingFilter = "sphinx").normalized().smoothingFilter)
    }

    @org.junit.Test fun vulkanDecoderPoolMakesRoomForSmoothing() {
        // mpv's automatic value with interpolation on: radius 1 -> 10, radius 2 -> 14.
        org.junit.Assert.assertEquals(10, mpvSmoothingExtraFrames("vulkan,mediacodec-copy", true, on))
        org.junit.Assert.assertEquals(14, mpvSmoothingExtraFrames("vulkan", true, on.copy(smoothingFilter = "mitchell")))
        org.junit.Assert.assertEquals(14, mpvSmoothingExtraFrames("vulkan", true, on.copy(smoothingFilter = "sphinx")))
        // MediaCodec keeps no pool; OpenGL and smoothing off keep mpv's automatic value.
        org.junit.Assert.assertNull(mpvSmoothingExtraFrames("mediacodec,mediacodec-copy", true, on))
        org.junit.Assert.assertNull(mpvSmoothingExtraFrames("vulkan-copy,mediacodec-copy", true, on))
        org.junit.Assert.assertNull(mpvSmoothingExtraFrames("vulkan", false, on))
        org.junit.Assert.assertNull(mpvSmoothingExtraFrames("vulkan", true, on.copy(smoothing = false)))
    }

    @org.junit.Test fun sphinxRunsNarrowedOthersKeepTheirBlur() {
        org.junit.Assert.assertEquals("0.65", mpvSmoothingBlur("sphinx"))
        // 0 = the filter's own default: switching away from Sphinx must not keep it narrowed.
        listOf("oversample", "linear", "mitchell", "catmull_rom").forEach {
            org.junit.Assert.assertEquals("0", mpvSmoothingBlur(it))
        }
    }

    @org.junit.Test fun smoothingNeedsTheGpuOutput() {
        org.junit.Assert.assertTrue(mpvNeedsGpuProcessing(com.ambient.tv.data.local.MpvImageOptions(scaler = "bilinear",
            chromaScaler = "bilinear", downscaler = "bilinear", smoothing = true)))
    }
}

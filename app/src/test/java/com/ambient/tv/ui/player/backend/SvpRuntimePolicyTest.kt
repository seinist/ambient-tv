package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.SvpOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SvpRuntimePolicyTest {
    @Test fun onlyTheEngineComputeBypassIsAnOverload() {
        assertTrue(mpvSvpNativeOverloaded(SvpNativeReason.BYPASS_OVERLOAD, 0L, 0.0))
        // Old adapters reported 3 for format/timing passthrough and engine errors: never "too slow".
        for (reason in listOf(0, SvpNativeReason.BYPASS_GATE, 3, 4)) assertFalse("$reason", mpvSvpNativeOverloaded(reason, 0L, 0.0))
        assertTrue(mpvSvpNativeOverloaded(0, 2_000_000L, 2.0))
        assertFalse(mpvSvpNativeOverloaded(0, 1_000_000L, 2.0))
        assertTrue(mpvRenderOverloaded(0, 60.0, 2.0, svpBypassReason = 1))
        assertFalse(mpvRenderOverloaded(0, 60.0, 2.0, svpBypassReason = 3))
    }

    @Test fun adapterSignalsMapToHonestReasons() {
        assertNull(svpRuntimeReason(0, 0))
        assertEquals(SvpInactiveReason.OVERLOAD, svpRuntimeReason(1, 0))
        assertEquals(SvpInactiveReason.FORMAT, svpRuntimeReason(0, SvpNativeReason.PASSTHROUGH_FORMAT))
        assertEquals(SvpInactiveReason.TIMING, svpRuntimeReason(0, SvpNativeReason.PASSTHROUGH_TIMING))
        assertEquals(SvpInactiveReason.PASSTHROUGH, svpRuntimeReason(0, SvpNativeReason.PASSTHROUGH_UNAVAILABLE))
        assertEquals(SvpInactiveReason.PASSTHROUGH, svpRuntimeReason(0, SvpNativeReason.PASSTHROUGH_ERROR))
        assertEquals(SvpInactiveReason.STARTING, svpRuntimeReason(0, SvpNativeReason.PASSTHROUGH_STARTING))
        assertEquals(SvpInactiveReason.PASSTHROUGH, svpRuntimeReason(3, 0))
        assertEquals(SvpInactiveReason.PERFORMANCE_MODE, svpRuntimeReason(SvpNativeReason.BYPASS_GATE, 0))
    }

    @Test fun displayMatchingIsOnlyHeldForAnSvpThatRunsOrCanStillRun() {
        fun intended(modeOn: Boolean = true, overloaded: Boolean = false, hdr: Boolean = false, decided: Boolean = true,
                     inChain: Boolean = true, runtime: SvpInactiveReason? = null) =
            mpvSvpInterpolationIntended(modeOn, overloaded, hdr, decided, inChain, runtime)
        assertTrue(intended())
        assertTrue(intended(decided = false, inChain = false)) // Before the decision, keep the display rate.
        assertFalse(intended(modeOn = false))
        assertFalse(intended(hdr = true, decided = false))   // HDR 24p may switch to 24 Hz.
        assertFalse(intended(overloaded = true))
        assertFalse(intended(inChain = false))                // Not attached for this file.
        assertFalse(intended(runtime = SvpInactiveReason.FORMAT))
        assertFalse(intended(runtime = SvpInactiveReason.OVERLOAD))
        assertTrue(intended(runtime = SvpInactiveReason.STARTING))
        assertTrue(intended(runtime = SvpInactiveReason.TIMING)) // Transient gap: no mode switch.
    }

    @Test fun decisionExplainsEverySkip() {
        val all = SvpOptions(filmOnly = false)
        assertEquals(SvpDecision.Run(24.0, 60.0), svpDecision(24.0, 60.0))
        assertEquals(SvpDecision.Skip(SvpInactiveReason.SOURCE_RATE_UNKNOWN), svpDecision(null, 60.0))
        assertEquals(SvpDecision.Skip(SvpInactiveReason.SOURCE_RATE_LIMIT), svpDecision(50.0, 100.0))
        assertEquals(SvpDecision.Run(50.0, 100.0), svpDecision(50.0, 100.0, all))
        assertEquals(SvpDecision.Skip(SvpInactiveReason.NOT_NEEDED), svpDecision(30.0, 30.0))
        assertEquals(SvpDecision.Skip(SvpInactiveReason.DISPLAY_RATE_UNKNOWN), svpDecision(24.0, null))
        assertEquals(SvpDecision.Skip(SvpInactiveReason.RESOLUTION), svpDecision(24.0, 60.0, width = 3840, height = 2160))
        assertEquals(SvpDecision.Run(24.0, 60.0), svpDecision(24.0, 60.0, SvpOptions(maxHeight = 2160), 3840, 2160))
        assertEquals(SvpDecision.Skip(SvpInactiveReason.SOURCE_RATE_UNKNOWN), svpDecision(10.0, 60.0))
    }

    @Test fun resolutionLimitAllowsCodecPaddingAndWideFormats() {
        val hd = SvpOptions()
        assertTrue(svpWithinResolution(1920, 1088, hd))
        assertTrue(svpWithinResolution(1920, 800, hd))
        assertTrue(svpWithinResolution(null, null, hd))
        assertFalse(svpWithinResolution(2560, 1080, hd))
        assertFalse(svpWithinResolution(1920, 1080, SvpOptions(maxHeight = 720)))
        assertTrue(svpWithinResolution(1280, 720, SvpOptions(maxHeight = 720)))
        assertNull(mpvSvpFilter("balanced", 24.0, 60.0, hd, 3840, 2160))
    }

    @Test fun atMostThirtyShowsEveryPictureTwiceAtSixtyHertz() {
        val cap = SvpOptions(rateDivisor = 4)
        assertEquals(4, cap.normalized().rateDivisor)
        assertEquals(1, SvpOptions(rateDivisor = 5).normalized().rateDivisor)
        assertEquals(30.0, svpOutputFps(60.0, cap)!!, 1e-9)
        assertEquals(25.0, svpOutputFps(50.0, cap)!!, 1e-9)
        assertEquals(30.0, svpOutputFps(120.0, cap)!!, 1e-9)
        assertEquals(24.0, svpOutputFps(24.0, cap)!!, 1e-9)
        assertEquals(60000.0 / 1001 / 2, svpOutputFps(60000.0 / 1001, cap)!!, 1e-9)
        // A 30 fps source on 60 Hz needs nothing; 24 fps film is raised to 30.
        assertNull(mpvSvpFilter("light", 30.0, 60.0, SvpOptions(rateDivisor = 4, filmOnly = false)))
        assertTrue(mpvSvpFilter("light", 24.0, 60.0, cap)!!.contains(":fps=30.0"))
    }

    @Test fun atMostSixtyKeepsAnIntegerDisplayCadence() {
        val cap = SvpOptions(rateDivisor = 3)
        assertEquals(60.0, svpOutputFps(120.0, cap)!!, 1e-9)
        assertEquals(50.0, svpOutputFps(100.0, cap)!!, 1e-9)
        assertEquals(60.0, svpOutputFps(60.0, cap)!!, 1e-9)
        assertEquals(50.0, svpOutputFps(50.0, cap)!!, 1e-9)
        assertEquals(60000.0 / 1001, svpOutputFps(120000.0 / 1001, cap)!!, 1e-9)
        assertEquals(30.0, svpOutputFps(60.0, SvpOptions(rateDivisor = 2))!!, 1e-9)
        assertNull(svpOutputFps(144.0, cap))
    }

    @Test fun vlcHonoursKnownLimitsButKeepsUnknownSources() {
        val o = SvpOptions()
        assertTrue(vlcSvpApplies(null, 60.0, o, null, null))
        assertFalse(vlcSvpApplies(50.0, 100.0, o, null, null))
        assertTrue(vlcSvpApplies(50.0, 100.0, o.copy(filmOnly = false), null, null))
        assertFalse(vlcSvpApplies(24.0, 60.0, o, 3840, 2160))
        assertFalse(vlcSvpApplies(60.0, 60.0, o, 1920, 1080))
    }

    @Test fun residentTransportIsExplicitAndRejectsCpuAndOversizeSources() {
        val resident = SvpOptions(hardwareResident = true)
        assertFalse(svpResidentRequested(SvpOptions()))
        assertTrue(svpResidentRequested(resident, 1920, 1080))
        assertFalse(svpResidentRequested(resident, 3840, 2160))
        assertFalse(svpResidentRequested(resident.copy(backend = 1)))
        assertTrue(svpProbeOptions(resident).hardwareResident)
        val standard = mpvSvpFilter("light", 24.0, 60.0, resident)!!
        assertFalse(standard.contains("hwresident"))
        assertTrue(mpvSvpFilter("light", 24.0, 60.0, resident, 1920, 1080, hardwareResident = true)!!.endsWith(":hwresident=1"))
        // Parallel computing: an extra adapter option after the start level.
        assertTrue(mpvSvpFilter("light", 24.0, 60.0, resident, seamless = 3, parallel = true)!!.endsWith(":seamless=3:parallel=1"))
        assertFalse(":parallel=" in mpvSvpFilter("light", 24.0, 60.0, resident)!!)
        // GPU motion search: replaces the parallel CPU search.
        assertTrue(mpvSvpFilter("light", 24.0, 60.0, resident, seamless = 3, parallel = true, gpuMotion = true)!!
            .endsWith(":seamless=3:gpumotion=1"))
        assertTrue(svpProbeOptions(SvpOptions(gpuMotion = true, blend = true)).let { it.gpuMotion && it.blend })
        assertTrue(mpvSvpFilter("light", 24.0, 60.0, resident, parallel = true, codecVectors = true)!!
            .endsWith(":parallel=1:codecmv=1"))
        // Codec vectors: software H.264 up to 1080p (never above), only with SVP on, the native
        // option present and the host (not the hardware-resident) path.
        val codec = SvpOptions(codecVectors = true, maxHeight = 2160)
        assertEquals("flags2=+export_mvs,h264_sw_max_height=1080", mpvCodecVectorDecoderOptions("balanced", codec, true, false))
        assertEquals("flags2=+export_mvs,h264_sw_max_height=720",
            mpvCodecVectorDecoderOptions("balanced", codec.copy(maxHeight = 720), true, false))
        assertEquals("", mpvCodecVectorDecoderOptions("off", codec, true, false))
        // The GPU motion search replaces the CPU search the vectors seed: no software decoding then.
        assertEquals("", mpvCodecVectorDecoderOptions("balanced", codec.copy(gpuMotion = true), true, false, gpuMotionSupported = true))
        assertEquals("flags2=+export_mvs,h264_sw_max_height=1080",
            mpvCodecVectorDecoderOptions("balanced", codec.copy(gpuMotion = true), true, false, gpuMotionSupported = false))
        assertEquals("", mpvCodecVectorDecoderOptions("balanced", codec, false, false))
        assertEquals("", mpvCodecVectorDecoderOptions("balanced", codec, true, true))
        assertEquals("", mpvCodecVectorDecoderOptions("balanced", SvpOptions(), true, false))
        assertFalse(mpvSvpFilter("light", 24.0, 60.0, resident.copy(backend = 1), hardwareResident = true)!!.contains("hwresident"))
    }

    @Test fun mpvResidentStartupAndVlcSurfaceOptionsRetainSafeFallbacks() {
        val tuning = SvpOptions(hardwareResident = true)
        val options = com.ambient.tv.data.local.MpvImageOptions(svpMode = "light", svp = tuning)
        val base = MpvAccelerationPlan("vulkan", "mediacodec")
        val plan = base.withSvpResident(options, supported = true, hdr = false)
        assertTrue(plan.svpResident)
        assertEquals("mediacodec,mediacodec-copy", plan.hwdec)
        assertEquals("mediacodec-copy", plan.hwdecForProcessing(true, false))
        assertFalse(base.withSvpResident(options, supported = false, hdr = false).svpResident)
        assertFalse(base.withSvpResident(options, supported = true, hdr = true).svpResident)
        assertFalse(base.withSvpResident(options.copy(denoise = "light"), true, false).svpResident)
        // SVP's resident output is RGB: luma shaders follow through their RGB twins, no CPU copy.
        val shaded = base.withSvpResident(options.copy(scaler = "nnedi3_nns32", sharpening = "cas"), true, false)
        assertTrue(shaded.svpResident)
        assertEquals("mediacodec,mediacodec-copy", shaded.hwdecForProcessing(true, false, cpuFrames = false))
        assertFalse(base.copy(output = "gpu").withSvpResident(options, true, false).svpResident)
        val vlc = com.ambient.tv.data.local.VlcImageOptions(svpMode = "balanced", svp = tuning)
        val direct = vlcImageMediaOptions(vlc, 60.0, hardwareResident = true)
        assertTrue(":mediacodec-dr" in direct)
        assertTrue(":mediacodec-svp-vulkan" in direct)
        assertTrue(direct.any { it.contains("hwresident=1") })
        assertFalse(":no-mediacodec-dr" in direct)
        val standard = vlcImageMediaOptions(vlc, 60.0)
        assertTrue(":no-mediacodec-dr" in standard)
        assertFalse(standard.any { it.contains("hwresident") || it.contains("svp-vulkan") })
        assertTrue(":no-mediacodec-dr" in vlcImageMediaOptions(vlc.copy(softwareProcessing = true), 60.0, true))
    }

    @Test fun probeKeepsOutputLimitsAndDevice() {
        val tuning = SvpOptions(rateDivisor = 3, algorithm = 23, block = 8, maxHeight = 720, filmOnly = false, backend = 2, threads = 3)
        assertEquals(SvpOptions(rateDivisor = 3, maxHeight = 720, filmOnly = false, backend = 2, threads = 3), svpProbeOptions(tuning))
    }

    @Test fun svpChosenAfterSourceRateMatchingKeepsTheDesktopRate() {
        // Decided and not in the chain only because the display already runs at 24 Hz.
        assertTrue(mpvSvpInterpolationIntended(modeOn = true, overloaded = false, hdr = false, decided = true,
            inChain = false, runtimeReason = null, waitingForDisplayRate = true))
        assertFalse(mpvSvpInterpolationIntended(modeOn = true, overloaded = false, hdr = false, decided = true,
            inChain = false, runtimeReason = null, waitingForDisplayRate = false))
        // Overload and HDR still release the display.
        assertFalse(mpvSvpInterpolationIntended(modeOn = true, overloaded = true, hdr = false, decided = true,
            inChain = false, runtimeReason = null, waitingForDisplayRate = true))
        assertEquals(SvpDecision.Skip(SvpInactiveReason.NOT_NEEDED), svpDecision(24.0, 24.0))
    }
}

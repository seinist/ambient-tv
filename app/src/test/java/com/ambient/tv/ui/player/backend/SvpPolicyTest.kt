package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.data.local.VlcImageOptions
import org.junit.Assert.*
import org.junit.Test

class SvpPolicyTest {
    @Test fun hdrResidentRoutingRequiresCompatibleRendererAndDecoder() {
        for (hdr in listOf(com.ambient.tv.ui.player.HdrStandard.HDR10, com.ambient.tv.ui.player.HdrStandard.HLG)) {
            assertTrue(svpStaticHdrResident(hdr))
            assertTrue(svpMpvHdrResident(hdr, "mediacodec"))
            assertTrue(svpMpvHdrResident(hdr, "vulkan"))
        }
        for (hdr in listOf(com.ambient.tv.ui.player.HdrStandard.HDR10_PLUS, com.ambient.tv.ui.player.HdrStandard.DOLBY_VISION)) {
            assertFalse(svpStaticHdrResident(hdr))
            assertFalse(svpMpvHdrResident(hdr, "mediacodec"))
            assertTrue(svpMpvHdrResident(hdr, "vulkan"))
        }
        assertFalse(svpMpvHdrResident(null, "vulkan"))
    }

    @Test fun qualityProbeVerdictSurvivesOnlyEditsTheProbeDoesNotSee() {
        val svp = com.ambient.tv.data.local.SvpOptions()
        val quality = MpvImageOptions(svpMode = "quality", svp = svp)
        // Detail values are dropped by svpProbeOptions: the probe filter would be identical.
        for (edited in listOf(svp.copy(artifacts = 3), svp.copy(scene = 1), svp.copy(algorithm = 13),
            svp.copy(block = 8), svp.copy(overlap = 3), svp.copy(pel = 2), svp.copy(search = 3))) {
            assertEquals(svpProbeOptions(svp), svpProbeOptions(edited))
            assertTrue(mpvSvpQualityProbeStillValid(quality, quality.copy(svp = edited)))
        }
        // Everything the probe runs with needs a new probe.
        for (edited in listOf(svp.copy(rateDivisor = 2), svp.copy(backend = 1), svp.copy(threads = 2),
            svp.copy(maxHeight = 2160), svp.copy(filmOnly = false), svp.copy(hardwareResident = true),
            svp.copy(hdrTwoPass = true))) {
            assertFalse(mpvSvpQualityProbeStillValid(quality, quality.copy(svp = edited)))
        }
        assertFalse(mpvSvpQualityProbeStillValid(quality, quality.copy(frameTransport = "copy")))
        // A mode change always probes again, in both directions.
        assertFalse(mpvSvpQualityProbeStillValid(quality.copy(svpMode = "light"), quality))
        assertFalse(mpvSvpQualityProbeStillValid(quality, quality.copy(svpMode = "balanced")))
        assertFalse(mpvSvpQualityProbeStillValid(quality.copy(svpMode = "off"), quality.copy(svpMode = "off")))
    }

    @Test fun adaptiveIsExplicitAndReachesBothNativePlayers() {
        assertEquals("light", MpvImageOptions(svpMode = "auto").normalized().svpMode)
        assertEquals("adaptive", MpvImageOptions(svpMode = "adaptive").normalized().svpMode)
        assertEquals("adaptive", VlcImageOptions(svpMode = "adaptive").normalized().svpMode)
        assertEquals("off", effectiveMpvImageOptions(MpvImageOptions(svpMode = "adaptive"), true, true).svpMode)
        assertTrue(mpvSvpFilter("adaptive", 24.0, 60.0)!!.contains("preset=4"))
        assertTrue(vlcImageMediaOptions(VlcImageOptions(svpMode = "adaptive"), 60.0).joinToString().contains("preset=4"))
    }

    @Test fun changedDisplayTargetRestartsActiveSvpOnly() {
        assertTrue(svpTargetChanged("light", 24.0, 60.0))
        assertTrue(svpTargetChanged("quality", 60.0, 59.94))
        assertFalse(svpTargetChanged("off", 24.0, 60.0))
        assertFalse(svpTargetChanged("light", 60.0, 60.000004))
    }
    @Test fun savedChoicesNeverBypassPerformanceGate() {
        val mpv = MpvImageOptions(svpMode = "quality")
        val vlc = VlcImageOptions(svpMode = "auto")
        for (low in listOf(false, true)) {
            assertEquals("off", effectiveMpvImageOptions(mpv, low).svpMode)
            assertEquals("off", effectiveVlcImageOptions(vlc, low).svpMode)
        }
        assertEquals("quality", effectiveMpvImageOptions(mpv, false, true).svpMode)
        assertEquals("light", effectiveVlcImageOptions(vlc, false, true).svpMode) // stored "auto" reads as light
        assertEquals("off", effectiveMpvImageOptions(mpv, true, true).svpMode)
        assertEquals("quality", mpv.svpMode) // No destructive preference rewrite.
    }
    @Test fun ratesAreValidatedWithoutUpconvertingHighFpsOrUnknownSources() {
        assertNull(mpvSvpFilter("off", 24.0, 60.0))
        assertNull(mpvSvpFilter("auto", null, 60.0))
        assertNull(mpvSvpFilter("auto", Double.NaN, 60.0))
        assertNull(mpvSvpFilter("auto", 60.0, 59.94))
        assertNull(mpvSvpFilter("auto", 24.0, 144.0))
        assertTrue(mpvSvpFilter("light", 24000.0/1001, 60000.0/1001)!!.contains("preset=1"))
        assertTrue(mpvSvpFilter("auto", 24000.0/1001, 60000.0/1001)!!.contains("preset=1"))
    }
    @Test fun vlcUsesCopyBackWithoutForcingSoftwareDecode() {
        val options = VlcImageOptions(svpMode = "light", softwareProcessing = false, denoise = "medium")
        val media = vlcImageMediaOptions(options, 59.94)
        assertTrue(":no-mediacodec-dr" in media)
        assertTrue(media.any { "ambientsvp{fps=59.94" in it })
        assertFalse(media.any { "hqdn3d" in it })
        assertFalse(vlcImageMediaOptions(effectiveVlcImageOptions(options, false), 60.0).any { "ambientsvp" in it })
        assertEquals("off", MpvImageOptions(svpMode = "bad").normalized().svpMode)
        assertEquals("off", VlcImageOptions(svpMode = "bad").normalized().svpMode)
    }

    @Test fun customParametersReachBothPlayersAndKeepFractionalCadence() {
        val tuning = com.ambient.tv.data.local.SvpOptions(rateDivisor = 2, algorithm = 21,
            artifacts = 3, scene = 1, block = 8, overlap = 4, pel = 2, search = 1, backend = 1, threads = 2)
        val display = 60000.0 / 1001
        val target = svpOutputFps(display, tuning)!!
        assertEquals(30000.0 / 1001, target, 0.000001)
        val mpv = mpvSvpFilter("balanced", 24000.0 / 1001, display, tuning)!!
        val vlc = vlcImageMediaOptions(VlcImageOptions(svpMode = "balanced", svp = tuning), target).joinToString()
        for (arg in listOf("algo=21", "artifacts=3", "scene=1", "block=8", "overlap=4", "pel=2", "search=1", "backend=1", "threads=2")) {
            assertTrue(mpv.contains(arg))
            assertTrue(vlc.contains(arg))
        }
        assertNull(mpvSvpFilter("balanced", 30.0, 60.0, tuning))
        assertNotEquals(mpv, mpvSvpFilter("balanced", 24000.0 / 1001, display, tuning.copy(algorithm = 23)))
    }

    @Test fun persistedOverridesRoundTripAndOldPreferencesKeepDefaults() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val options = MpvImageOptions(svpMode = "balanced", svp = com.ambient.tv.data.local.SvpOptions(block = 8, algorithm = 23))
        assertEquals(options, json.decodeFromString(MpvImageOptions.serializer(), json.encodeToString(MpvImageOptions.serializer(), options)))
        assertEquals(com.ambient.tv.data.local.SvpOptions.MPV_DEFAULT, json.decodeFromString(MpvImageOptions.serializer(), "{} ").svp)
        // Overrides survive; frame transport "auto" only adds SVP zero-copy (#718).
        assertEquals(options.svp.copy(hardwareResident = true), effectiveMpvImageOptions(options, true, false).svp)
        val bad = com.ambient.tv.data.local.SvpOptions(rateDivisor = 0, algorithm = 999, block = -1, threads = 99)
        assertEquals(com.ambient.tv.data.local.SvpOptions(), bad.normalized())
    }

    @Test fun smallBlocksCannotRequestOddCpuOverlap() {
        val unsafe = com.ambient.tv.data.local.SvpOptions(block = 8, overlap = 2)
        assertEquals(3, unsafe.normalized().overlap)
        assertTrue(mpvSvpFilter("light", 24.0, 60.0, unsafe)!!.contains("overlap=3"))
        assertTrue(vlcImageMediaOptions(VlcImageOptions(svpMode = "light", svp = unsafe), 60.0)
            .joinToString().contains("overlap=3"))
        assertEquals(2, unsafe.copy(block = 16).normalized().overlap)
    }

    @Test fun qualityRecoveryRemovesExpensiveOverridesButKeepsOutputAndBackend() {
        val tuning = com.ambient.tv.data.local.SvpOptions(rateDivisor = 2, algorithm = 23,
            block = 8, overlap = 4, pel = 4, search = 3, artifacts = 3, backend = 1, threads = 2)
        val live = MpvImageOptions(svpMode = "quality", svp = tuning)
        val update = mpvSvpLevelAfterHeavyFailure(live, live)!!
        val probe = svpProbeOptions(tuning)
        assertEquals("light", update.live.svpMode)
        assertEquals(com.ambient.tv.data.local.SvpOptions(rateDivisor = 2, backend = 1, threads = 2), probe)
        assertEquals(probe, update.live.svp)
        assertEquals(live, update.stored)
        assertEquals(probe, mpvSvpLevelAfterHeavyFailure(live, live, saveImageDefaults = true)!!.stored.svp)
    }

    @Test
    fun frameModeOnlyWhereTheCopyingRouteRunsIt() {
        val defaults = mpvSvpFilter("balanced", 24.0, 60.0)!!
        // Defaults never change the former option string, supported or not.
        assertEquals(defaults, mpvSvpFilter("balanced", 24.0, 60.0, frameModeSupported = true))
        val o = com.ambient.tv.data.local.SvpOptions(frameMode = 2, sceneBlend = true)
        assertTrue(mpvSvpFilter("balanced", 24.0, 60.0, o, frameModeSupported = true)!!.endsWith(":frames=2:sceneblend=1"))
        // An older native filter would reject the option: not sent without the marker.
        assertFalse(mpvSvpFilter("balanced", 24.0, 60.0, o)!!.contains("frames="))
        // The GPU-resident route keeps its own timing (and its ":hwresident=1" suffix).
        val resident = o.copy(hardwareResident = true)
        val filter = mpvSvpFilter("balanced", 24.0, 60.0, resident, 1920, 1080, hardwareResident = true, frameModeSupported = true)!!
        assertTrue(filter.endsWith(":hwresident=1"))
        assertFalse(filter.contains("frames="))
        // Experimental switch: the resident route takes frames= (no scene blend), before ":hwresident=1".
        val switched = mpvSvpFilter("balanced", 24.0, 60.0, resident.copy(frameModeResident = true), 1920, 1080,
            hardwareResident = true, frameModeSupported = true, frameModeResidentSupported = true)!!
        assertTrue(switched.endsWith(":frames=2:hwresident=1"))
        assertFalse(switched.contains("sceneblend"))
        // Switch on, but a filter without resident timing: nothing is sent.
        assertFalse(mpvSvpFilter("balanced", 24.0, 60.0, resident.copy(frameModeResident = true), 1920, 1080,
            hardwareResident = true, frameModeSupported = true)!!.contains("frames="))
        assertEquals(0, com.ambient.tv.data.local.SvpOptions(frameMode = 7).normalized().frameMode)
        assertEquals(2, svpProbeOptions(o).frameMode)
    }
}

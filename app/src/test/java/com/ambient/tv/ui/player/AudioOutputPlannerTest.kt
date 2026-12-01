package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AudioOptions
import com.ambient.tv.ui.player.backend.MPV_LOCAL_AC3_FILTER
import com.ambient.tv.ui.player.backend.mpvAudioChannels
import com.ambient.tv.ui.player.backend.mpvAudioGraph
import com.ambient.tv.ui.player.backend.mpvAudioOutputText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputPlannerTest {
    private val rejects = AudioCodecRejects()
    @Test fun vlcCannotSilentlyIgnoreAnInheritedFiveOneCap() {
        val route = AudioRouteCapabilities(setOf("truehd"), 8, true)
        val options = AudioOptions(output = "pcm", pcmChannelLimit = 6)
        val plan = planAudioOutput(options, "truehd", route, "vlc", true, sourceChannels = 8)
        assertEquals("stereo", plan.channels)
        assertTrue(plan.pcmLimitFallback)
        for (backend in listOf("media3", "mpv")) {
            val supported = planAudioOutput(options, "truehd", route, backend, true, sourceChannels = 8)
            assertEquals("5.1", supported.channels)
            assertFalse(supported.pcmLimitFallback)
        }
        val encoded = planAudioOutput(options.copy(output = "bitstream"), "truehd", route, "vlc", true, sourceChannels = 8)
        assertEquals(AudioOutputMode.PASSTHROUGH, encoded.mode)
        assertFalse(encoded.pcmLimitFallback)
        assertFalse(planAudioOutput(options, "aac", route.copy(pcmChannels = 6), "vlc", false,
            sourceChannels = 6).pcmLimitFallback)
    }

    @Test fun hyphenatedEac3MetadataAndRejectionUseTheSameCodecKey() {
        val route = AudioRouteCapabilities(setOf("ac3", "eac3"), 2, true)
        val options = AudioOptions(output = "auto")
        for (alias in listOf("E-AC3", "e-ac-3", "e_ac3", "E-AC3 JOC", "ec-3", "eac3")) {
            assertEquals(alias, "eac3", normalizeSourceCodec(alias))
            assertEquals(alias, AudioOutputMode.PASSTHROUGH,
                planAudioOutput(options, alias, route, "mpv", true).mode)
            assertEquals(alias, AudioOutputMode.PCM,
                planAudioOutput(options, "eac3", route, "mpv", true, rejectedCodecs = setOf(alias)).mode)
        }
        assertEquals("ac3", normalizeSourceCodec("AC-3"))
    }

    @Test fun atmosLabelAloneDoesNotIdentifyTheBitstreamCarrier() {
        val options = AudioOptions(output = "auto")
        val route = AudioRouteCapabilities(setOf("eac3", "truehd"), 8)
        for (label in listOf("Atmos", "Dolby Atmos")) {
            assertEquals(null, normalizeSourceCodec(label))
            assertEquals(AudioOutputMode.PCM, planAudioOutput(options, label, route, "media3", true).mode)
        }
        assertEquals("truehd", normalizeSourceCodec("TrueHD Atmos"))
        assertEquals("eac3", normalizeSourceCodec("E-AC3 JOC Atmos"))
        assertEquals(AudioOutputMode.PASSTHROUGH,
            planAudioOutput(options, "TrueHD Atmos", route, "media3", true).mode)
        assertEquals(AudioOutputMode.PASSTHROUGH,
            planAudioOutput(options, "E-AC3 JOC Atmos", route, "media3", true).mode)
    }

    @Test fun mpvDoesNotBitstreamToTelevisionSpeakers() {
        val speaker = android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val route = AudioRouteCapabilities(setOf("ac3", "eac3"), 2, true, outputTypes = listOf(speaker))
        assertEquals(AudioOutputMode.PCM, planAudioOutput(AudioOptions(), "eac3", route, "mpv", true).mode)
        assertEquals(AudioOutputMode.PASSTHROUGH, planAudioOutput(AudioOptions(), "eac3", route, "media3", true).mode)
        val hdmi = route.copy(outputTypes = listOf(android.media.AudioDeviceInfo.TYPE_HDMI_ARC))
        assertEquals(AudioOutputMode.PASSTHROUGH, planAudioOutput(AudioOptions(), "eac3", hdmi, "mpv", true).mode)
        assertEquals(AudioOutputMode.PASSTHROUGH, planAudioOutput(AudioOptions(output = "force"), "eac3", route, "mpv", true).mode)
    }

    @Test fun videoBlockedMpvDoesNotPreventMedia3NativeAc3() {
        val options = AudioOptions(output = "auto", localAc3 = true, pcmChannelLimit = 2)
        val route = AudioRouteCapabilities(setOf("ac3"), 2, false)
        val aac = planAudioOutput(options, "aac", route, "media3", true, sourceChannels = 6)
        assertEquals(AudioOutputMode.PCM, aac.mode)
        assertFalse(aac.needsMpv)
        val native = planAudioOutput(options, "eac3", route, "media3", true, sourceChannels = 6, media3LocalAvailable = true)
        assertEquals(AudioOutputMode.LOCAL_AC3, native.mode)
        assertFalse(native.needsMpv)
    }

    @Test fun decoderOnlyNativeLibraryKeepsPcmAndDoesNotClaimAc3() {
        val options = AudioOptions(output = "auto", localAc3 = true)
        val route = AudioRouteCapabilities(setOf("ac3"), 2, false)
        val pcm = planAudioOutput(options, "eac3", route, "media3", true,
            media3CanDecode = false, sourceChannels = 6, media3LocalAvailable = true,
            media3LocalEncoderAvailable = false)
        assertEquals(AudioOutputMode.PCM, pcm.mode)
        assertFalse(pcm.needsMpv)
        val mpv = planAudioOutput(options, "eac3", route.copy(mpvAvailable = true), "media3", true,
            media3CanDecode = false, sourceChannels = 6, media3LocalAvailable = true,
            media3LocalEncoderAvailable = false)
        assertEquals(AudioOutputMode.LOCAL_AC3, mpv.mode)
        assertTrue(mpv.needsMpv)
    }

    @Test fun autoPcmDoesNotExceedSixChannelRoute() {
        for (backend in listOf("media3", "mpv", "vlc")) {
            val route = AudioRouteCapabilities(pcmChannels = 6)
            val options = AudioOptions(output = "pcm")
            assertEquals("5.1", planAudioOutput(options, "truehd", route, backend, false, sourceChannels = 8).channels)
            assertEquals("5.1", planAudioOutput(options, "truehd", route, backend, false, sourceChannels = 7).channels)
            assertEquals("auto", planAudioOutput(options, "aac", route, backend, false, sourceChannels = 2).channels)
            assertEquals("auto", planAudioOutput(options, "truehd", route.copy(pcmChannels = 8), backend, false, sourceChannels = 8).channels)
        }
    }

    @Test fun codecEvidenceBelongsToTheSelectedStreamAndPlaybackOwner() {
        val old = AudioCodecRejects()
        val unrelated = AudioCodecRejects()
        old.selectStream("track-A")
        val token = old.beginDecoder("track-A")
        old.markDtsCoreMissing("track-A", token)
        old.reject("dts")
        assertTrue(old.current().dtsCoreMissing)
        assertEquals(setOf("dts"), old.snapshot())
        assertFalse(old.current("track-B").dtsCoreMissing)
        assertTrue(old.current("track-B").rejected.isEmpty())
        assertTrue(unrelated.snapshot().isEmpty())
        assertFalse(unrelated.dtsCoreMissing)
        old.selectStream("track-B")
        old.markDtsCoreMissing("track-A", token)
        assertFalse(old.current().dtsCoreMissing)
        assertTrue(old.snapshot().isEmpty())
        val nextToken = old.beginDecoder("track-B")
        old.finishDecoder(token)
        old.markDtsCoreMissing("track-B", nextToken)
        assertTrue(old.dtsCoreMissing)
        old.finishDecoder(nextToken)
        val rebuilt = AudioCodecRejects()
        old.reject("ac3")
        old.retire()
        rebuilt.restore(old, retainOutput = false)
        old.reject("truehd")
        old.markDtsCoreMissing("track-A", token)
        assertTrue(rebuilt.dtsCoreMissing)
        assertTrue(rebuilt.snapshot().isEmpty())
        assertEquals(setOf("ac3"), old.snapshot())
        rebuilt.clear()
        assertFalse(rebuilt.dtsCoreMissing)
        assertFalse(old.current("track-A").dtsCoreMissing)
    }

    @Test fun lateDtsCallbackCannotMarkNewDecoderOfSameFormat() {
        val owner = AudioCodecRejects()
        owner.selectStream("same-format")
        repeat(1000) {
            val old = owner.beginDecoder("same-format")
            owner.finishDecoder(old)
            val next = owner.beginDecoder("same-format")
            owner.markDtsCoreMissing("same-format", old)
            assertFalse(owner.dtsCoreMissing)
            owner.finishDecoder(next)
            owner.clear()
            owner.selectStream("same-format")
        }
    }

    @Test fun earlyDtsEvidenceFollowsIncomingTrackNotOutgoingSelection() {
        val owner = AudioCodecRejects()
        owner.selectStream("outgoing")
        val token = owner.beginDecoder("incoming")
        owner.markDtsCoreMissing("incoming", token)
        assertFalse(owner.dtsCoreMissing)
        assertTrue(owner.current("incoming").dtsCoreMissing)
        owner.selectStream("incoming")
        assertTrue(owner.dtsCoreMissing)
        owner.clearOutputRejects()
        assertTrue(owner.dtsCoreMissing)
    }

    @Test fun concurrentRejectionsPublishCoherentVersionAndSourceFact() {
        rejects.clear()
        try {
            val initial = rejects.current()
            val workers = listOf("ac3", "eac3", "dts", "dts-hd", "truehd").map { codec ->
                Thread { repeat(100) { rejects.reject(codec) } }
            } + Thread { repeat(100) { rejects.markDtsCoreMissing() } }
            workers.forEach(Thread::start)
            workers.forEach { it.join() }
            val combined = rejects.current()
            assertEquals(setOf("ac3", "eac3", "dts", "dts-hd", "truehd"), combined.rejected)
            assertTrue(combined.dtsCoreMissing)
            assertEquals(initial.version + 6, combined.version)
            rejects.clearOutputRejects()
            val reset = rejects.current()
            assertTrue(reset.rejected.isEmpty())
            assertTrue(reset.dtsCoreMissing)
            assertEquals(combined.version + 1, reset.version)
            assertEquals(5, combined.rejected.size)
        } finally {
            rejects.clear()
        }
    }

    @Test fun pcmLimitsAlsoCapAutomaticMultichannelOutput() {
        val route = AudioRouteCapabilities(pcmChannels = 8)
        for ((limit, channels) in listOf(2 to "stereo", 6 to "5.1", 8 to "7.1")) {
            val plan = planAudioOutput(AudioOptions(output = "pcm", pcmChannelLimit = limit),
                "truehd", route, "media3", true, sourceChannels = 8)
            assertEquals(channels, plan.channels)
        }
        assertEquals("stereo", planAudioOutput(AudioOptions(output = "pcm", pcmChannelLimit = 6),
            "truehd", route.copy(pcmChannels = 2), "mpv", true, sourceChannels = 8).channels)
    }

    @Test fun pcmConnectionLimitDoesNotDownmixBitstreamAndTranscodingIsExplicit() {
        val route = AudioRouteCapabilities(setOf("ac3", "truehd"), 8, true)
        for (backend in listOf("auto", "media3", "mpv", "vlc")) {
            val options = AudioOptions(output = "auto", pcmChannelLimit = 2, localAc3 = true)
            val raw = planAudioOutput(options, "truehd", route, backend, false, sourceChannels = 8)
            assertEquals(backend, AudioOutputMode.PASSTHROUGH, raw.mode)
            val recode = planAudioOutput(options, "eac3", route, backend, false, sourceChannels = 6,
                media3LocalAvailable = true)
            assertEquals(backend, AudioOutputMode.LOCAL_AC3, recode.mode)
            assertEquals("5.1", recode.channels)
            assertEquals(backend == "vlc", recode.needsMpv)
            val off = planAudioOutput(options.copy(localAc3 = false), "eac3", route, backend, false, sourceChannels = 6)
            assertEquals(AudioOutputMode.PCM, off.mode)
            assertEquals("stereo", off.channels)
            val downmix = planAudioOutput(options.copy(channels = "stereo"), "truehd", route, backend, false, sourceChannels = 8)
            assertEquals(AudioOutputMode.PCM, downmix.mode)
            assertEquals("stereo", downmix.channels)
        }
    }

    @Test fun media3EncoderUsesTheSameCapabilityAndFailureGatesWithoutMpv() {
        val route = AudioRouteCapabilities(setOf("ac3"), 2, false)
        val options = AudioOptions(output = "auto", localAc3 = true)
        val ac3 = planAudioOutput(options, "eac3", route, "media3", false,
            sourceChannels = 6, media3LocalAvailable = true)
        assertEquals(AudioOutputMode.LOCAL_AC3, ac3.mode)
        assertFalse(ac3.needsMpv)
        assertFalse(ac3.applyDsp)
        for (rejected in listOf(emptySet(), setOf("ac3"))) {
            val unsupported = planAudioOutput(options, "eac3", route, "media3", false,
                sourceChannels = 6, rejectedCodecs = rejected, media3LocalAvailable = rejected.isNotEmpty())
            assertEquals(AudioOutputMode.PCM, unsupported.mode)
        }
        assertEquals(AudioOutputMode.PCM, planAudioOutput(options, "eac3", route, "media3", false,
            sourceChannels = null, media3LocalAvailable = true).mode)
        val decoded = planAudioOutput(options.copy(localAc3 = false), "eac3", route.copy(mpvAvailable = true),
            "media3", false, media3CanDecode = false, sourceChannels = 6, media3LocalAvailable = true)
        assertEquals(AudioOutputMode.PCM, decoded.mode)
        assertFalse(decoded.needsMpv)
    }

    @Test fun stereoSelectionOverridesPassthroughAndAutomaticPcmFollowsRoute() {
        val route = AudioRouteCapabilities(setOf("ac3"), 2, true)
        for (output in listOf("source", "bitstream", "auto", "pcm")) {
            val plan = planAudioOutput(AudioOptions(output = output, channels = "stereo"), "ac3", route, "mpv", true, sourceChannels = 6)
            assertEquals(AudioOutputMode.PCM, plan.mode)
            assertEquals("stereo", plan.channels)
        }
        assertEquals("stereo", planAudioOutput(AudioOptions(output = "pcm"), "ac3", route, "media3", false).channels)
        assertEquals(AudioOutputMode.PASSTHROUGH, planAudioOutput(AudioOptions(output = "bitstream"), "ac3", route, "mpv", true).mode)
    }

    @Test fun downmixLabelsStayCompactAndExcludePassthrough() {
        val stereo = AudioOutputPlan(AudioOutputMode.PCM, channels = "stereo")
        assertEquals("5.1 → Stereo", audioDownmixLabel(6, stereo))
        assertEquals("7.1 → Stereo", audioDownmixLabel(8, stereo))
        assertEquals(null, audioDownmixLabel(2, stereo))
        assertEquals(null, audioDownmixLabel(null, stereo))
        assertEquals(null, audioDownmixLabel(6, stereo.copy(encoded = true)))
    }

    @Test fun enabledTranscodingUsesAc3ForArcButPcmForMultichannelHdmi() {
        val options = AudioOptions(output = "auto", localAc3 = true)
        val arc = AudioRouteCapabilities(setOf("ac3"), 2, true)
        assertEquals(AudioOutputMode.LOCAL_AC3, planAudioOutput(options, "truehd", arc, "media3", false, sourceChannels = 8).mode)
        assertTrue(planAudioOutput(options, "truehd", arc, "media3", false, sourceChannels = 8).needsMpv)
        assertEquals(AudioOutputMode.PCM, planAudioOutput(options, "truehd", arc.copy(pcmChannels = 8), "mpv", false).mode)
    }

    @Test fun pcmOrOffPreferenceNeverEnablesAnEncoder() {
        val arc = AudioRouteCapabilities(setOf("ac3"), 2, true)
        for (mode in listOf("pcm", "off")) {
            val plan = planAudioOutput(AudioOptions(localFallback = mode), "truehd", arc, "media3", false, media3CanDecode = false)
            assertEquals(AudioOutputMode.PCM, plan.mode)
            assertEquals(mode == "pcm", plan.needsMpv)
        }
        assertEquals(AudioOutputMode.PCM, planAudioOutput(AudioOptions(output = "pcm"), "truehd", arc, "mpv", true).mode)
    }

    @Test fun encoderRequiresConfirmedAndAllowedAc3AndDoesNotEncodeStereo() {
        val arc = AudioRouteCapabilities(setOf("ac3"), 2, true)
        assertEquals(AudioOutputMode.PCM, planAudioOutput(AudioOptions(allowedCodecs = emptyList()), "truehd", arc, "mpv", false).mode)
        assertEquals(AudioOutputMode.PCM, planAudioOutput(AudioOptions(), "truehd", arc.copy(passthrough = emptySet()), "mpv", false).mode)
        assertEquals(AudioOutputMode.PCM, planAudioOutput(AudioOptions(), "flac", arc, "mpv", false, sourceChannels = 2).mode)
        assertEquals(AudioOutputMode.LOCAL_AC3, planAudioOutput(AudioOptions(output = "auto", localAc3 = true), "flac", arc, "mpv", false, sourceChannels = 6).mode)
        assertEquals(AudioOutputMode.PCM, planAudioOutput(AudioOptions(), "truehd", arc, "mpv", false, rejectedCodecs = setOf("ac3")).mode)
    }

    @Test fun autoBackendCanRequestLocalDecoderWithoutPlatformSupport() {
        val plan = planAudioOutput(AudioOptions(), "opus", AudioRouteCapabilities(mpvAvailable = true), "auto", false, media3CanDecode = false)
        assertTrue(plan.needsMpv)
        assertEquals(AudioOutputMode.PCM, plan.mode)
    }

    @Test fun pcmFallbackDoesNotExtractLossyDtsCore() {
        val route = AudioRouteCapabilities(setOf("dts"), 2, true)
        assertEquals(AudioOutputMode.PCM, planAudioOutput(AudioOptions(output = "bitstream", localFallback = "pcm"), "dts-hd", route, "mpv", true).mode)
        assertEquals(AudioOutputMode.DTS_CORE, planAudioOutput(AudioOptions(output = "auto"), "dts-hd", route.copy(pcmChannels = 8), "mpv", true).mode)
    }

    private val hdmi = AudioRouteCapabilities(
        passthrough = setOf("ac3", "eac3", "dts", "truehd"),
        pcmChannels = 8,
        mpvAvailable = true,
    )

    @Test fun dtsCoreWhenHdIsNotConfirmed() {
        val plan = planAudioOutput(
            AudioOptions(output = "bitstream", allowedCodecs = listOf("ac3", "eac3", "dts", "dts-hd", "truehd")),
            "dts-hd",
            AudioRouteCapabilities(passthrough = setOf("ac3", "dts"), pcmChannels = 6, mpvAvailable = true),
            "mpv",
            true,
        )
        assertEquals(AudioOutputMode.DTS_CORE, plan.mode)
        assertTrue(plan.spdifCodecs.contains("dts"))
        assertFalse(plan.spdifCodecs.contains("dts-hd"))
        assertFalse(plan.applyDsp)
    }

    @Test fun trueHdPassthroughSkipsEncoder() {
        val plan = planAudioOutput(AudioOptions(output = "auto", localAc3 = true), "truehd", hdmi, "vlc", true)
        assertEquals(AudioOutputMode.PASSTHROUGH, plan.mode)
        assertTrue(plan.spdifCodecs.contains("truehd"))
        assertFalse(plan.needsMpv)
        assertFalse(plan.heavyAudio)
    }

    @Test fun localAc3StaysOnDeviceAndKeepsDspSeparateFromEncoder() {
        val options = AudioOptions(output = "bitstream", localAc3 = true, pcmChannelLimit = 2, eqEnabled = true, dialogue = 2)
        val plan = planAudioOutput(options, "truehd", AudioRouteCapabilities(setOf("ac3"), 6, true), "vlc", true, sourceChannels = 8)
        assertEquals(AudioOutputMode.LOCAL_AC3, plan.mode)
        assertTrue(plan.needsMpv)
        assertTrue(plan.spdifCodecs.isEmpty())
        assertTrue(plan.applyDsp)
        val graph = mpvAudioGraph(options.copy(channels = "5.1", upmix = false))
        assertFalse(graph.contains("lavcac3enc"))
        assertFalse(MPV_LOCAL_AC3_FILTER.contains("lavfi"))
        assertTrue(plan.encoded && plan.applyDsp)
        assertTrue(options.pcmOptions(true, encodedOutput = plan.encoded && !plan.applyDsp).eqEnabled)
    }

    @Test fun bitstreamWishKeepsEqWhenRouteFallsBackToPcm() {
        val options = AudioOptions(output = "bitstream", eqEnabled = true, night = true)
        val plan = planAudioOutput(options, "truehd", AudioRouteCapabilities(mpvAvailable = true), "mpv", true)
        assertEquals(AudioOutputMode.PCM, plan.mode)
        val applied = options.pcmOptions(true, encodedOutput = plan.encoded && !plan.applyDsp)
        assertTrue(applied.eqEnabled)
        assertTrue(applied.night)
    }

    @Test fun rejectedPassthroughCodecIsNotTriedAgain() {
        val route = AudioRouteCapabilities(setOf("ac3", "truehd"), 2, true)
        val options = AudioOptions(output = "auto", localAc3 = true)
        val blocked = planAudioOutput(options, "truehd", route, "mpv", true, rejectedCodecs = setOf("truehd"), sourceChannels = 8)
        assertEquals(AudioOutputMode.LOCAL_AC3, blocked.mode)
        val noAc3 = planAudioOutput(options, "ac3", route, "mpv", true, rejectedCodecs = setOf("ac-3"))
        assertEquals(AudioOutputMode.PCM, noAc3.mode)
        assertTrue(noAc3.spdifCodecs.isEmpty())
    }

    @Test fun hiddenCodecsAndChannelModesFollowTheRoute() {
        val stereo = AudioRouteCapabilities(pcmChannels = 2)
        assertTrue(visibleBitstreamCodecs(stereo).isEmpty())
        assertFalse(visibleChannelModes(stereo).contains("5.1"))
        assertEquals("stereo", clipChannelMode("7.1", 2))
        assertEquals("5.1", clipChannelMode("7.1", 6))
        assertFalse(visibleChannelModes(AudioRouteCapabilities(pcmChannels = 8)).contains("7.1"))
    }

    @Test fun media3DecodeMissAsksForMpvWithoutInventingBitstream() {
        val plan = planAudioOutput(AudioOptions(), "dts", AudioRouteCapabilities(mpvAvailable = true), "media3", true, media3CanDecode = false)
        assertEquals(AudioOutputMode.PCM, plan.mode)
        assertTrue(plan.needsMpv)
        assertTrue(plan.spdifCodecs.isEmpty())
    }

    @Test fun mpvAutoDoesNotForceAStereoDownmix() {
        assertEquals("auto-safe", mpvAudioChannels("auto", encoded = false, upmix = false, applyDsp = true))
        assertEquals("auto-safe", mpvAudioChannels("auto", encoded = true, upmix = true, applyDsp = false))
        assertEquals("5.1", mpvAudioChannels("auto", encoded = false, upmix = true, applyDsp = true))
        assertEquals("5.1", mpvAudioChannels("auto", false, false, true, sourceChannels = 6, routeChannels = 8))
        assertEquals("7.1", mpvAudioChannels("auto", false, false, true, sourceChannels = 8, routeChannels = 8))
        assertEquals("5.1", mpvAudioChannels("auto", false, false, true, sourceChannels = 8, routeChannels = 6))
        assertEquals("5.1", mpvAudioChannels("auto", true, false, false, sourceChannels = 6, routeChannels = 6))
        assertEquals("auto-safe", mpvAudioChannels("auto", false, false, true, sourceChannels = 2, routeChannels = 8))
        assertEquals("5.1", mpvAudioChannels("5.1", encoded = false, upmix = false, applyDsp = true))
        assertEquals("7.1", mpvAudioChannels("7.1", encoded = false, upmix = false, applyDsp = true))
        for (mode in listOf("stereo", "mono", "left", "right")) {
            assertEquals(mode, "stereo", mpvAudioChannels(mode, encoded = false, upmix = false, applyDsp = true))
        }
    }


    @Test fun mpvAudioOutputTextNamesTheOutputLayout() {
        assertEquals("s16 · 5.1 · 6 ch", mpvAudioOutputText("s16", "5.1", 6))
        assertEquals("floatp · stereo · 2 ch", mpvAudioOutputText("floatp", "stereo", 2))
        assertEquals("spdif-eac3 · 2 ch", mpvAudioOutputText("spdif-eac3", "stereo", 2))
        assertEquals("s16", mpvAudioOutputText("s16", null, 0))
    }
}

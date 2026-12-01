package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AudioOptions
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test

class AudioRecoveryPolicyTest {
    private val rejects = AudioCodecRejects()
    @Before fun clearCodecRejections() { rejects.clear() }
    @After fun resetCodecRejections() { rejects.clear() }

    private val arc = AudioRouteCapabilities(passthrough = setOf("ac3"), pcmChannels = 2)
    @Test fun localIsTheDefaultEvenWhenTheVideoMustStayOnMedia3() {
        assertEquals("media3", RendererCapabilityPolicy.effectiveBackend("mpv", "hevc", "Dolby Vision", null))
        assertFalse(shouldConvertAudioOnServer(AudioOptions(), "eac3", 8, arc, false))
    }
    @Test fun serverPreferenceDoesNotReencodePlayableMultichannelPcm() {
        val options = AudioOptions(conversionLocation = "server")
        val eight = AudioRouteCapabilities(passthrough = setOf("ac3"), pcmChannels = 8)
        assertFalse(shouldConvertAudioOnServer(options, "truehd", 8, eight, true))
        assertFalse(shouldConvertAudioOnServer(options, "eac3", 6, eight.copy(pcmChannels = 6), true))
        assertFalse(shouldConvertAudioOnServer(options, "dts-hd", 8, eight.copy(pcmChannels = 6), true))
        assertTrue(shouldConvertAudioOnServer(options, "truehd", 8, eight, false))
    }

    @Test fun serverConversionOfPlayableAudioMustPreserveMoreChannelsThanPcm() {
        val options = AudioOptions(conversionLocation = "server", output = "auto")
        assertTrue(shouldConvertAudioOnServer(options, "truehd", 8, arc, true))
        assertTrue(shouldConvertAudioOnServer(options, "aac", 6, arc, true))
        assertFalse(shouldConvertAudioOnServer(options, "ac3", 6, arc, true))
        assertFalse(shouldConvertAudioOnServer(options.copy(output = "source"), "truehd", 8, arc, true))
        assertTrue(shouldConvertAudioOnServer(options.copy(output = "source"), "truehd", 8, arc, true, sourcePassthrough = true))
        assertFalse(shouldConvertAudioOnServer(options.copy(output = "pcm"), "truehd", 8, arc, true))
        assertFalse(shouldConvertAudioOnServer(options.copy(channels = "stereo"), "truehd", 8, arc, true))
        assertFalse(shouldConvertAudioOnServer(options, "truehd", 8, arc.copy(passthrough = emptySet()), true))
    }

    @Test fun retiredServerConversionCannotPublishOrClearReplacement() {
        val owner = ServerAudioRequestOwner()
        val first = requireNotNull(owner.begin())
        assertTrue(owner.inFlight)
        assertNull(owner.begin())
        owner.invalidate()
        assertFalse(owner.current(first))
        val next = requireNotNull(owner.begin())
        assertNotEquals(first, next)
        assertFalse(owner.finish(first))
        assertTrue(owner.current(next))
        assertTrue(owner.finish(next))
        assertFalse(owner.inFlight)
        assertFalse(owner.finish(next))
    }

    @Test fun serverConversionRequestOwnershipSurvivesRepeatedCancellation() {
        val owner = ServerAudioRequestOwner()
        repeat(1000) {
            val old = requireNotNull(owner.begin())
            owner.invalidate()
            val active = requireNotNull(owner.begin())
            assertFalse(owner.current(old))
            assertFalse(owner.finish(old))
            assertTrue(owner.current(active))
            assertTrue(owner.finish(active))
        }
    }

    @Test fun intermediatePcmRouteKeepsSurroundWithConfirmedAc3() {
        val options = AudioOptions(conversionLocation = "server", output = "auto")
        val quad = arc.copy(pcmChannels = 4)
        assertEquals("ac3", serverAudioTarget(options, quad, 6))
        assertTrue(shouldConvertAudioOnServer(options, "truehd", 6, quad, true))
        assertEquals(6, serverAudioChannels(options, quad, 6, "ac3"))
        assertEquals("aac", serverAudioTarget(options, quad, 4))
        assertFalse(shouldConvertAudioOnServer(options, "aac", 4, quad, true))
        assertEquals("aac", serverAudioTarget(options, quad.copy(pcmChannels = 6), 8))
        assertEquals("aac", serverAudioTarget(options.copy(output = "pcm"), quad, 6))
        assertEquals("aac", serverAudioTarget(options.copy(localFallback = "off"), quad, 6))
        assertEquals("aac", serverAudioTarget(options.copy(channels = "stereo"), quad, 6))
        assertEquals("eac3", serverAudioTarget(options, quad.copy(passthrough = setOf("ac3", "eac3")), 6))
        rejects.reject("ac3")
        assertEquals("aac", serverAudioTarget(options, quad, 6, rejectedCodecs = rejects.snapshot()))
    }

    @Test fun serverFallbackRespectsNormalizedLegacyPcmLimits() {
        val route = AudioRouteCapabilities(pcmChannels = 8, passthrough = setOf("ac3"))
        val options = AudioOptions(conversionLocation = "server", output = "pcm")
        for (legacy in listOf(
            options.copy(channels = "5.1"),
            options.copy(channels = "7.1", pcmChannelLimit = 6),
            options.copy(channels = "5.1", forceChannels = 8),
        )) {
            assertEquals(6, serverAudioChannels(legacy, route, 8, "aac"))
            assertEquals(6, videoFallbackAudioChannels(legacy, route, 8))
            assertEquals("5.1", planAudioOutput(legacy, "truehd", route, "media3", false,
                sourceChannels = 8).channels)
        }
        assertEquals(2, serverAudioChannels(options.copy(channels = "5.1", pcmChannelLimit = 2),
            route, 8, "aac"))
        assertEquals(8, serverAudioChannels(options.copy(channels = "7.1"), route, 8, "aac"))
    }

    @Test fun serverFallbackAndLocalPlannerNormalizeInvalidLegacyOutputConsistently() {
        val options = AudioOptions(conversionLocation = "server", output = "unknown", localFallback = "legacy")
        assertFalse(shouldConvertAudioOnServer(options, "truehd", 6, arc, true, sourcePassthrough = false))
        assertTrue(shouldConvertAudioOnServer(options, "truehd", 6, arc, true, sourcePassthrough = true))
        assertEquals("ac3", serverAudioTarget(options, arc, 6, sourcePassthrough = true))
        assertEquals("aac", serverAudioTarget(options, arc, 6, sourcePassthrough = false))
    }

    @Test fun serverConversionReplansWhenTheSourceOrReplacementCodecIsRejected() {
        val options = AudioOptions(conversionLocation = "server", output = "auto")
        val route = arc.copy(passthrough = setOf("ac3", "eac3"))
        assertFalse(shouldConvertAudioOnServer(options, "eac3", 6, route, true))
        rejects.reject("E-AC3")
        assertTrue(shouldConvertAudioOnServer(options, "eac3", 6, route, true, rejectedCodecs = rejects.snapshot()))
        assertEquals("ac3", serverAudioTarget(options, route, 6, rejectedCodecs = rejects.snapshot()))
        rejects.reject("AC-3")
        assertFalse(shouldConvertAudioOnServer(options, "eac3", 6, route, true, rejectedCodecs = rejects.snapshot()))
        assertEquals("aac", serverAudioTarget(options, route, 6, rejectedCodecs = rejects.snapshot()))
        rejects.clearOutputRejects()
        assertFalse(shouldConvertAudioOnServer(options, "eac3", 6, route, true, rejectedCodecs = rejects.snapshot()))
    }

    @Test fun serverFallbackUsesTheSameSpeakerTransportConstraintAsTheRenderer() {
        val options = AudioOptions(conversionLocation = "server", output = "auto")
        val speaker = arc.copy(outputTypes = listOf(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        val mpvRoute = rendererAudioRoute(speaker, "mpv", options)
        assertTrue(mpvRoute.passthrough.isEmpty())
        assertEquals(speaker.pcmChannels, mpvRoute.pcmChannels)
        assertFalse(shouldConvertAudioOnServer(options, "truehd", 6, mpvRoute, true))
        assertEquals("aac", serverAudioTarget(options, mpvRoute, 6))
        assertEquals(AudioOutputMode.PCM, planAudioOutput(options, "ac3", speaker, "mpv", true).mode)
        val media3Route = rendererAudioRoute(speaker, "media3", options)
        assertEquals("ac3", serverAudioTarget(options, media3Route, 6))
        val hdmi = speaker.copy(outputTypes = listOf(android.media.AudioDeviceInfo.TYPE_HDMI_ARC))
        assertEquals("ac3", serverAudioTarget(options, rendererAudioRoute(hdmi, "mpv", options), 6))
        val forced = options.copy(output = "force")
        assertEquals("ac3", serverAudioTarget(forced, rendererAudioRoute(speaker, "mpv", forced), 6))
    }

    @Test fun nativeRendererAndLocalDecoderAreNotRejectedByMediaCodecPreflight() {
        val options = AudioOptions(conversionLocation = "server", output = "pcm")
        val route = AudioRouteCapabilities(pcmChannels = 8)
        for (backend in listOf("mpv", "vlc")) {
            val supported = serverAudioPreflightSupported(backend, false, false)
            assertTrue(supported)
            assertFalse(shouldConvertAudioOnServer(options, "truehd", 8, route, supported))
        }
        for (backend in listOf("auto", "media3")) {
            assertFalse(serverAudioPreflightSupported(backend, false, false))
            assertTrue(serverAudioPreflightSupported(backend, true, false))
            assertTrue(serverAudioPreflightSupported(backend, false, true))
            assertTrue(shouldConvertAudioOnServer(options, "truehd", 8, route,
                serverAudioPreflightSupported(backend, false, false)))
            assertFalse(shouldConvertAudioOnServer(options, "truehd", 8, route,
                serverAudioPreflightSupported(backend, false, true)))
        }
    }

    @Test fun confirmedBitstreamDoesNotRequireAPlatformPcmDecoder() {
        val options = AudioOptions(conversionLocation = "server", output = "auto")
        for (channels in listOf(null, 2, 6)) {
            assertFalse(shouldConvertAudioOnServer(options, "ac3", channels, arc, false))
        }
        assertTrue(shouldConvertAudioOnServer(options.copy(output = "pcm"), "ac3", 6, arc, false))
        assertTrue(shouldConvertAudioOnServer(options.copy(allowedCodecs = emptyList()), "ac3", 6, arc, false))
        rejects.reject("ac3")
        assertTrue(shouldConvertAudioOnServer(options, "ac3", 6, arc, false, rejectedCodecs = rejects.snapshot()))
    }

    @Test fun runtimeServerRecoveryIsBoundedAndRespectsFallbackOff() {
        val options = AudioOptions(conversionLocation = "server")
        assertTrue(shouldAttemptServerAudioRecovery(options, true, false, false))
        assertFalse(shouldAttemptServerAudioRecovery(options, true, false, true))
        assertFalse(shouldAttemptServerAudioRecovery(options, true, true, false))
        assertFalse(shouldAttemptServerAudioRecovery(options, false, false, false))
        assertFalse(shouldAttemptServerAudioRecovery(options.copy(localFallback = "off"), true, false, false))
        assertFalse(shouldAttemptServerAudioRecovery(options.copy(conversionLocation = "local"), true, false, false))
    }

    @Test fun explicitServerChoiceCoversTrueHdAndEac3WithoutVideoRestrictions() {
        for (codec in listOf("truehd", "eac3", "dts-hd")) {
            assertTrue(shouldConvertAudioOnServer(AudioOptions(conversionLocation = "server"), codec, 8, arc, false))
        }
        assertFalse(shouldConvertAudioOnServer(AudioOptions(conversionLocation = "server", localFallback = "off"), "eac3", 8, arc, false))
    }
}

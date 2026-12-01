package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AudioOptions
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test

class AudioRecoveryPolicyTest {
    @Before fun clearCodecRejections() { AudioCodecRejects.clear() }
    @After fun resetCodecRejections() { AudioCodecRejects.clear() }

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

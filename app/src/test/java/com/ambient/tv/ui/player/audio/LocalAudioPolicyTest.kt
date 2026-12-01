package com.ambient.tv.ui.player.audio

import com.ambient.tv.data.local.AudioTrackPreference
import com.ambient.tv.ui.player.AudioTrackMetadata
import com.ambient.tv.ui.player.choosePreferredAudioTrack
import org.junit.Assert.*
import org.junit.Test

class LocalAudioPolicyTest {
    private val ac3 = com.ambient.tv.data.local.AudioOptions(output = "auto", localAc3 = true)
    @Test fun unsupportedSurroundUsesLocalAc3OnlyOnAnAc3CapableOutput() {
        assertTrue(ac3.transcodesAc3(false, 8, 2, true))
        assertTrue(ac3.copy(output = "bitstream", pcmChannelLimit = 2).transcodesAc3(false, 6, 8, true))
        assertFalse(ac3.transcodesAc3(false, 8, 2, false))
        assertFalse(ac3.transcodesAc3(false, 2, 2, true))
        assertFalse(ac3.transcodesAc3(false, 8, 8, true))
        assertFalse(ac3.copy(localAc3 = false).transcodesAc3(false, 8, 2, true))
    }
    @Test fun explicitPcmStereoAndDisabledRecoveryAreRespected() {
        assertFalse(ac3.copy(localFallback = "off").transcodesAc3(true, 8, 2, true))
        assertFalse(ac3.copy(localFallback = "pcm").transcodesAc3(true, 8, 2, true))
        assertFalse(ac3.copy(output = "pcm").transcodesAc3(true, 8, 2, true))
        assertFalse(ac3.copy(channels = "stereo").transcodesAc3(true, 8, 2, true))
        assertFalse(ac3.copy(output = "source").transcodesAc3(false, 8, 2, true))
    }
    @Test fun sourceCodecAliasesResolveToSupportedNativeDecoderNames() {
        assertEquals("dca", localSourceDecoderName("dts-hd"))
        assertEquals("dca", localSourceDecoderName("audio/vnd.dts"))
        assertEquals("eac3", localSourceDecoderName("audio/eac3-joc"))
        assertEquals("ac3", localSourceDecoderName("audio/ac3"))
        assertEquals("mp2", localSourceDecoderName("audio/mpeg-l2"))
        assertNull(localSourceDecoderName("aac"))
        assertNull(localSourceDecoderName(null))
    }

    @Test fun mainAudioWinsEvenWhenCommentaryIsListedFirst() {
        val tracks = listOf(AudioTrackMetadata("de", "Kommentar", 2),
            AudioTrackMetadata("de", "Hauptton EAC3", 8), AudioTrackMetadata("de", "Audiokommentar 2", 2))
        assertEquals(tracks[1], choosePreferredAudioTrack(tracks, "de", AudioTrackPreference("main")) { it })
        assertEquals(tracks[0], choosePreferredAudioTrack(tracks, "de", AudioTrackPreference("commentary")) { it })
    }

    @Test fun streamKeyIdentifiesTheStreamAndSeparatesTracks() {
        // Media3 Format needs Android stubs; the key itself is plain values. Bitrate,
        // label, metadata and initialization data are deliberately not part of it.
        val track = audioStreamKey("2", "audio/eac3", null, 6, 48000, "de")
        assertEquals(track, audioStreamKey("2", "audio/eac3", null, 6, 48000, "de"))
        assertNotEquals(track, audioStreamKey("3", "audio/eac3", null, 6, 48000, "de"))
        assertNotEquals(track, audioStreamKey("2", "audio/eac3", null, 2, 48000, "de"))
        assertNotEquals(track, audioStreamKey("2", "audio/ac3", null, 6, 48000, "de"))
        assertNotEquals(track, audioStreamKey("2", "audio/eac3", null, 6, 48000, "en"))
    }
}

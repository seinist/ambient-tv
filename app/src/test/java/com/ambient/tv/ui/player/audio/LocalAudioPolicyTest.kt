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

    @Test fun streamKeyIgnoresDecoderOnlyMetadataButSeparatesTracks() {
        val track = androidx.media3.common.Format.Builder().setId("2").setSampleMimeType("audio/eac3")
            .setChannelCount(6).setSampleRate(48000).setLanguage("de").build()
        // The decoder/sink view of the same stream may carry bitrate, label or init data.
        val decoderView = track.buildUpon().setAverageBitrate(640_000).setLabel("Surround")
            .setInitializationData(listOf(byteArrayOf(1, 2, 3))).build()
        assertNotEquals(track, decoderView)
        assertEquals(media3AudioStreamKey(track), media3AudioStreamKey(decoderView))
        assertNotEquals(media3AudioStreamKey(track), media3AudioStreamKey(track.buildUpon().setId("3").build()))
        assertNotEquals(media3AudioStreamKey(track), media3AudioStreamKey(track.buildUpon().setChannelCount(2).build()))
    }
}

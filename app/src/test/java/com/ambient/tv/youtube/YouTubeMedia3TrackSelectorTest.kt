package com.ambient.tv.youtube

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeMedia3TrackSelectorTest {
    private fun f(w: Int, h: Int, rate: Float, codecs: String, bitrate: Int = h * 1000) = Format.Builder()
        .setSampleMimeType(if (codecs.startsWith("avc1")) MimeTypes.VIDEO_H264 else MimeTypes.VIDEO_VP9)
        .setCodecs(codecs).setWidth(w).setHeight(h).setFrameRate(rate).setAverageBitrate(bitrate).setPeakBitrate(bitrate)
        .build()

    private val avc = listOf(f(1920, 1080, 30f, "avc1.640028"), f(1280, 720, 30f, "avc1.64001f"), f(3840, 2160, 30f, "avc1.640033"))
    private val vp9 = listOf(f(1920, 1080, 60f, "vp09.00.41.08"), f(3840, 2160, 60f, "vp09.00.51.08"))

    @Test fun `profile picks a group and keeps adaptive representations within it`() {
        val choice = youtubeMedia3ProfileChoice(listOf(avc, vp9), YouTubeVideoPreset(1080, 30, "avc"))
        // 2160p exceeds the profile; 1080p and 720p H.264 remain for bitrate adaptation.
        assertEquals(YouTubeMedia3QualitySelection(0, listOf(0, 1)), choice)
    }

    @Test fun `unhandled representations are never selected`() {
        val unhandled = listOf(listOf(null, avc[1], null), vp9)
        assertEquals(YouTubeMedia3QualitySelection(0, listOf(1)),
            youtubeMedia3ProfileChoice(unhandled, YouTubeVideoPreset(1080, 30, "avc")))
    }

    @Test fun `no fitting representation falls back to automatic selection`() {
        // 144p is below every offered stream: null hands the decision back to Media3.
        assertNull(youtubeMedia3ProfileChoice(listOf(avc, vp9), YouTubeVideoPreset(144, 30, "avc")))
        assertNull(youtubeMedia3ProfileChoice(listOf(listOf(null, null), listOf(null)), YouTubeVideoPreset(1080, 60, "vp9")))
        assertNull(youtubeMedia3ProfileChoice(emptyList(), YouTubeVideoPreset(1080, 60, "vp9")))
    }

    @Test fun `formats without size are ignored and unknown rates count as 30 fps`() {
        assertNull(youtubeMedia3ProfileFormat(Format.Builder().setCodecs("avc1.640028").build()))
        val unknownRate = f(1920, 1080, Format.NO_VALUE.toFloat(), "avc1.640028")
        assertEquals(0.0, youtubeMedia3ProfileFormat(unknownRate)!!.frameRate, 0.0)
        assertEquals(YouTubeMedia3QualitySelection(0, listOf(0)),
            youtubeMedia3ProfileChoice(listOf(listOf(unknownRate)), YouTubeVideoPreset(1080, 30, "avc")))
    }

    @Test fun `only decoder failures drop the profile`() {
        assertTrue(youtubeProfileDecoderFailure(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertTrue(youtubeProfileDecoderFailure(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertFalse(youtubeProfileDecoderFailure(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertFalse(youtubeProfileDecoderFailure(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW))
    }
}

package com.ambient.tv.ui.player

import androidx.media3.common.Format
import org.junit.Assert.assertEquals
import org.junit.Test

class Media3DiagnosticListenerTest {
    @Test fun formatSummaryHasCodecSizeRateAndBitrateOnly() {
        val video = Format.Builder().setId("track-secret").setSampleMimeType("video/hevc").setCodecs("hvc1.2.4.L153")
            .setWidth(3840).setHeight(2160).setFrameRate(23.976f).setAverageBitrate(20_000_000).build()
        assertEquals("mime=video/hevc codecs=hvc1.2.4.L153 size=3840x2160 fps=23.976 bitrate=20000000", media3FormatSummary(video))
        assertEquals("mime=-", media3FormatSummary(Format.Builder().build()))
    }
}

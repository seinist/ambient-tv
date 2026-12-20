package com.ambient.tv.ui.player

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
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
    @Test fun colorMetadataDistinguishesLimitedFromFullRangeAndHdr() {
        val limited = ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT709)
            .setColorRange(C.COLOR_RANGE_LIMITED).setColorTransfer(C.COLOR_TRANSFER_SDR)
            .setLumaBitdepth(8).setChromaBitdepth(8).build()
        assertEquals("color_space=BT709 range=limited transfer=SDR luma_bits=8 chroma_bits=8",
            media3ColorSummary(limited))
        val hdr = ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorRange(C.COLOR_RANGE_FULL).setColorTransfer(C.COLOR_TRANSFER_ST2084).build()
        assertEquals("color_space=BT2020 range=full transfer=PQ", media3ColorSummary(hdr))
        assertEquals("color_space=unknown range=unknown transfer=unknown", media3ColorSummary(ColorInfo.Builder().build()))
    }
}

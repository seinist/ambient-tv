package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class PlayerRateBadgeTest {
    @Test fun liveRateUsesLocaleAndIdentifiesEstimates() {
        assertEquals("23,9 fps", osdFpsLabel(23.94, locale = Locale.GERMANY))
        assertEquals("≈59.9 fps", osdFpsLabel(59.94, estimated = true, locale = Locale.US))
        assertEquals("0.0 fps", osdFpsLabel(0.0, locale = Locale.US))
        assertNull(osdFpsLabel(null))
        assertNull(osdFpsLabel(Double.NaN))
        assertNull(osdFpsLabel(Double.POSITIVE_INFINITY))
        assertNull(osdFpsLabel(-1.0))
    }

    @Test fun combinedCodecStripExtractsOnlyNominalFrameRates() {
        assertEquals(23.976, checkNotNull(osdNominalFps(listOf("1920×1080 · 23.976 fps · HEVC", "AAC"))), 0.0001)
        assertEquals(60.0, checkNotNull(osdNominalFps(listOf("60 FPS"))), 0.0001)
        assertNull(osdNominalFps(listOf("60 Hz", "SVP 24 → 60 fps", "128 kbps")))
        assertNull(osdNominalFps(listOf("NaN fps", "-1 fps", "0 fps")))
    }

    @Test fun videoRateIsTheStreamRateWrittenLikeTheSvpChip() {
        assertEquals("23.976 fps", osdVideoRateLabel(23.976023))
        assertEquals("25 fps", osdVideoRateLabel(25.0))
        assertEquals("29.97 fps", osdVideoRateLabel(29.97003))
        // The live measurement never replaces a known stream rate.
        assertEquals("25 fps", osdVideoRateLabel(25.0, measuredFps = 23.1))
        // Without a stream rate, a jittery measurement snaps to the standard rate.
        assertEquals("25 fps", osdVideoRateLabel(null, measuredFps = 24.83))
        assertEquals("23.976 fps", osdVideoRateLabel(null, measuredFps = 23.9))
        assertEquals("59.94 fps", osdVideoRateLabel(null, measuredFps = 59.7))
        // A measurement that fits no format (heavy drops) shows nothing rather than a jumping number.
        assertNull(osdVideoRateLabel(null, measuredFps = 17.2))
        assertNull(osdVideoRateLabel(null, measuredFps = null))
        assertNull(osdVideoRateLabel(Double.NaN, measuredFps = null))
    }
}

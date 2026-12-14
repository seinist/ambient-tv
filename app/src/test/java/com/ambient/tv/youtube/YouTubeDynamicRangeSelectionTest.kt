package com.ambient.tv.youtube

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeDynamicRangeSelectionTest {
    @Test fun mixedSelectionKeepsHdrOnAnHdrDisplay() {
        // 480p SDR, 720p SDR, 1440p HDR10, 2160p HDR10 in one adaptation set.
        val ranges = listOf(null, null, "hdr10", "hdr10")
        assertEquals(listOf(2, 3), youtubeSingleDynamicRange(ranges, setOf("hdr10", "hlg")))
    }

    @Test fun mixedSelectionKeepsSdrWhereTheDisplayCannotShowIt() {
        val ranges = listOf(null, "hdr10", null, "hdr10")
        assertEquals(listOf(0, 2), youtubeSingleDynamicRange(ranges, emptySet()))
        // HLG only on a display without HLG.
        assertEquals(listOf(0), youtubeSingleDynamicRange(listOf(null, "hlg"), setOf("hdr10")))
    }

    @Test fun singleRangeStaysUntouched() {
        assertEquals(listOf(0, 1, 2), youtubeSingleDynamicRange(listOf(null, null, null), setOf("hdr10")))
        assertEquals(listOf(0, 1), youtubeSingleDynamicRange(listOf("hdr10", "hdr10"), emptySet()))
    }

    @Test fun dynamicRangeFromColourInfoOrCodecString() {
        val pq = Format.Builder().setColorInfo(ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build()).build()
        assertEquals("hdr10", youtubeMedia3DynamicRange(pq))
        val hlg = Format.Builder().setColorInfo(ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_HLG).build()).build()
        assertEquals("hlg", youtubeMedia3DynamicRange(hlg))
        // No colour info yet (manifest only): the VP9 codec string tells it.
        assertEquals("hdr10", youtubeMedia3DynamicRange(Format.Builder().setCodecs("vp09.02.51.10.01.09.16.09.00").build()))
        assertNull(youtubeMedia3DynamicRange(Format.Builder().setCodecs("vp9").build()))
        assertNull(youtubeMedia3DynamicRange(Format.Builder().setCodecs("avc1.640028").build()))
    }
}

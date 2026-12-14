package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.SvpOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class MpvVoPassSummaryTest {
    @Test fun summarisesFreshPassesByAverageAndIgnoresRedraw() {
        val json = """{"fresh":[{"desc":"color \"conversion\"","last":1,"avg":1500000,"peak":2,"count":3,"samples":[]},""" +
            """{"desc":"scaling (lanczos)","last":1,"avg":4250000,"peak":2,"count":3,"samples":[]},""" +
            """{"desc":"CAS [RGB]","last":1,"avg":250000,"peak":2,"count":3,"samples":[]}],""" +
            """"redraw":[{"desc":"osd","last":1,"avg":9000000,"peak":2,"count":3,"samples":[]}]}"""
        assertEquals("total=6.00ms passes=3 top=scaling (lanczos):4.25;color \\\"conversion\\\":1.50",
            mpvVoPassSummary(json, top = 2))
        assertNull(mpvVoPassSummary(null))
        assertNull(mpvVoPassSummary("""{"fresh":[],"redraw":[]}"""))
        assertEquals(6.0, mpvVoFreshFrameMs(json)!!, 1e-9)
        assertNull(mpvVoFreshFrameMs("""{"fresh":[],"redraw":[]}"""))
    }

    @Test fun svpEngineShareIsTheBusyPartOfTheInterval() {
        assertNull(mpvSvpEngineShare(null, 1_000L, 5_000L))
        // 460 ms of engine work in 1 s.
        assertEquals(46.0, mpvSvpEngineShare(1_000L to 100_000L, 2_000L, 560_000L)!!, 1e-9)
        // Rebuilt engine: its counters start again.
        assertNull(mpvSvpEngineShare(1_000L to 900_000L, 2_000L, 10_000L))
        assertNull(mpvSvpEngineShare(1_000L to 0L, 1_000L, 10_000L))
    }

    @Test fun searchPerSourcePictureAndTheAutomaticProfileFallback() {
        assertNull(mpvSvpSearchMsPerPicture(null, 5_000L, 10L))
        // 2.24 s of search for 20 pictures: 112 ms each.
        assertEquals(112.0, mpvSvpSearchMsPerPicture(1_000_000L to 10L, 3_240_000L, 30L)!!, 1e-9)
        assertNull("reset", mpvSvpSearchMsPerPicture(3_240_000L to 30L, 100_000L, 2L))
        assertNull("no new pictures", mpvSvpSearchMsPerPicture(3_240_000L to 30L, 3_240_000L, 30L))
        assertTrue(svpSearchTooHeavy(112.0, 41.7))
        assertFalse(svpSearchTooHeavy(20.0, 41.7))
        assertFalse(svpSearchTooHeavy(null, 41.7))
        // Only an own analysis profile has a lighter preset analysis; not during the quality probe.
        val own = SvpOptions(block = 8, pel = 4, search = 3)
        assertTrue(svpAutoLightHelps(own, probing = false))
        assertFalse(svpAutoLightHelps(own, probing = true))
        assertFalse(svpAutoLightHelps(SvpOptions(), probing = false))
        assertFalse(svpProbeOptions(own).isCustom)
    }
}

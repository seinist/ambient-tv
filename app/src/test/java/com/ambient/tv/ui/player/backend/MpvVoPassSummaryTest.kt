package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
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
}

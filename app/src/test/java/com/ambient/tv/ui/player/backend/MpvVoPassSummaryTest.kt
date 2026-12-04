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
    }
}

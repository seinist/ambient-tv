package com.ambient.tv.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoungeVolumeReportTest {
    @Test
    fun `a step maps to the percentage whose request sets that same step`() {
        for (max in listOf(1, 15, 25, 30, 100)) {
            for (step in 0..max) {
                val percent = loungeVolumePercent(step, max)
                // The step YouTubeTvLink.setVolume takes for a phone's request.
                assertEquals("max=$max step=$step", step, (percent * max + 50) / 100)
            }
        }
        assertEquals(0, loungeVolumePercent(0, 15))
        assertEquals(100, loungeVolumePercent(15, 15))
    }

    @Test
    fun `out of range device values stay inside 0 to 100`() {
        assertEquals(0, loungeVolumePercent(-3, 15))
        assertEquals(100, loungeVolumePercent(40, 15))
        assertEquals(0, loungeVolumePercent(0, 0))
        assertEquals(100, loungeVolumePercent(1, 0))
    }

    @Test
    fun `the level is sent once and then only when it changes`() {
        val report = LoungeVolumeReport()
        assertEquals(40, report.next(40))
        assertNull(report.next(40))
        assertEquals(47, report.next(47))
        assertNull(report.next(47))
    }

    @Test
    fun `a new cast or a newly linked phone gets the unchanged level again`() {
        val report = LoungeVolumeReport()
        assertEquals(40, report.next(40))
        report.reset()
        assertEquals(40, report.next(40))
        report.repeat()
        assertEquals(40, report.next(40))
        assertNull(report.next(40))
    }

    @Test
    fun `an impossible level is never sent and does not consume a repeat`() {
        val report = LoungeVolumeReport()
        report.repeat()
        assertNull(report.next(-1))
        assertNull(report.next(101))
        assertEquals(10, report.next(10))
    }
}

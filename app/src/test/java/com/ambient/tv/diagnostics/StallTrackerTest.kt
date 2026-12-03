package com.ambient.tv.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StallTrackerTest {
    @Test fun aPromptAnswerIsNoStall() {
        val tracker = StallTracker(reportMs = 1_500)
        tracker.pinged(1_000)
        tracker.answered(1_010)
        assertTrue(tracker.idle)
        assertNull(tracker.check(1_500))
    }

    @Test fun aLongBlockIsReportedOnceThenItsEnd() {
        val tracker = StallTracker(reportMs = 1_500)
        tracker.pinged(0)
        assertNull(tracker.check(500))
        assertFalse(tracker.idle)
        assertEquals(StallTracker.Event.Stalled(1_500), tracker.check(1_500))
        assertNull(tracker.check(2_000))
        assertNull(tracker.check(3_000))
        tracker.answered(3_554)
        assertEquals(StallTracker.Event.Recovered(3_554), tracker.check(3_600))
        assertNull(tracker.check(4_000))
    }

    @Test fun aNewPingStartsFresh() {
        val tracker = StallTracker(reportMs = 1_000)
        tracker.pinged(0)
        tracker.check(1_200)
        tracker.answered(1_300)
        tracker.check(1_400)
        tracker.pinged(2_000)
        assertNull(tracker.check(2_500))
        assertEquals(StallTracker.Event.Stalled(1_000), tracker.check(3_000))
    }
}

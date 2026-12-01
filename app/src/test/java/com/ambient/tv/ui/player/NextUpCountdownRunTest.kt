package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NextUpCountdownRunTest {
    @Test fun ordinaryClockJitterNeverMakesTheBarJump() {
        // 10 s countdown: half-second samples and a late poll stay within one second of the bar.
        assertFalse(nextUpCountdownNeedsSnap(displayed = 0.80f, target = 0.75f, leadSeconds = 10))
        assertFalse(nextUpCountdownNeedsSnap(displayed = 0.70f, target = 0.75f, leadSeconds = 10))
        assertFalse(nextUpCountdownNeedsSnap(displayed = 0.75f, target = 0.75f, leadSeconds = 10))
    }

    @Test fun aStallOrSeekLargerThanOneSecondResynchronizes() {
        assertTrue(nextUpCountdownNeedsSnap(displayed = 0.50f, target = 0.75f, leadSeconds = 10))
        assertTrue(nextUpCountdownNeedsSnap(displayed = Float.NaN, target = 0.75f, leadSeconds = 10))
        // An invalid lead must not divide by zero.
        assertFalse(nextUpCountdownNeedsSnap(displayed = 0.5f, target = 0.5f, leadSeconds = 0))
    }

    @Test fun theBarReachesZeroExactlyWhenTheCountdownEnds() {
        assertEquals(7_500, nextUpCountdownRunMs(7_500L))
        assertEquals(1, nextUpCountdownRunMs(0L))
        assertEquals(1, nextUpCountdownRunMs(-20L))
        assertEquals(600_000, nextUpCountdownRunMs(Long.MAX_VALUE))
    }
}

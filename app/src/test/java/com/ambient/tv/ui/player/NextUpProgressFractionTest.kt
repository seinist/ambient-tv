package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class NextUpProgressFractionTest {
    @Test fun millisecondProgressIsNotRoundedToSeconds() {
        assertEquals(0.95f, nextUpProgressFraction(9_500L, 10), 0.0001f)
        assertEquals(0.925f, nextUpProgressFraction(9_250L, 10), 0.0001f)
    }
    @Test fun clampsAtBothEndsAndHandlesZeroWindow() {
        assertEquals(1f, nextUpProgressFraction(11_000L, 10), 0f)
        assertEquals(0f, nextUpProgressFraction(-1L, 10), 0f)
        assertEquals(0.5f, nextUpProgressFraction(500L, 0), 0f)
    }
}

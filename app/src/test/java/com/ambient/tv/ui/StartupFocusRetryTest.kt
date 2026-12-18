package com.ambient.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupFocusRetryTest {
    @Test
    fun retriesFastThenSlowlyWithoutEnd() {
        assertEquals(120L, startupFocusRetryDelayMs(0))
        assertEquals(80L, startupFocusRetryDelayMs(STARTUP_FOCUS_FAST_ATTEMPTS - 1))
        assertEquals(500L, startupFocusRetryDelayMs(STARTUP_FOCUS_FAST_ATTEMPTS))
        assertEquals(500L, startupFocusRetryDelayMs(10_000))
    }

    @Test
    fun recoversToAnyVisibleTileOnlyAfterTheFirstTries() {
        assertFalse(startupFocusShouldRecover(1))
        assertFalse(startupFocusShouldRecover(10))
        assertTrue(startupFocusShouldRecover(20))
        assertFalse(startupFocusShouldRecover(21))
        assertTrue(startupFocusShouldRecover(STARTUP_FOCUS_FAST_ATTEMPTS + 20))
    }
}

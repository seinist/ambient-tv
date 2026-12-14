package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class VlcRenderSampleWindowTest {
    @Test fun warmupAndContinuousWindowsKeepExistingTickCounts() {
        val window = VlcRenderSampleWindow(6)
        repeat(8) { assertNull(window.observe(1, it.toLong())) }
        assertEquals(6L, window.observe(1, 8L))
        repeat(5) { assertNull(window.observe(1, 9L + it)) }
        assertEquals(6L, window.observe(1, 14L))
        repeat(5) { assertNull(window.observe(1, 14L)) }
        assertEquals(0L, window.observe(1, 14L))
    }

    @Test fun shortTransitionCannotCombineCounterEpochs() {
        val window = VlcRenderSampleWindow(6)
        repeat(8) { assertNull(window.observe(1, it.toLong())) }
        repeat(8) { assertNull(window.observe(2, 1000L + it)) }
        assertEquals(6L, window.observe(2, 1008L))
    }

    @Test fun missingOrNegativeSamplesRestartWarmupAndMeasurement() {
        for (invalid in listOf(null, -1L)) {
            val window = VlcRenderSampleWindow(6)
            repeat(8) { assertNull(window.observe(1, it.toLong())) }
            assertNull(window.observe(1, invalid))
            repeat(8) { assertNull(window.observe(1, 100L + it)) }
            assertEquals(6L, window.observe(1, 108L))
        }
    }

    @Test fun counterDecreaseEvenAboveOriginalBaselineRestartsWindow() {
        val window = VlcRenderSampleWindow(6)
        repeat(8) { assertNull(window.observe(1, 10L * it)) }
        // 65 is still above the old baseline (20), but the epoch regressed.
        repeat(8) { assertNull(window.observe(1, 65L + it)) }
        assertEquals(6L, window.observe(1, 73L))
    }

    @Test fun explicitIneligibilityAndConfiguredDurationAreRespected() {
        val window = VlcRenderSampleWindow(2)
        repeat(4) { assertNull(window.observe(1, it.toLong())) }
        window.reset()
        repeat(4) { assertNull(window.observe(1, 100L + it)) }
        assertEquals(2L, window.observe(1, 104L))
        assertNull(window.observe(1, 105L))
        assertEquals(2L, window.observe(1, 106L))
    }
}

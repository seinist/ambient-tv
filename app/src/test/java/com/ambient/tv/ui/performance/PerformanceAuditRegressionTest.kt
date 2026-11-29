package com.ambient.tv.ui.performance

import com.ambient.tv.ui.player.performanceGraphCeiling
import org.junit.Assert.*
import org.junit.Test

class PerformanceAuditRegressionTest {
    @Test fun changingItemResetsManualAndAlwaysOverrides() {
        val state = PerformanceOsdSession()
        state.observeItem("a")
        state.setVisible(1, true)
        state.observeItem("a")
        assertTrue(state.visible(1))
        state.observeItem("b")
        assertFalse(state.visible(1))
        state.setVisible(2, false)
        state.observeItem("c")
        assertTrue(state.visible(2))
    }

    @Test fun utilizationGraphSupportsAutomaticScale() {
        assertEquals(100.0, performanceGraphCeiling(13.0, true, false), 0.0)
        assertEquals(20.0, performanceGraphCeiling(13.0, true, true), 0.0)
        assertEquals(50.0, performanceGraphCeiling(43.0, true, true), 0.0)
        assertEquals(100.0, performanceGraphCeiling(99.0, true, true), 0.0)
    }

    @Test fun smallerViewportsHaveFewerDetailsAndReserveTouchArea() {
        assertTrue(performanceHeightBudget(360, true) < performanceHeightBudget(360, false))
        assertTrue(performanceDetailRows(300, true) < performanceDetailRows(700, true))
        assertTrue(performanceDetailRows(300, true) < performanceDetailRows(300, false))
        assertEquals(0, performanceDetailRows(100, true))
    }
}

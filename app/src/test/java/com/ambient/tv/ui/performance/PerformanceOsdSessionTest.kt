package com.ambient.tv.ui.performance

import org.junit.Assert.*
import org.junit.Test

class PerformanceOsdSessionTest {
    @Test fun defaultsAndTemporaryOverride() {
        val session = PerformanceOsdSession()
        assertFalse(session.visible(0))
        assertFalse(session.visible(1))
        assertTrue(session.visible(2))
        session.setVisible(1, true)
        assertTrue(session.visible(1))
        assertFalse(session.visible(0))
        assertFalse(PerformanceOsdSession().visible(1))
        session.reset()
        assertFalse(session.visible(1))
        session.setVisible(2, false)
        assertFalse(session.visible(2))
        assertFalse(session.visible(1))
        session.reset()
        assertTrue(session.visible(2))
    }

    @Test fun modeChangedOutsidePlayerInvalidatesOldOverride() {
        val session = PerformanceOsdSession()
        session.setVisible(1, true, 2)
        assertTrue(session.visible(1, 2))
        assertFalse(session.visible(1, 4))
        session.setVisible(2, false, 5)
        assertFalse(session.visible(2, 5))
        assertTrue(session.visible(2, 7))
    }

    @Test fun unsupportedGraphUsesAppCpuWithoutChangingPreference() {
        assertEquals("app_cpu", performanceGraphSelection("gpu", basePerformanceGraphMetrics()))
        assertEquals("ram", performanceGraphSelection("ram", basePerformanceGraphMetrics()))
    }
}

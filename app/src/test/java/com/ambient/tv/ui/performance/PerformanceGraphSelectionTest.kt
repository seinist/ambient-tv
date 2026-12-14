package com.ambient.tv.ui.performance

import org.junit.Assert.assertEquals
import org.junit.Test

class PerformanceGraphSelectionTest {
    @Test fun dedicatedMetricIsOnlySelectedOnSupportingEngine() {
        val hardware = listOf("app_cpu", "gpu")
        assertEquals("app_cpu", performanceGraphSelection("stream:rtt", hardware))
        assertEquals("stream:rtt", performanceGraphSelection("stream:rtt", hardware + "stream:rtt"))
        assertEquals("gpu", performanceGraphSelection("gpu", hardware))
        assertEquals("app_cpu", performanceGraphSelection("invalid", hardware))
    }
}

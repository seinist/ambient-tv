package com.ambient.tv.ui.performance

import org.junit.Assert.*
import org.junit.Test

class PerformanceOsdCpuTest {
    @Test fun normalizesAcrossAvailableCores() {
        assertEquals(25.0, processCpuPercent(PerformanceCpuReading(1000, 100), PerformanceCpuReading(2000, 1100), 4)!!, 0.001)
    }
    @Test fun rejectsMissingOrResetCounters() {
        assertNull(processCpuPercent(null, PerformanceCpuReading(2000, 100), 4))
        assertNull(processCpuPercent(PerformanceCpuReading(1000, 100), PerformanceCpuReading(1000, 200), 4))
        assertNull(processCpuPercent(PerformanceCpuReading(1000, 100), PerformanceCpuReading(2000, 10), 4))
    }
}

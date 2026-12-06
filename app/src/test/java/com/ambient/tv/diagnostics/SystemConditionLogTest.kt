package com.ambient.tv.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemConditionLogTest {
    @Test fun thermalLineNamesTheStatusAndOptionalHeadroom() {
        assertEquals("Thermal status=severe headroom_10s=0.95", thermalLogLine(3, 0.95f))
        assertEquals("Thermal status=none", thermalLogLine(0, Float.NaN))
        assertEquals("Thermal status=status9", thermalLogLine(9, null))
    }

    @Test fun memoryTrimLineCarriesHeapAndSystemFigures() {
        assertEquals("Memory trim level=running_critical java=120/512 MB native=300 MB system_avail=400/7600 MB low=true",
            memoryTrimLogLine(15, 120, 512, 300, 400, 7600, true))
    }

    @Test fun detailedMemoryFiguresAreSeparateRatherThanAddedToHeap() {
        val line = memoryTrimLogLine(80, 120, 512, 300, 400, 7600, true,
            processPssKiB = 450_000, graphicsEstimateKiB = 17_000)
        assertEquals("Memory trim level=complete java=120/512 MB native=300 MB system_avail=400/7600 MB low=true process_pss_kib=450000 graphics_estimate_kib=17000", line)
    }

    @Test fun exitLineNamesEveryReasonAndFlattensTheDescription() {
        val line = processExitLogLine(0L, 3, 0, 100, 2048L * 1024, 4096L * 1024, "com.ambient.tv", "lmk\nkilled")
        assertTrue(line, line.contains("reason=low_memory status=0 importance=100 pss=2048 MB rss=4096 MB process=com.ambient.tv description=lmk killed"))
        assertEquals("freezer", exitReasonName(14))
        assertEquals("reason99", exitReasonName(99))
    }
}

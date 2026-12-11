package com.ambient.tv.ui.performance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class SvpLoadFormatTest {
    @Test fun formatsEngineShareAndRenderBudget() {
        val saved = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            assertEquals("running · Engine 46 %", formatSvpLoad("running", 46.2))
            assertEquals("starting", formatSvpLoad("starting", null))
            assertEquals("running · Engine 95 % · Search 112 / 42 ms · profile too heavy",
                formatSvpLoad("running", 95.0, 112.3, 41.7, "Search", "profile too heavy"))
            assertEquals("overload · Search 30 ms", formatSvpLoad("overload", null, 30.0, null))
            assertEquals("running", formatSvpLoad("running", null, Double.NaN, 41.7))
            assertEquals("16.5 / 16.7 ms", formatRenderGpu(16.52, 1000.0 / 60.0))
            assertEquals("4.0 ms", formatRenderGpu(4.0, null))
            assertNull(formatRenderGpu(null, 16.7))
            assertNull(formatRenderGpu(0.0, 16.7))
        } finally {
            Locale.setDefault(saved)
        }
    }
}

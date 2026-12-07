package com.ambient.tv.ui.common

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormatDurationTest {
    @Test fun germanAndEnglishKeepTheEstablishedCompactForm() {
        assertNull(formatDuration(0, Locale.GERMANY))
        assertEquals("30s", formatDuration(30_000, Locale.GERMANY))
        assertEquals("45min", formatDuration(45 * 60_000L, Locale.US))
        assertEquals("1h 5min", formatDuration(65 * 60_000L, Locale.GERMANY))
    }
}

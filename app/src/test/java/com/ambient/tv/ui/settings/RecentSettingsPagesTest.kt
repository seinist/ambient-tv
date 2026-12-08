package com.ambient.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentSettingsPagesTest {
    @Test
    fun newestFirstWithoutDuplicatesAndAtMostFour() {
        assertEquals(listOf("AUDIO", "SUBTITLES"), rememberRecentSettingsPage(listOf("SUBTITLES", "AUDIO"), "AUDIO"))
        assertEquals(listOf("E", "A", "B", "C"), rememberRecentSettingsPage(listOf("A", "B", "C", "D"), "E"))
    }

    @Test
    fun storedListIsReadBack() {
        assertEquals(listOf("A", "B"), parseRecentSettingsPages(" A, B ,A,,"))
        assertEquals(emptyList<String>(), parseRecentSettingsPages(""))
    }
}

package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingDescriptionStateTest {
    @Test fun focusMovingToTheNextRowKeepsTheNewText() {
        val state = SettingDescriptionState()
        val first = Any()
        val second = Any()
        assertFalse(state.used)
        state.show(first, "A")
        // Focus reaches the next row before the old one reports its loss.
        state.show(second, "B")
        state.clear(first)
        assertEquals("B", state.text)
        assertTrue(state.used)
    }

    @Test fun leavingToARowWithoutDescriptionClearsTheTextButKeepsTheField() {
        val state = SettingDescriptionState()
        val row = Any()
        state.show(row, "A")
        state.clear(row)
        assertNull(state.text)
        assertTrue(state.used)
    }

    @Test fun everyLevelShowsItsOwnAndLowerSettings() {
        assertTrue(SettingsLevel.SIMPLE.shows(SettingsLevel.SIMPLE))
        assertFalse(SettingsLevel.SIMPLE.shows(SettingsLevel.ADVANCED))
        assertTrue(SettingsLevel.ADVANCED.shows(SettingsLevel.SIMPLE))
        assertFalse(SettingsLevel.ADVANCED.shows(SettingsLevel.EXPERT))
        assertTrue(SettingsLevel.EXPERT.shows(SettingsLevel.EXPERT))
        // Unknown or missing choice: everything stays visible.
        assertEquals(SettingsLevel.EXPERT, SettingsLevel.fromKey(null))
    }
}

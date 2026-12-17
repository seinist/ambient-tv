package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VisualizerPresetHistoryTest {
    @Test
    fun popStepsBackThroughShownPresets() {
        val history = VisualizerPresetHistory()
        history.push("a")
        history.push("b")
        assertEquals("b", history.pop("c") { true })
        assertEquals("a", history.pop("b") { true })
        assertNull(history.pop("a") { true })
    }

    @Test
    fun popSkipsUnavailableAndCurrentEntries() {
        val history = VisualizerPresetHistory()
        listOf("a", "gone", "c").forEach(history::push)
        assertEquals("a", history.pop("c") { it != "gone" })
    }

    @Test
    fun pushIgnoresNullAndRepeatsAndKeepsLimit() {
        val history = VisualizerPresetHistory(limit = 2)
        history.push(null)
        history.push("a")
        history.push("a")
        history.push("b")
        history.push("c")
        assertEquals("c", history.pop(null) { true })
        assertEquals("b", history.pop(null) { true })
        assertNull(history.pop(null) { true })
    }

    @Test
    fun listPreviousWrapsAndStartsAtTheEndOutsideTheList() {
        val list = listOf("a", "b", "c")
        assertEquals("b", previousVisualizerPresetInList(list, "c") { it })
        assertEquals("c", previousVisualizerPresetInList(list, "a") { it })
        assertEquals("c", previousVisualizerPresetInList(list, "x") { it })
        assertEquals("c", previousVisualizerPresetInList(list, null) { it })
    }

    @Test
    fun listPreviousHasNothingBesideTheCurrentPreset() {
        assertNull(previousVisualizerPresetInList(listOf("a"), "a") { it })
        assertNull(previousVisualizerPresetInList(emptyList<String>(), "a") { it })
        assertEquals("a", previousVisualizerPresetInList(listOf("a"), "x") { it })
    }
}

package com.ambient.tv.companion

import org.junit.Assert.*
import org.junit.Test

class CompanionTouchSelectionTest {
    @Test fun onlyDigestIdentitiesAndBoundedVisualHintsAreAccepted() {
        val key = "0123456789abcdef".repeat(2) + "01234567"
        assertEquals(key, companionTouchGameKey(key))
        for (invalid in listOf(null, "", "/storage/game.rom", key.uppercase(), key + "0", key.dropLast(1))) {
            assertNull(companionTouchGameKey(invalid))
        }
        for (value in listOf("auto", "retropad", "hexen-classic", "classic-alt", "a".repeat(24))) {
            assertEquals(value, companionTouchVariantHint(value))
        }
        for (invalid in listOf(null, "", "a".repeat(25), "UPPER", "ä", "/game", "x:y", "a b", "a\n")) {
            assertNull(companionTouchVariantHint(invalid))
        }
    }

    @Test fun gameSelectionPrecedenceAndUnsupportedHintsAreDeterministic() {
        val allowed = setOf("modern", "classic", "hexen-modern", "hexen-classic")
        val choices = listOf(null, "", "auto", "retropad", "modern", "classic", "hexen-modern",
            "hexen-classic", "classic-alt", "a/b", "UPPER")
        val supported = allowed + setOf("auto", "retropad")
        for (local in choices) for (remote in choices) for (fallback in supported) {
            val expected = listOf(local, remote).firstOrNull { it in supported } ?: fallback
            assertEquals(expected, companionTouchSelection(local, remote, fallback, allowed))
        }
        assertEquals("auto", companionTouchSelection("auto", "hexen-modern", "retropad", allowed))
        assertEquals("modern", companionTouchSelection("classic-alt", "modern", "retropad", allowed))
        assertEquals("retropad", companionTouchSelection(null, "hexen-modern", "retropad", emptySet()))
    }
}

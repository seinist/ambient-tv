package com.ambient.tv.ui.games

import org.junit.Assert.*
import org.junit.Test

class GameHdrDisplayProbeTest {
    @Test fun activeModeNeverReenablesSystemDisabledHdrTypes() {
        assertEquals(setOf(2), gameEnabledHdrTypes(intArrayOf(2), intArrayOf(1, 2, 3, 4)))
        assertTrue(gameEnabledHdrTypes(intArrayOf(), intArrayOf(1, 2, 3, 4)).isEmpty())
    }

    @Test fun activeModeCanFurtherRestrictEnabledFormats() {
        assertEquals(setOf(3), gameEnabledHdrTypes(intArrayOf(1, 2, 3, 4), intArrayOf(3)))
        assertTrue(gameEnabledHdrTypes(intArrayOf(1, 2), intArrayOf(3, 4)).isEmpty())
        assertTrue(gameEnabledHdrTypes(intArrayOf(1, 2), intArrayOf()).isEmpty())
    }

    @Test fun olderAndroidRetainsSystemEnabledFormats() {
        assertEquals(setOf(1, 2, 4), gameEnabledHdrTypes(intArrayOf(4, 2, 1, 2), null))
        assertTrue(gameEnabledHdrTypes(intArrayOf(), null).isEmpty())
    }
}

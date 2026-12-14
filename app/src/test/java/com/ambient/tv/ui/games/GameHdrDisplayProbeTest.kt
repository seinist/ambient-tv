package com.ambient.tv.ui.games

import com.ambient.tv.ui.display.enabledHdrTypesForMode
import org.junit.Assert.*
import org.junit.Test

class GameHdrDisplayProbeTest {
    @Test fun activeModeNeverReenablesSystemDisabledHdrTypes() {
        assertEquals(setOf(2), enabledHdrTypesForMode(intArrayOf(2), intArrayOf(1, 2, 3, 4)))
        assertTrue(enabledHdrTypesForMode(intArrayOf(), intArrayOf(1, 2, 3, 4)).isEmpty())
    }

    @Test fun activeModeCanFurtherRestrictEnabledFormats() {
        assertEquals(setOf(3), enabledHdrTypesForMode(intArrayOf(1, 2, 3, 4), intArrayOf(3)))
        assertTrue(enabledHdrTypesForMode(intArrayOf(1, 2), intArrayOf(3, 4)).isEmpty())
        assertTrue(enabledHdrTypesForMode(intArrayOf(1, 2), intArrayOf()).isEmpty())
    }

    @Test fun allEnabledAndActiveModeCombinationsAreIntersections() {
        for (enabledMask in 0..15) for (modeMask in 0..15) {
            fun formats(mask: Int) = (1..4).filter { mask and (1 shl (it - 1)) != 0 }
            val enabled = formats(enabledMask)
            val mode = formats(modeMask)
            assertEquals(formats(enabledMask and modeMask).toSet(),
                enabledHdrTypesForMode(enabled.toIntArray(), mode.toIntArray()))
        }
    }

    @Test fun olderAndroidRetainsSystemEnabledFormats() {
        assertEquals(setOf(1, 2, 4), enabledHdrTypesForMode(intArrayOf(4, 2, 1, 2), null))
        assertTrue(enabledHdrTypesForMode(intArrayOf(), null).isEmpty())
    }
}

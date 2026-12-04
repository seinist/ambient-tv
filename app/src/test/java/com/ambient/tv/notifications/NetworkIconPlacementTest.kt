package com.ambient.tv.notifications

import com.ambient.tv.data.local.ClockSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkIconPlacementTest {
    private val before = ClockSettings.NETWORK_ICON_BEFORE
    private val after = ClockSettings.NETWORK_ICON_AFTER

    @Test fun onlyTheChosenSideDraws() {
        val right = ClockSettings(networkIcon = after)
        assertTrue(networkIconSlotActive(right, after, clockShown = true))
        assertFalse(networkIconSlotActive(right, before, clockShown = true))
        assertTrue(networkIconSlotActive(ClockSettings(), before, clockShown = true))
        assertFalse(networkIconSlotActive(ClockSettings(), after, clockShown = true))
    }

    @Test fun withoutAClockTheIconStaysInItsBeforeSlot() {
        val right = ClockSettings(networkIcon = after)
        assertTrue(networkIconSlotActive(right, before, clockShown = false))
        assertFalse(networkIconSlotActive(right, after, clockShown = false))
    }

    @Test fun unknownPlacementFromABackupFallsBackToBefore() =
        assertEquals(before, ClockSettings(networkIcon = "above").normalized().networkIcon)
}

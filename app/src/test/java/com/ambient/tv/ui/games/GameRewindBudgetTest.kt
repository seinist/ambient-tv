package com.ambient.tv.ui.games

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameRewindBudgetTest {
    private val mib = 1024L * 1024
    private val gib = 1024L * mib

    @Test fun budgetFollowsDeviceMemory() {
        assertEquals(64 * mib, gameRewindBudgetBytes(2 * gib))
        assertEquals(112 * mib, gameRewindBudgetBytes(4 * gib))
        assertEquals(160 * mib, gameRewindBudgetBytes(12 * gib))
    }

    @Test fun anN64StateFitsOnLargeDevicesButNotIn64Mib() {
        // Native: storage = total - 2 x state - overhead; the ring needs at least 2 x state.
        val n64State = 16_793_412L
        fun fits(total: Long) = total - 2 * n64State - 4096 >= 2 * n64State + 64 * 1024
        assertTrue(!fits(gameRewindBudgetBytes(2 * gib)))
        assertTrue(fits(gameRewindBudgetBytes(4 * gib)))
        assertTrue(fits(gameRewindBudgetBytes(8 * gib)))
    }
}

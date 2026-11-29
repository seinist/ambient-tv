package com.ambient.tv.ui.games

import org.junit.Assert.assertEquals
import org.junit.Test

class GameBrowseFocusIndexTest {
    @Test fun exactIdentityWinsAfterSortOrRecentReorder() {
        assertEquals(7, gameBrowseFocusIndex(10, 7, 2))
    }

    @Test fun removedGameFallsBackToItsClosestRemainingPosition() {
        assertEquals(4, gameBrowseFocusIndex(10, null, 4))
        assertEquals(2, gameBrowseFocusIndex(3, null, 9))
        assertEquals(0, gameBrowseFocusIndex(3, null, null))
        assertEquals(-1, gameBrowseFocusIndex(0, null, 9))
    }
}

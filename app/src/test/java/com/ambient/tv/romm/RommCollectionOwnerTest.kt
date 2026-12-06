package com.ambient.tv.romm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RommCollectionOwnerTest {
    @Test fun numericIdsAreAuthoritativeEvenWhenNamesDiffer() {
        assertTrue(rommCollectionBelongsToUser(7, "Anna", 7, ""))
        assertTrue(rommCollectionBelongsToUser(7, "Anna", 7, "anna"))
        assertFalse(rommCollectionBelongsToUser(7, "Anna", 8, "Anna"))
    }

    @Test fun olderServersRequireExactNonblankOwnerName() {
        assertTrue(rommCollectionBelongsToUser(7, "Anna", 0, "Anna"))
        assertTrue(rommCollectionBelongsToUser(0, "Anna", 7, "Anna"))
        assertTrue(rommCollectionBelongsToUser(0, "Anna", 0, "Anna"))
        assertFalse(rommCollectionBelongsToUser(7, "Anna", 0, "anna"))
        assertFalse(rommCollectionBelongsToUser(0, "Anna", 7, "anna"))
        assertFalse(rommCollectionBelongsToUser(0, "", 0, ""))
        assertFalse(rommCollectionBelongsToUser(7, "  ", 0, "  "))
        assertFalse(rommCollectionBelongsToUser(0, "Anna", 0, "Anna "))
    }

    @Test fun malformedNegativeIdsCannotEstablishOwnership() {
        assertFalse(rommCollectionBelongsToUser(-1, "Anna", -1, "Anna"))
        assertFalse(rommCollectionBelongsToUser(-1, "Anna", 0, "Anna"))
        assertFalse(rommCollectionBelongsToUser(0, "Anna", -1, "Anna"))
    }
}

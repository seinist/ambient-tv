package com.ambient.tv.romm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class RommCollectionOwnerTest {
    @Test fun numericIdsAreAuthoritativeEvenWhenNamesDiffer() {
        assertEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(7, "Anna", 7, ""))
        assertEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(7, "Anna", 7, "anna"))
        assertNotEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(7, "Anna", 8, "Anna"))
    }

    @Test fun olderServersRequireExactNonblankOwnerName() {
        assertEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(7, "Anna", 0, "Anna"))
        assertEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(0, "Anna", 7, "Anna"))
        assertEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(0, "Anna", 0, "Anna"))
        assertNotEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(7, "Anna", 0, "anna"))
        assertNotEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(0, "Anna", 7, "anna"))
        assertNotEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(0, "", 0, ""))
        assertNotEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(7, "  ", 0, "  "))
        assertNotEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(0, "Anna", 0, "Anna "))
    }

    @Test fun missingEvidenceIsDistinguishedFromVerifiedForeignOwnership() {
        assertEquals(RommCollectionOwnership.UNKNOWN, rommCollectionOwnership(0, "", 0, ""))
        assertEquals(RommCollectionOwnership.UNKNOWN, rommCollectionOwnership(1, "Anna", 0, ""))
        assertEquals(RommCollectionOwnership.UNKNOWN, rommCollectionOwnership(-1, "Anna", 0, "Anna"))
        assertEquals(RommCollectionOwnership.FOREIGN, rommCollectionOwnership(1, "Anna", 2, "Anna"))
        assertEquals(RommCollectionOwnership.FOREIGN, rommCollectionOwnership(0, "Anna", 0, "anna"))
    }

    @Test fun malformedNegativeIdsCannotEstablishOwnership() {
        assertNotEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(-1, "Anna", -1, "Anna"))
        assertNotEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(-1, "Anna", 0, "Anna"))
        assertNotEquals(RommCollectionOwnership.OWNED, rommCollectionOwnership(0, "Anna", -1, "Anna"))
    }
}

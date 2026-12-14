package com.ambient.tv.data.browse

import com.ambient.tv.ui.games.GameNativeSessionGate
import org.junit.Assert.*
import org.junit.Test

class BrowseSessionLeasesTest {
    @Test fun overlappingGenerationsAndKindsRetireIndependently() {
        var changes = 0
        val leases = BrowseSessionLeases { changes++ }
        val game = leases.acquire(BrowseSessionKind.LOCAL_GAME)
        val old = leases.acquire(BrowseSessionKind.MOONLIGHT)
        val next = leases.acquire(BrowseSessionKind.MOONLIGHT)
        assertEquals(2, changes)
        assertTrue(leases.active)
        old.close()
        old.close()
        game.close()
        assertTrue(leases.active(BrowseSessionKind.MOONLIGHT))
        assertFalse(leases.active(BrowseSessionKind.LOCAL_GAME))
        next.close()
        assertFalse(leases.active)
        assertEquals(4, changes)
    }

    @Test fun nativeGameReservationHoldsLeaseUntilConfirmedTeardown() {
        val leases = BrowseSessionLeases {}
        val gate = GameNativeSessionGate(1) { leases.acquire(BrowseSessionKind.LOCAL_GAME) }
        val first = gate.tryOpen()!!
        assertTrue(leases.active)
        assertNull(gate.tryOpen())
        assertTrue(runCatching { gate.awaitClosed() }.isFailure)
        assertTrue(leases.active)
        first.complete(Unit)
        assertFalse(leases.active)
        val next = gate.tryOpen()!!
        assertTrue(leases.active)
        first.complete(Unit)
        assertTrue(leases.active)
        next.completeExceptionally(IllegalStateException("destroy failed"))
        assertTrue(leases.active)
        assertNull(gate.tryOpen())
    }
}

package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightCatalogFlightTest {
    private val host = MoonlightHost("host", "2001:db8::1", 47989, "PC:main")

    @Test fun forceIntentCannotJoinOrdinaryProofFlight() {
        assertNotEquals(moonlightCatalogFlightKey(host, "peer", true),
            moonlightCatalogFlightKey(host, "peer", false))
        assertEquals(moonlightCatalogFlightKey(host, "peer", true),
            moonlightCatalogFlightKey(host.copy(), "peer", true))
    }

    @Test fun distinctProofGuaranteesCannotJoinWeakerFlights() {
        val ordinary = moonlightCatalogFlightKey(host, "peer", false)
        val renew = moonlightCatalogFlightKey(host, "peer", false, renew = true)
        val strict = moonlightCatalogFlightKey(host, "peer", false, renew = true, strict = true)
        val force = moonlightCatalogFlightKey(host, "peer", true)
        assertEquals(4, setOf(ordinary, renew, strict, force).size)
        assertEquals(force, moonlightCatalogFlightKey(host, "peer", true, renew = true, strict = true))
    }

    @Test fun renderedSettingsHostCannotActOnReplacementOrDisabledHost() {
        val lock = Any()
        var configured = listOf(host.copy())
        var enabled = true
        var calls = 0
        fun act() = withConfiguredMoonlightHost(lock, host, { configured }, { enabled }) {
            assertTrue(Thread.holdsLock(lock))
            ++calls
        }
        assertEquals(1, act())
        configured = listOf(host.copy(host = "2001:db8::2"))
        assertNull(act())
        configured = listOf(host.copy(name = "Replacement"))
        assertNull(act())
        configured = emptyList()
        assertNull(act())
        configured = listOf(host)
        enabled = false
        assertNull(act())
        assertEquals(1, calls)
    }

    @Test fun pairingOwnerRejectsChangedProfileEpochAndRemovedHost() {
        val lock = Any()
        val owner = MoonlightPairingOwner(host, 7L)
        var current: MoonlightHost? = host.copy()
        var epoch = 7L
        var commits = 0
        fun commit() = withMoonlightPairingOwner(lock, owner, { current }, { epoch }) {
            assertTrue(Thread.holdsLock(lock))
            ++commits
        }
        assertEquals(1, commit())
        current = host.copy(host = "2001:db8::2")
        assertThrows(SecurityException::class.java) { commit() }
        current = host
        epoch++
        assertThrows(SecurityException::class.java) { commit() }
        current = null
        assertThrows(SecurityException::class.java) { commit() }
        assertEquals(1, commits)
    }

    @Test fun queuedBrowseOwnerCannotAdoptRepairedOrReconfiguredHost() {
        val owner = MoonlightBrowseOwner(host, "peer")
        assertTrue(owner.matches(host.copy(), "peer"))
        assertFalse(owner.matches(host, null))
        assertFalse(owner.matches(host, "new"))
        for (replacement in listOf(host.copy(id = "other"), host.copy(host = "2001:db8::2"),
            host.copy(port = 47990), host.copy(name = "PC:new"), host.copy(macAddress = "01:02:03:04:05:06"))) {
            assertFalse(owner.matches(replacement, "peer"))
            assertFalse(owner.matches(replacement, "new"))
        }
    }

    @Test fun bothResourcesAreBoundToEveryCapturedHostFieldAndPeer() {
        for (replacement in listOf(host.copy(id = "other"), host.copy(host = "2001:db8::2"),
            host.copy(port = 47990), host.copy(name = "PC:new"), host.copy(macAddress = "01:02:03:04:05:06"))) {
            assertNotEquals(moonlightCatalogFlightKey(host, "peer", false),
                moonlightCatalogFlightKey(replacement, "peer", false))
            assertNotEquals(moonlightArtworkFlightKey(host, "peer", 7),
                moonlightArtworkFlightKey(replacement, "peer", 7))
        }
        assertNotEquals(moonlightCatalogFlightKey(host, "peer", false),
            moonlightCatalogFlightKey(host, "new", false))
        assertNotEquals(moonlightArtworkFlightKey(host, "peer", 7),
            moonlightArtworkFlightKey(host, "new", 7))
        assertNotEquals(moonlightArtworkFlightKey(host, "peer", 7),
            moonlightArtworkFlightKey(host, "peer", 8))
        assertNotEquals(moonlightArtworkFlightKey(host, "peer", 7),
            moonlightCatalogFlightKey(host, "peer", false))
    }
}

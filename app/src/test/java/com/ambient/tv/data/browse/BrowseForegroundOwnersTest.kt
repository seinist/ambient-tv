package com.ambient.tv.data.browse

import org.junit.Assert.*
import org.junit.Test

class BrowseForegroundOwnersTest {
    @Test fun oldActivityStopDoesNotReleaseReplacement() {
        val transitions = mutableListOf<Boolean>()
        val owners = BrowseForegroundOwners { transitions += it }
        val old = owners.acquire()
        val replacement = owners.acquire()
        assertEquals(listOf(true), transitions)
        old.close()
        old.close()
        assertEquals(listOf(true), transitions)
        replacement.close()
        replacement.close()
        assertEquals(listOf(true, false), transitions)
    }

    @Test fun repeatedLifecycleGenerationsDoNotLeakOrCloseNewOwners() {
        val transitions = mutableListOf<Boolean>()
        val owners = BrowseForegroundOwners { transitions += it }
        repeat(1_000) {
            val first = owners.acquire()
            val second = owners.acquire()
            second.close()
            first.close()
            val next = owners.acquire()
            first.close()
            second.close()
            assertEquals(true, transitions.last())
            next.close()
        }
        assertEquals(List(4_000) { it % 2 == 0 }, transitions)
    }

    @Test fun overlappingIndependentActivitiesOnlyPublishBoundaryTransitions() {
        val transitions = mutableListOf<Boolean>()
        val owners = BrowseForegroundOwners { transitions += it }
        val leases = List(100) { owners.acquire() }
        leases.shuffled(kotlin.random.Random(42)).dropLast(1).forEach { it.close() }
        assertEquals(listOf(true), transitions)
        leases.forEach { it.close() }
        assertEquals(listOf(true, false), transitions)
    }
}

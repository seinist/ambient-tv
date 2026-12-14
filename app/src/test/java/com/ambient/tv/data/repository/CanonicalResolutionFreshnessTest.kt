package com.ambient.tv.data.repository

import com.ambient.tv.ui.performance.MemoryReclaimRegistry
import org.junit.Assert.*
import org.junit.Test

class CanonicalResolutionFreshnessTest {
    @Test fun boundedHintsKeepRecentKeysAndExpireAfterClockChanges() {
        var clock = 100L
        val memory = MemoryReclaimRegistry { clock }
        val cache = CanonicalResolutionFreshness(3, { clock }, memory)
        listOf("a", "b", "c").forEach(cache::mark)
        assertTrue(cache.isFresh("a", 100))
        cache.mark("d")
        assertFalse(cache.isFresh("b", 100))
        assertTrue(cache.isFresh("a", 100))
        clock += 101
        assertFalse(cache.isFresh("a", 100))
        cache.mark("new")
        clock--
        assertFalse(cache.isFresh("new", 100))
    }

    @Test fun criticalPressureOnlyInvalidatesHintsAndNewHintsCanBeAdmitted() {
        var clock = 0L
        val memory = MemoryReclaimRegistry { clock }
        val cache = CanonicalResolutionFreshness(8, { clock }, memory)
        cache.mark("one")
        memory.onTrim(10)
        assertTrue(cache.isFresh("one", 100))
        memory.onTrim(80)
        assertFalse(cache.isFresh("one", 100))
        cache.mark("two")
        memory.onTrim(80)
        assertTrue(cache.isFresh("two", 100))
        cache.remove("two")
        assertFalse(cache.isFresh("two", 100))
        cache.mark("three")
        cache.clear()
        assertFalse(cache.isFresh("three", 100))
    }
}

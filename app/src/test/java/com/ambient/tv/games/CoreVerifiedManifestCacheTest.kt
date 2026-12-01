package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test

class CoreVerifiedManifestCacheTest {
    @Test fun accessOrderAndByteBudgetBothEvict() {
        val cache = CoreVerifiedManifestCache<String>(2, 10)
        cache.put("a", "A", 4)
        cache.put("b", "B", 4)
        assertEquals("A", cache["a"])
        cache.put("c", "C", 4)
        assertNull(cache["b"])
        assertEquals("A", cache["a"])
        assertEquals("C", cache["c"])
        cache.put("a", "AA", 8)
        assertNull(cache["c"])
        assertEquals("AA", cache["a"])
    }

    @Test fun oversizedEntriesAreNotRetainedAndClearResetsBudget() {
        val cache = CoreVerifiedManifestCache<String>(2, 10)
        cache.put("a", "A", 4)
        cache.put("a", "oversized", 11)
        assertNull(cache["a"])
        cache.put("b", "B", 10)
        assertEquals("B", cache["b"])
        cache.clear()
        assertNull(cache["b"])
        cache.put("c", "C", 5)
        cache.put("d", "D", 5)
        assertEquals("C", cache["c"])
        assertEquals("D", cache["d"])
        cache.put("d", "d", 2)
        cache.put("e", "E", 8)
        assertNull(cache["c"])
        assertEquals("d", cache["d"])
        assertEquals("E", cache["e"])
    }
}

package com.ambient.tv.games.metadata

import org.junit.Assert.*
import org.junit.Test

class GameSidecarListingCacheTest {
    @Test fun evictsByEntryBudgetAndUpdatesAccessOrder() {
        val cache = GameSidecarListingCache<Int>(3, 5)
        val pair = mapOf("a" to 1, "b" to 2)
        cache.put("first", pair)
        cache.put("second", pair)
        assertEquals(pair, cache["first"])
        cache.put("third", pair)
        assertNull(cache["second"])
        assertEquals(pair, cache["first"])
        assertEquals(pair, cache["third"])
    }

    @Test fun boundsEmptyListingsAndReplacements() {
        val cache = GameSidecarListingCache<Int>(2, 3)
        cache.put("a", emptyMap())
        cache.put("b", emptyMap())
        cache.put("c", emptyMap())
        assertNull(cache["a"])
        cache.put("b", mapOf("x" to 1, "y" to 2, "z" to 3))
        cache.put("c", mapOf("x" to 1))
        assertNull(cache["b"])
        assertEquals(mapOf("x" to 1), cache["c"])
        cache.put("c", (0..3).associate { it.toString() to it })
        assertNull(cache["c"])
    }
}

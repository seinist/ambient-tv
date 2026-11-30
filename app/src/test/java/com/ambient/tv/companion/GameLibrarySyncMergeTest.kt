package com.ambient.tv.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class GameLibrarySyncMergeTest {
    private data class Row(val key: Int, val id: String, val data: Int)

    @Test fun keyedMergeMatchesStableReferenceAcrossLimitsAndOverwriteModes() {
        val random = java.util.Random(594L)
        repeat(2000) {
            val existing = List(random.nextInt(80)) { Row(random.nextInt(100), "old-$it", it) }
            val incoming = List(random.nextInt(100)) { Row(random.nextInt(100), "new-$it", -it) }
            val limit = random.nextInt(100)
            val overwrite = random.nextBoolean()
            val expected = existing.take(limit).toMutableList()
            for (row in incoming) {
                val index = expected.indexOfFirst { it.key == row.key }
                if (index >= 0) {
                    if (overwrite) expected[index] = row.copy(id = expected[index].id)
                } else if (expected.size < limit) expected += row
            }
            assertEquals(expected, GameLibrarySyncMerge.merge(existing, incoming, limit, Row::key, overwrite,
                replace = { old, next -> next.copy(id = old.id) }))
        }
    }

    @Test fun largeMergeComputesEachKeyOnceAndStillReplacesAtCapacity() {
        val existing = (0 until 5000).map { Row(it, "old-$it", it) }
        var keyCalls = 0
        val merged = GameLibrarySyncMerge.merge(existing,
            (0 until 1000).map { Row(it, "new-$it", -it) }, 5000,
            { keyCalls++; it.key }, true)
        assertEquals(6000, keyCalls)
        assertEquals(5000, merged.size)
        assertEquals(-999, merged[999].data)
        assertEquals(existing[1000], merged[1000])
    }

    @Test fun generatedIdsAreReservedAndAmbiguousSourceIdsAreExcluded() {
        val used = mutableSetOf("id", "remote", "remote-1")
        repeat(500) {
            assertEquals("remote-${it + 2}", GameLibrarySyncMerge.reserveId("id", "remote", used))
        }
        assertEquals("new", GameLibrarySyncMerge.reserveId("new", "remote", used))
        assertEquals(setOf("c"), GameLibrarySyncMerge.uniqueIds(
            listOf("a", "b", "a", "c", "", "b", "a")) { it })
    }
}

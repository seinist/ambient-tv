package com.ambient.tv.games.metadata

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class GameMetadataProviderBudgetTest {
    @Test fun zeroBudgetDoesNotStartRecordEnumeration() {
        val records = sequence<Int> { error("must not enumerate") }
        assertTrue(boundedGameMetadataResults(records, 0, 3) { listOf(it) }.isEmpty())
        assertTrue(boundedGameMetadataResults(records, 3, 0) { listOf(it) }.isEmpty())
    }

    @Test fun rejectedRecordsUseScanBudgetButNotResultBudget() {
        val visited = mutableListOf<Int>()
        val result = boundedGameMetadataResults((0..1000).asSequence(), 512, 24) {
            visited.add(it)
            if (it >= 480) listOf(it) else emptyList()
        }
        assertEquals((480..503).toList(), result)
        assertEquals((0..503).toList(), visited)
    }

    @Test fun scanAndResultBoundsStopEnumerationWithoutExtraPull() {
        var pulled = 0
        val records = generateSequence(0) { it + 1 }.map { pulled++; it }
        assertEquals(emptyList<Int>(), boundedGameMetadataResults(records, 512, 24) { emptyList<Int>() })
        assertEquals(512, pulled)
        pulled = 0
        assertEquals((0..29).toList(), boundedGameMetadataResults(records, 512, 30) { n ->
            if (n == 0) (0..24).toList() else (25..100).toList()
        })
        assertEquals(2, pulled)
    }

    @Test fun matchesEagerReferenceAcrossSeededScanAndResultBudgets() {
        val random = Random(594)
        repeat(5_000) {
            val rows = List(random.nextInt(0, 800)) { row ->
                List(random.nextInt(0, 12)) { column -> row * 100 + column }
            }
            val scan = random.nextInt(0, 513)
            val limit = random.nextInt(0, 31)
            val expected = rows.take(scan).flatten().take(limit)
            var visited = 0
            val actual = boundedGameMetadataResults(rows.asSequence(), scan, limit) { visited++; it }
            assertEquals(expected, actual)
            assertTrue(visited <= minOf(scan, rows.size))
            if (limit == 0) assertEquals(0, visited)
        }
    }
}

package com.ambient.tv.ui.search

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StableTopMatchesTest {
    private data class Entry(val title: String, val id: Int)
    private val comparator = compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) { it.title }

    @Test fun matchesStableFullSortAcrossSizesAndUnicodeTies() {
        for (size in listOf(0, 1, 59, 60, 61, 100, 255, 256, 257, 1000, 10000)) {
            for (seed in 0..15) {
                val random = Random(seed)
                val entries = List(size) {
                    Entry(listOf("Game", "gAME", "Äpfel", "äPFEL", "İ", "i", "Σ", "ς", "Rocket", "Zebra")[random.nextInt(10)] + random.nextInt(300), it)
                }
                for (limit in listOf(0, 1, 7, 60, 100)) {
                    assertEquals("size=$size seed=$seed limit=$limit",
                        entries.sortedWith(comparator).take(limit),
                        entries.asSequence().stableTopMatches(limit, comparator))
                }
            }
        }
    }

    @Test fun tiesAtCutoffRetainEncounterOrder() {
        val entries = List(1000) { Entry(if (it % 2 == 0) "same" else "SAME", it) }
        assertEquals(entries.take(60), entries.asSequence().stableTopMatches(60, comparator))
    }

    @Test fun zeroLimitDoesNotConsumeSequence() {
        val entries = sequence<Entry> { error("must not consume sequence") }
        assertTrue(entries.stableTopMatches(0, comparator).isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeLimitIsRejected() {
        emptySequence<Entry>().stableTopMatches(-1, comparator)
    }
}

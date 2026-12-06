package com.ambient.tv.ui.games

import org.junit.Assert.assertEquals
import org.junit.Test

class GameBrowseFocusIndexTest {
    @Test fun exactIdentityWinsAfterSortOrRecentReorder() {
        assertEquals(7, gameBrowseFocusIndex(10, 7, 2))
    }

    @Test fun removedGameFallsBackToItsClosestRemainingPosition() {
        assertEquals(4, gameBrowseFocusIndex(10, null, 4))
        assertEquals(2, gameBrowseFocusIndex(3, null, 9))
        assertEquals(0, gameBrowseFocusIndex(3, null, null))
        assertEquals(-1, gameBrowseFocusIndex(0, null, 9))
    }

    @Test fun indexesPreserveFirstAndLastOccurrenceContracts() {
        data class Item(val id: String, val letter: Char)
        val items = listOf(Item("same", 'B'), Item("second", 'A'), Item("same", 'B'), Item("third", '#'))
        val positions = gameBrowsePositionIndex(items) { it.id }
        assertEquals(items.mapIndexed { i, item -> item.id to i }.toMap(), positions)
        val alphabet = gameBrowseAlphabetIndex(items) { it.letter }
        assertEquals(items.map { it.letter }.distinct(), alphabet.keys.toList())
        for (letter in alphabet.keys) assertEquals(items.indexOfFirst { it.letter == letter }, alphabet[letter])
        assertEquals(items[0], gameBrowseFocusedItem(items, positions, "same") { it.id })
        assertEquals(items[1], gameBrowseFocusedItem(items, positions, "second") { it.id })
        assertEquals(null, gameBrowseFocusedItem(items, positions, "missing") { it.id })
        val unique = items.distinctBy { it.id }
        assertEquals(unique[1], gameBrowseFocusedItem(unique, gameBrowsePositionIndex(unique) { it.id }, "second") { it.id })
        assertEquals(null, gameBrowseFocusedItem(unique, null, null) { it.id })
    }
    @org.junit.Test fun preparedNavigationMatchesLegacyOrderFocusAlphabetAndRatio() {
        val games = List(1_000) { n ->
            com.ambient.tv.games.library.GameLibraryBrowseIndexEntry(
                (n % 993).toString(), "snes", if (n % 7 == 0) "1" else "${('A'.code + n % 26).toChar()}$n",
                "$n.sfc", false, null, null, if (n % 2 == 0) .55f else 1.4f,
            )
        }
        val prepared = gameBrowseNavigationIndex(games, "snes")
        org.junit.Assert.assertEquals(games.map { it.fileId }, prepared.ids)
        org.junit.Assert.assertEquals(gameBrowsePositionIndex(games) { it.fileId }, prepared.positions)
        org.junit.Assert.assertEquals(gameBrowseAlphabetIndex(games) { com.ambient.tv.games.library.gameIndexLetter(it.title) }, prepared.alphabet)
        org.junit.Assert.assertEquals(games.map { it.coverAspectRatio }.sorted()[games.size / 2], prepared.previewRatio, 0f)
        org.junit.Assert.assertEquals(prepared.previewRatio, gameBrowseMedianRatio(games, "snes"), 0f)
        org.junit.Assert.assertEquals(1.4f, gameBrowseNavigationIndex(emptyList(), "snes").previewRatio, .001f)
        var cancelled = false
        try { gameBrowseNavigationIndex(games, "snes") { throw kotlinx.coroutines.CancellationException("obsolete") } }
        catch (_: kotlinx.coroutines.CancellationException) { cancelled = true }
        org.junit.Assert.assertTrue(cancelled)
    }


    @Test fun retainedOrderMatchesLegacyIncludingDuplicateAndRemovedIds() {
        val rng = kotlin.random.Random(769)
        fun item(id: Int, title: String) = com.ambient.tv.games.library.GameLibraryBrowseIndexEntry(
            id.toString(), "snes", title, "$id.sfc", false, null, null, 1.4f,
        )
        repeat(500) {
            val previous = List(rng.nextInt(100)) { item(rng.nextInt(70), "old") }
            val current = List(rng.nextInt(100)) { item(rng.nextInt(70), "new$it") }
            val remaining = current.associateByTo(LinkedHashMap()) { it.fileId }
            val expected = if (previous.isEmpty()) current else buildList {
                previous.forEach { remaining.remove(it.fileId)?.let(::add) }
                addAll(remaining.values)
            }
            assertEquals(expected, retainGameBrowseOrder(previous, current))
        }
    }

    @Test fun retainedOrderChecksCancellationDuringAllThreePasses() {
        val current = List(1024) { n -> com.ambient.tv.games.library.GameLibraryBrowseIndexEntry(
            n.toString(), "snes", "Title", "$n.sfc", false, null, null, 1.4f,
        ) }
        val previous = current.take(512).reversed()
        val expected = previous + current.drop(512)
        val count = java.util.concurrent.atomic.AtomicInteger()
        assertEquals(expected, retainGameBrowseOrder(previous, current) { count.incrementAndGet() })
        org.junit.Assert.assertTrue(count.get() >= 9)
        for (limit in 1..count.get()) {
            var checks = 0
            try {
                retainGameBrowseOrder(previous, current) {
                    if (++checks == limit) throw kotlinx.coroutines.CancellationException("obsolete")
                }
                org.junit.Assert.fail("Expected cancellation at checkpoint $limit")
            } catch (_: kotlinx.coroutines.CancellationException) {
                assertEquals(limit, checks)
            }
        }
        org.junit.Assert.assertSame(current, retainGameBrowseOrder(emptyList(), current))
    }
}

package com.ambient.tv.games.library

import org.junit.Assert.*
import org.junit.Test

class GameLibraryBrowseWindowTest {
    private fun card(id: Int) = GameLibraryBrowseCard(id.toString(), "snes", "Title $id",
        "game$id.sfc", false, null, "cover$id", "backdrop$id", null, 1.4f)
    private fun entry(id: Int) = GameLibraryBrowseIndexEntry(id.toString(), "snes", "Title $id",
        "game$id.sfc", false, null, null, 1.4f)

    @Test fun initialWindowPrefersStillPresentActiveIdsAndNeverTruncatesIdentityIndex() {
        val entries = List(100_000, ::entry)
        val seed = initialGameBrowseWindowIds(entries, listOf("99999", "12345", "missing", "99999"), 4)
        assertEquals(listOf("99999", "12345", "0", "1"), seed)
        assertEquals(100_000, entries.size)
        assertEquals(96, initialGameBrowseWindowIds(entries, emptyList()).size)
    }

    @Test fun duplicateLeasesAndLruKeepActiveCardsAndBoundInactiveRetention() {
        val window = GameLibraryBrowseWindow((0 until 3).map(::card), inactiveLimit = 3)
        val first = window.acquire("0")
        val duplicate = window.acquire("0")
        val other = window.acquire("99")
        assertEquals(listOf("0", "99"), window.activeIds())
        assertEquals(listOf("99"), window.missing(listOf("0", "99", "100")))
        window.install(listOf(card(99)) + (3 until 100).map(::card))
        assertEquals(5, window.retainedCount)
        assertNotNull(window.current("0"))
        assertNotNull(window.current("99"))
        first.close()
        first.close()
        assertTrue("0" in window.activeIds())
        duplicate.close()
        other.close()
        assertTrue(window.activeIds().isEmpty())
        assertEquals(3, window.retainedCount)
        assertTrue(window.missing(listOf("999")).isEmpty())
    }

    @Test fun separateSnapshotsCannotReuseIncompatiblePresentation() {
        val old = GameLibraryBrowseWindow(listOf(card(1)))
        val newer = card(1).copy(coverPath = "changed", favorite = true)
        val next = GameLibraryBrowseWindow(listOf(newer))
        assertEquals("cover1", old.current("1")?.coverPath)
        assertEquals("changed", next.current("1")?.coverPath)
        assertTrue(entry(1).matches(card(1)))
        assertTrue(entry(1).matches(card(1).copy(coverPath = "new")))
        assertFalse(entry(1).matches(newer))
    }
    @Test fun memoryPressureRetiresOnlyInactiveCardsAndBoundsLateResults() {
        var clock = 0L
        val memory = com.ambient.tv.ui.performance.MemoryReclaimRegistry { clock }
        val window = GameLibraryBrowseWindow((0 until 96).map(::card), memory = memory)
        val visible = window.acquire("0")
        val duplicate = window.acquire("0")
        memory.onTrim(10)
        assertEquals(49, window.retainedCount)
        memory.onTrim(80)
        assertEquals(1, window.retainedCount)
        assertNotNull(window.current("0"))
        window.install((1 until 100).map(::card))
        assertEquals(1, window.retainedCount)
        visible.close()
        assertNotNull(window.current("0"))
        duplicate.close()
        assertEquals(0, window.retainedCount)
        clock = 30_000
        window.install((1 until 200).map(::card))
        assertEquals(96, window.retainedCount)
    }

    @Test fun retiredSnapshotDropsInactiveCardsAndRejectsLateUnownedResults() {
        val memory = com.ambient.tv.ui.performance.MemoryReclaimRegistry { 0L }
        val window = GameLibraryBrowseWindow((0 until 96).map(::card), memory = memory)
        val active = window.acquire("4")
        window.retire()
        window.retire()
        assertEquals(1, window.retainedCount)
        window.install(listOf(card(4), card(200)))
        assertNotNull(window.current("4"))
        assertNull(window.current("200"))
        active.close()
        assertEquals(0, window.retainedCount)
        memory.onTrim(80)
        assertEquals(0, window.retainedCount)
    }

}

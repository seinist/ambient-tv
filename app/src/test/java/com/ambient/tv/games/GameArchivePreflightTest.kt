package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.InterruptedIOException

class GameArchivePreflightTest {
    @Test fun boundsDeclaredSizesAndCountsIncludingEmptyRecords() {
        for (limit in listOf(1L, 4096L, Long.MAX_VALUE)) {
            val check = GameArchivePreflight(3, limit)
            check.entry("directory/", 0, false)
            check.entry("dir/game.bin", limit, true)
            check.entry("dir/empty", 0, true)
            assertThrows(GameArchiveException::class.java) { check.entry("extra", 0, true) }
            val size = GameArchivePreflight(2, limit)
            size.entry("a", limit, true)
            assertThrows(GameArchiveException::class.java) { size.entry("b", 1, true) }
            val unknown = GameArchivePreflight(2, limit)
            unknown.entry("a", -1, true)
            unknown.entry("b", limit, true)
            assertThrows(GameArchiveException::class.java) { GameArchivePreflight(2, limit).entry("a", -2, true) }
        }
    }

    @Test fun rejectsLateCollisionsAndInterruptedPreflight() {
        for (name in listOf("a/b", "A/b", "a/B", "a", "a/b/c", "a\\b", "../escape")) {
            val check = GameArchivePreflight(2, 8192)
            check.entry("a/b", 1, true)
            assertThrows(GameArchiveException::class.java) { check.entry(name, 1, true) }
        }
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { GameArchivePreflight(2, 1).entry("a", 1, true) }
        } finally { Thread.interrupted() }
    }

    @Test fun rejectedEntriesDoNotConsumePathCountOrByteBudget() {
        val check = GameArchivePreflight(3, 5)
        check.entry("a", 2, true)
        repeat(3) {
            assertThrows(GameArchiveException::class.java) { check.entry("b", 4, true) }
            assertThrows(GameArchiveException::class.java) { check.entry("b", -2, true) }
            assertThrows(GameArchiveException::class.java) { check.entry("a", 1, true) }
        }
        check.entry("b", 3, true)
        check.entry("empty", 0, true)
        assertThrows(GameArchiveException::class.java) { check.entry("extra", 0, true) }
    }

}

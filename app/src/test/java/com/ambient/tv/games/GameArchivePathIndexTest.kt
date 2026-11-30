package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.InterruptedIOException

class GameArchivePathIndexTest {
    @Test fun rejectsAmbiguousPathsInBothEntryOrders() {
        for (i in 0..127) {
            val a = "Game$i/Tracks/Track.bin"
            for (b in listOf(a, "Game$i/Tracks/TRACK.BIN", "game$i/Tracks/other.bin",
                "Game$i/tracks/other.bin", "Game$i/Tracks", "Game$i/Tracks/Track.bin/child",
                "Game$i\\Tracks\\Track.bin")) {
                assertThrows(GameArchiveException::class.java) { validateArchivePaths(listOf(a, b)) { it } }
                assertThrows(GameArchiveException::class.java) { validateArchivePaths(listOf(b, a)) { it } }
            }
            val index = GameArchivePathIndex()
            assertEquals(a, index.add(a))
            assertEquals("Game$i/Tracks/Other.bin", index.add("Game$i\\Tracks\\Other.bin"))
        }
    }

    @Test fun strictUtf8PathBudgetRejectsMalformedSurrogatesBeforeGraphMutation() {
        val index = GameArchivePathIndex()
        for (c in 0xd800..0xdfff) {
            assertThrows(GameArchiveException::class.java) { index.add("dir/" + c.toChar() + ".bin") }
        }
        assertEquals("dir/🎮.bin", index.add("dir/🎮.bin"))
        for ((unit, width) in listOf("a" to 1, "é" to 2, "界" to 3, "🎮" to 4)) {
            val exact = unit.repeat(4096 / width) + "a".repeat(4096 % width)
            assertEquals(4096, exact.toByteArray(Charsets.UTF_8).size)
            assertEquals(exact, GameArchivePathIndex().add(exact))
            assertThrows(GameArchiveException::class.java) { GameArchivePathIndex().add(exact + "a") }
        }
        assertThrows(GameArchiveException::class.java) { GameArchivePathIndex().add("a".repeat(1_000_000)) }
    }

    @Test fun limitsPathGraphAndHonorsCancellation() {
        for (path in listOf("../a", "/a", "C:/a", "a//b", "a/./b", ".a", "a\u0000b",
            "a".repeat(4097), List(65) { "x" }.joinToString("/"))) {
            assertThrows(GameArchiveException::class.java) { GameArchivePathIndex().add(path) }
        }
        val index = GameArchivePathIndex()
        for (i in 0 until 16_384) assertEquals("dir/rom$i.bin", index.add("dir/rom$i.bin"))
        val max = GameArchivePathIndex()
        for (i in 0 until 1024) max.add((listOf("root$i") + List(63) { "d$it" }).joinToString("/"))
        assertThrows(GameArchiveException::class.java) { max.add("extra") }
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { GameArchivePathIndex().add("a") }
        } finally { Thread.interrupted() }
    }

    @Test fun rejectedSuffixDoesNotConsumeRemainingNodeBudget() {
        val index = GameArchivePathIndex()
        for (i in 0 until 1023) index.add((listOf("root$i") + List(63) { "d$it" }).joinToString("/"))
        index.add((listOf("last") + List(62) { "d$it" }).joinToString("/"))
        repeat(3) {
            assertThrows(GameArchiveException::class.java) { index.add("new/leaf") }
        }
        assertEquals("new", index.add("new"))
        assertThrows(GameArchiveException::class.java) { index.add("extra") }
    }

}

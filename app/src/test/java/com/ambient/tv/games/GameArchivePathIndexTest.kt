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
}

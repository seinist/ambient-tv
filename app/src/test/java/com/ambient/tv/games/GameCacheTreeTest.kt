package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class GameCacheTreeTest {
    @Test fun neverCountsOrDeletesLinkTargetsAndHandlesCycles() {
        val base = Files.createTempDirectory("game-cache-tree").toFile()
        try {
            val outside = File(base, "outside").apply { mkdir() }
            val save = File(outside, "save.state").apply { writeBytes(ByteArray(99) { 7 }) }
            for (n in 0..127) {
                val cache = File(base, "cache$n").apply { mkdir() }
                val game = File(cache, "game").apply { mkdir() }
                File(game, "rom").writeBytes(ByteArray(n))
                val sub = File(game, "nested").apply { mkdir() }
                File(sub, "track").writeBytes(ByteArray(n + 1))
                Files.createSymbolicLink(File(game, "outside").toPath(), outside.toPath())
                Files.createSymbolicLink(File(sub, "file-link").toPath(), save.toPath())
                Files.createSymbolicLink(File(sub, "loop").toPath(), game.toPath())
                Files.createSymbolicLink(File(game, "broken").toPath(), File(outside, "missing").toPath())
                assertEquals(2L * n + 1, gameCacheTreeBytes(game))
                assertEquals(2L * n + 1, gameCacheTreeBytes(cache))
                assertEquals(0L, gameCacheTreeBytes(File(game, "outside")))
                for (name in listOf("outside", "broken", "rom"))
                    assertThrows(IOException::class.java) { checkedGameCacheDirectory(game, name) }
                assertEquals(sub, checkedGameCacheDirectory(game, "nested"))
                assertTrue(deleteGameCacheTree(game))
                assertFalse(game.exists())
                assertArrayEquals(ByteArray(99) { 7 }, save.readBytes())
                assertTrue(deleteGameCacheTree(game))
                assertEquals(0L, gameCacheTreeBytes(game))
                assertTrue(deleteGameCacheTree(cache))
            }
        } finally { deleteGameCacheTree(base) }
    }

    @Test fun trimEvictsOldestAndNeverEvictsActiveGame() {
        val base = Files.createTempDirectory("game-cache-trim").toFile()
        try {
            val cache = File(base, "cache").apply { mkdir() }
            val outside = File(base, "outside").apply { mkdir() }
            val save = File(outside, "save.state").apply { writeText("keep") }
            fun game(name: String, size: Int, date: Long) = File(cache, name).apply {
                mkdir()
                File(this, "rom").writeBytes(ByteArray(size))
                assertTrue(setLastModified(date))
            }
            val old = game("old", 7, 1000)
            val keep = game("keep", 9, 2000)
            val recent = game("recent", 5, 3000)
            Files.createSymbolicLink(File(cache, "outside-link").toPath(), outside.toPath())
            trimGameCacheTree(cache, keep, 14)
            assertFalse(old.exists())
            assertTrue(keep.exists())
            assertTrue(recent.exists())
            assertEquals(14L, gameCacheTreeBytes(cache))
            trimGameCacheTree(cache, keep, 0)
            assertTrue(keep.exists())
            assertFalse(recent.exists())
            assertEquals(9L, gameCacheTreeBytes(cache))
            assertTrue(deleteGameCacheTree(cache))
            assertEquals("keep", save.readText())
        } finally { deleteGameCacheTree(base) }
    }
}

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
    @Test fun trimMatchesOldestFirstReferenceAcrossCacheBudgets() {
        val base = Files.createTempDirectory("game-cache-budgets").toFile()
        val random = kotlin.random.Random(594)
        try {
            repeat(80) { scenario ->
                val cache = File(base, "cache").apply { mkdir() }
                val n = 1 + random.nextInt(32)
                val sizes = LongArray(n) { random.nextInt(100).toLong() }
                for (i in (0 until n).shuffled(random)) {
                    val folder = File(cache, "game$i").apply { mkdir() }
                    File(folder, "rom").writeBytes(ByteArray(sizes[i].toInt()))
                    assertTrue(folder.setLastModified(100000L + i * 2000L))
                }
                val keepIndex = random.nextInt(n)
                val keep = File(cache, "game$keepIndex")
                val limit = when (scenario % 4) {
                    0 -> sizes.sum()
                    1 -> 0L
                    2 -> sizes.sum() + 1
                    else -> random.nextLong(sizes.sum() + 1)
                }
                var remaining = sizes.sum()
                val removed = mutableSetOf<Int>()
                for (i in 0 until n) {
                    if (remaining <= limit) break
                    if (i != keepIndex) {
                        removed.add(i)
                        remaining -= sizes[i]
                    }
                }
                trimGameCacheTree(cache, keep, limit)
                for (i in 0 until n) assertEquals(i !in removed, File(cache, "game$i").exists())
                assertTrue(keep.exists())
                assertEquals(remaining, gameCacheTreeBytes(cache))
                assertTrue(deleteGameCacheTree(cache))
            }
        } finally { deleteGameCacheTree(base) }
    }


    @Test fun evictionAndSelectiveClearNeverTraverseSymlinkRoot() {
        val base = Files.createTempDirectory("game-cache-root-link").toFile()
        try {
            val outside = File(base, "outside").apply { mkdir() }
            val old = File(outside, "old").apply { mkdir() }
            val data = File(old, "save.state").apply { writeText("keep") }
            val link = File(base, "cache")
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            trimGameCacheTree(link, File(link, "active"), 0L)
            assertEquals("keep", data.readText())
            clearGameCacheTree(link, setOf("active"))
            assertEquals("keep", data.readText())
            assertTrue(Files.isSymbolicLink(link.toPath()))
            clearGameCacheTree(link, emptySet())
            assertFalse(Files.exists(link.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
            assertEquals("keep", data.readText())
        } finally { deleteGameCacheTree(base) }
    }

    @Test fun trimKeepsLexicalAliasAndReservedGames() {
        val base = Files.createTempDirectory("game-cache-keep-alias").toFile()
        try {
            val cache = File(base, "cache").apply { mkdir() }
            val active = File(cache, "active").apply { mkdir() }
            val reserved = File(cache, "reserved").apply { mkdir() }
            val other = File(cache, "other").apply { mkdir() }
            for (folder in listOf(active, reserved, other)) File(folder, "rom").writeBytes(ByteArray(7))
            trimGameCacheTree(cache, File(cache, "./active"), 0L, setOf("reserved"))
            assertTrue(active.isDirectory)
            assertTrue(reserved.isDirectory)
            assertFalse(other.exists())
            assertEquals(14L, gameCacheTreeBytes(cache))
            clearGameCacheTree(cache, setOf("reserved"))
            assertFalse(active.exists())
            assertTrue(reserved.isDirectory)
        } finally { deleteGameCacheTree(base) }
    }

}

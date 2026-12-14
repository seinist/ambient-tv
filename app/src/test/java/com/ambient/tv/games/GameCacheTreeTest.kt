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


    @Test fun physicalAdmissionRechecksSpaceAndProtectsEveryActiveFolder() {
        val base = Files.createTempDirectory("game-cache-admission").toFile()
        try {
            val cache = File(base, "cache").apply { mkdir() }
            val outside = File(base, "outside").apply { writeText("save") }
            fun game(name: String, date: Long) = File(cache, name).apply {
                mkdir()
                File(this, "rom").writeBytes(ByteArray(128))
                assertTrue(setLastModified(date))
            }
            val old = game("old", 1000)
            val reserved = game("reserved", 2000)
            val active = game("active", 3000)
            val next = game("next", 4000)
            val recent = game("recent", 5000)
            Files.createLink(File(old, "hardlink").toPath(), outside.toPath())
            // Adding the link updates the folder's mtime; restore the oldest LRU position.
            assertTrue(old.setLastModified(1000))
            val reads = mutableListOf<Long>()
            val free = {
                // Model a deletion that releases no physical blocks (e.g. a hardlink).
                (if (!next.exists()) 120L else 10L).also { reads.add(it) }
            }
            assertEquals(120L, reclaimGameCacheSpace(cache, File(cache, "./active"), 100L,
                setOf("reserved"), freeBytes = free))
            assertEquals(listOf(10L, 10L, 120L), reads)
            assertFalse(old.exists())
            assertFalse(next.exists())
            assertTrue(reserved.exists())
            assertTrue(active.exists())
            assertTrue(recent.exists())
            assertEquals("save", outside.readText())
            reads.clear()
            assertEquals(120L, reclaimGameCacheSpace(cache, active, 100L,
                setOf("reserved"), freeBytes = free))
            assertEquals(listOf(120L), reads)
            assertTrue(recent.exists())
        } finally { deleteGameCacheTree(base) }
    }

    @Test fun logicalTrimIncludesRootFilesAndUsesStableTieOrdering() {
        val base = Files.createTempDirectory("game-cache-root-files").toFile()
        try {
            val cache = File(base, "cache").apply { mkdir() }
            val a = File(cache, "a").apply { writeBytes(ByteArray(50)); assertTrue(setLastModified(1000)) }
            val b = File(cache, "b").apply { writeBytes(ByteArray(50)); assertTrue(setLastModified(1000)) }
            val active = File(cache, "active").apply { mkdir(); File(this, "rom").writeBytes(ByteArray(20)) }
            val protected = File(cache, "protected").apply { writeBytes(ByteArray(30)) }
            assertEquals(150L, gameCacheTreeBytes(cache))
            trimGameCacheTree(cache, active, 100L, setOf("protected"))
            assertFalse(a.exists())
            assertTrue(b.exists())
            assertEquals(100L, gameCacheTreeBytes(cache))
            trimGameCacheTree(cache, active, 0L, setOf("protected"))
            assertFalse(b.exists())
            assertTrue(active.exists())
            assertTrue(protected.exists())
            assertEquals(50L, gameCacheTreeBytes(cache))
        } finally { deleteGameCacheTree(base) }
    }

    @Test fun cancellationDuringScanOrDeletionStopsBeforeUnrelatedEntriesAreRemoved() {
        val base = Files.createTempDirectory("game-cache-abort").toFile()
        try {
            val cache = File(base, "cache").apply { mkdir() }
            val active = File(cache, "active").apply { mkdir() }
            val old = File(cache, "old").apply {
                mkdir()
                repeat(100) { File(this, "part-$it").writeText("data") }
                assertTrue(setLastModified(1000))
            }
            val recent = File(cache, "recent").apply { mkdir(); File(this, "rom").writeText("recent"); assertTrue(setLastModified(2000)) }
            var checks = 0
            assertThrows(java.io.InterruptedIOException::class.java) {
                gameCacheTreeBytes(cache) {
                    if (++checks == 10) throw java.io.InterruptedIOException("scan cancelled")
                }
            }
            assertEquals(100, old.list()!!.size)
            assertEquals("recent", File(recent, "rom").readText())
            assertThrows(java.io.InterruptedIOException::class.java) {
                reclaimGameCacheSpace(cache, active, 100L, freeBytes = { 0L }) {
                    if (old.list()!!.size < 100) throw java.io.InterruptedIOException("eviction cancelled")
                }
            }
            assertTrue(old.list()!!.size in 1..99)
            assertTrue(active.exists())
            assertEquals("recent", File(recent, "rom").readText())
        } finally { deleteGameCacheTree(base) }
    }

    @Test fun admissionNeverUsesSymlinkRootAndReportsUnreclaimableSpace() {
        val base = Files.createTempDirectory("game-cache-unreclaimable").toFile()
        try {
            val outside = File(base, "outside").apply { mkdir() }
            val save = File(outside, "save").apply { writeText("keep") }
            val link = File(base, "link")
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            assertEquals(0L, reclaimGameCacheSpace(link, File(link, "active"), 100L, freeBytes = { -10L }))
            assertEquals("keep", save.readText())
            assertTrue(Files.isSymbolicLink(link.toPath()))
            val cache = File(base, "cache").apply { mkdir() }
            val active = File(cache, "active").apply { mkdir() }
            val reserved = File(cache, "reserved").apply { mkdir() }
            val old = File(cache, "old").apply { writeText("old") }
            assertEquals(2L, reclaimGameCacheSpace(cache, active, 100L, setOf("reserved"), freeBytes = { 2L }))
            assertFalse(old.exists())
            assertTrue(active.exists())
            assertTrue(reserved.exists())
        } finally { deleteGameCacheTree(base) }
    }


    @Test fun writeBudgetSubtractsReserveExactlyOnceAndRejectsImpossibleRequestsBeforeEviction() {
        val base = Files.createTempDirectory("game-cache-write-budget").toFile()
        try {
            val cache = File(base, "cache").apply { mkdir() }
            val active = File(cache, "active").apply { mkdir() }
            val old = File(cache, "old").apply { writeText("old") }
            var reads = 0
            val free = { reads++; 150L }
            assertEquals(100L, gameCacheWriteBudget(cache, active, 200L, 100L, emptySet(), 50L, free))
            assertEquals(1, reads)
            assertTrue(old.exists())
            assertEquals(80L, gameCacheWriteBudget(cache, active, 80L, 80L, emptySet(), 50L, free))
            assertEquals(2, reads)
            assertThrows(IOException::class.java) {
                gameCacheWriteBudget(cache, active, 80L, 81L, emptySet(), 50L, free)
            }
            assertEquals(2, reads)
            assertTrue(old.exists())
            assertEquals(Long.MAX_VALUE - 50L, gameCacheWriteBudget(cache, active, Long.MAX_VALUE,
                1L, emptySet(), 50L, { Long.MAX_VALUE }))
            assertEquals(0L, gameCacheWriteBudget(cache, active, 0L, 0L, emptySet(),
                Long.MAX_VALUE, { Long.MIN_VALUE }))
            assertTrue(old.exists())
            assertEquals(120L, gameCacheWriteBudget(cache, active, 200L, 120L, emptySet(), 50L,
                { if (old.exists()) 150L else 170L }))
            assertFalse(old.exists())
            assertThrows(IOException::class.java) {
                gameCacheWriteBudget(cache, active, 200L, 121L, emptySet(), 50L, { 170L })
            }
            assertTrue(active.exists())
        } finally { deleteGameCacheTree(base) }
    }

    @Test fun rootReplacementAbortsMaintenance() {
        for (operation in listOf("trim", "reclaim", "clear")) {
            for (symlink in listOf(false, true)) {
                val base = Files.createTempDirectory("game-cache-root-replacement").toFile()
                try {
                    val cache = File(base, "cache").apply { mkdir() }
                    File(cache, "old").writeText("original")
                    val moved = File(base, "moved")
                    val replacement = File(base, "replacement").apply { mkdir() }
                    val sentinel = File(replacement, "old").apply { writeText("keep") }
                    var replaced = false
                    fun swap() {
                        if (replaced) return
                        Files.move(cache.toPath(), moved.toPath())
                        if (symlink) Files.createSymbolicLink(cache.toPath(), replacement.toPath())
                        else Files.move(replacement.toPath(), cache.toPath())
                        replaced = true
                    }
                    var checks = 0
                    val guard = { if (++checks == 2) swap() }
                    assertThrows(IOException::class.java) {
                        when (operation) {
                            "trim" -> trimGameCacheTree(cache, File(cache, "active"), 0L, checkActive = guard)
                            "reclaim" -> reclaimGameCacheSpace(cache, File(cache, "active"), 1L,
                                freeBytes = { swap(); 0L })
                            else -> clearGameCacheTree(cache, emptySet(), guard)
                        }
                    }
                    assertTrue(replaced)
                    assertEquals("original", File(moved, "old").readText())
                    assertEquals("keep", (if (symlink) sentinel else File(cache, "old")).readText())
                } finally { deleteGameCacheTree(base) }
            }
        }
    }

    @Test fun emptyCachePathsStillObserveCancellation() {
        val base = Files.createTempDirectory("game-cache-empty-cancel").toFile()
        try {
            for (operation in listOf<(File, () -> Unit) -> Unit>(
                { path, check -> gameCacheTreeBytes(path, check) },
                { path, check -> trimGameCacheTree(path, File(path, "active"), 0L, checkActive = check) },
                { path, check -> clearGameCacheTree(path, emptySet(), check) },
            )) {
                var checks = 0
                assertThrows(java.nio.channels.ClosedByInterruptException::class.java) {
                    operation(File(base, "missing")) {
                        if (++checks == 2) throw java.nio.channels.ClosedByInterruptException()
                    }
                }
            }
        } finally { deleteGameCacheTree(base) }
    }
    @Test fun noEvictionAndNonDirectoryCleanupPreserveReplacement() {
        val base = Files.createTempDirectory("game-cache-root-final").toFile()
        try {
            val absent = File(base, "absent")
            var calls = 0
            clearGameCacheTree(absent, emptySet()) {
                if (++calls == 2) absent.writeText("new")
            }
            assertEquals("new", absent.readText())
            val file = File(base, "file").apply { writeText("original") }
            val moved = File(base, "moved-file")
            calls = 0
            assertThrows(IOException::class.java) {
                clearGameCacheTree(file, emptySet()) {
                    if (++calls == 2) {
                        Files.move(file.toPath(), moved.toPath())
                        file.writeText("replacement")
                    }
                }
            }
            assertEquals("original", moved.readText())
            assertEquals("replacement", file.readText())

            val cache = File(base, "cache").apply { mkdir() }
            val movedCache = File(base, "moved-cache")
            assertThrows(IOException::class.java) {
                reclaimGameCacheSpace(cache, File(cache, "active"), 1L, freeBytes = {
                    Files.move(cache.toPath(), movedCache.toPath())
                    cache.mkdir()
                    10L
                })
            }
            assertTrue(cache.isDirectory)
            assertTrue(movedCache.isDirectory)
        } finally { deleteGameCacheTree(base) }
    }
}

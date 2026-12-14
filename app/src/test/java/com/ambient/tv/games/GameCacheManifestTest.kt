package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class GameCacheManifestTest {
    @Test fun singleStageReadsLegacyAndNewRecordsOnlyInsideContent() {
        val root = Files.createTempDirectory("single-stage-manifest").toFile()
        try {
            val content = File(root, "content").apply { mkdir() }
            val marker = File(root, ".single.complete")
            val file = File(content, "inner/game.gba").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(16)) }
            val stamp = "single-v2:16:9:auto"
            marker.writeText("$stamp\ncontent/inner/game.gba\n16")
            assertEquals(file, readSingleStageCacheRecord(marker, content, stamp))
            assertNull(readSingleStageCacheRecord(marker, content, "other"))
            writeGameCacheManifest(marker, content, stamp, listOf(file), 1)
            assertEquals(file, readSingleStageCacheRecord(marker, content, stamp))
            file.appendBytes(byteArrayOf(1))
            assertNull(readSingleStageCacheRecord(marker, content, stamp))
            val outer = File(root, "outside.gba").apply { writeBytes(ByteArray(17)) }
            for (record in listOf("$stamp\noutside.gba\n17", "$stamp\ncontent/../outside.gba\n17",
                "$stamp\n../outside.gba\t17", "$stamp\ncontent/inner/game.gba\n17\nextra",
                "$stamp\n" + "x".repeat(16 * 1024))) {
                marker.writeText(record)
                assertNull(readSingleStageCacheRecord(marker, content, stamp))
            }
            Files.createSymbolicLink(File(content, "link.gba").toPath(), outer.toPath())
            marker.writeText("$stamp\ncontent/link.gba\n17")
            assertNull(readSingleStageCacheRecord(marker, content, stamp))
            val empty = File(content, "empty.gba").apply { createNewFile() }
            writeGameCacheManifest(marker, content, stamp, listOf(empty), 1)
            assertNull(readSingleStageCacheRecord(marker, content, stamp))
        } finally { root.deleteRecursively() }
    }

    @Test fun legacyManifestCannotBypassTheSharedPathGraph() {
        val base = Files.createTempDirectory("game-cache-path-graph").toFile()
        try {
            val root = File(base, "content").apply { mkdir() }
            val marker = File(base, ".unpacked")
            for (i in 0..15) {
                val a = File(root, "Game$i/Tracks/track.bin").apply { parentFile!!.mkdirs(); writeText("a") }
                val b = File(root, "game$i/Tracks/other.bin").apply { parentFile!!.mkdirs(); writeText("b") }
                // Case-insensitive hosts cannot materialize the conflicting directory pair.
                if (a.parentFile!!.canonicalFile == b.parentFile!!.canonicalFile) continue
                for (files in listOf(listOf(a, b), listOf(b, a))) {
                    marker.writeText("stamp\n" + files.joinToString("\n") {
                        it.relativeTo(root).invariantSeparatorsPath + "\t1"
                    })
                    assertNull(readGameCacheManifest(marker, root, "stamp", 2))
                    assertThrows(IOException::class.java) {
                        writeGameCacheManifest(marker, root, "stamp", files, 2)
                    }
                    assertThrows(IOException::class.java) {
                        EngineCacheSnapshot(files.map {
                            EngineCacheAsset(it.relativeTo(root).invariantSeparatorsPath, 1, 1)
                        })
                    }
                }
                val c = File(a.parentFile, "other.bin").apply { writeText("c") }
                writeGameCacheManifest(marker, root, "stamp", listOf(a, c), 2)
                assertEquals(listOf(a, c), readGameCacheManifest(marker, root, "stamp", 2))
            }
        } finally { base.deleteRecursively() }
    }

    @Test fun recordsRejectTruncationDuplicatesTraversalAndOversizedMetadata() {
        val base = Files.createTempDirectory("game-cache-manifest").toFile()
        try {
            val root = File(base, "content").apply { mkdir() }
            val marker = File(base, ".unpacked")
            val files = List(48) { n -> File(root, "dir${n/8}/track$n.bin").apply {
                parentFile!!.mkdirs()
                writeBytes(ByteArray(n))
            } }
            for (n in 1..48) {
                writeGameCacheManifest(marker, root, "full-v2:1", files.take(n), 48)
                assertEquals(files.take(n), readGameCacheManifest(marker, root, "full-v2:1", 48))
                assertNull(readGameCacheManifest(marker, root, "different", 48))
                assertNull(readGameCacheManifest(marker, root, "full-v2:1", n - 1))
            }
            writeGameCacheManifest(marker, root, "full-v2:1", files, 48)
            val valid = marker.readText()
            for ((n, file) in files.withIndex()) {
                file.appendBytes(byteArrayOf(1))
                assertNull(readGameCacheManifest(marker, root, "full-v2:1", 48))
                file.writeBytes(ByteArray(n))
                assertEquals(files, readGameCacheManifest(marker, root, "full-v2:1", 48))
            }
            for (line in listOf("../outside\t1", "/absolute\t1", "dir0/track0.bin\t-1",
                "dir0/track0.bin\t999999999999999999999", "dir0/track0.bin\t0",
                "DIR0/TRACK0.BIN\t0", ".hidden\t1", "dir0/track1.bin")) {
                marker.writeText("$valid\n$line")
                assertNull(readGameCacheManifest(marker, root, "full-v2:1", 64))
            }
            marker.writeText("x".repeat(8 * 1024 * 1024 + 1))
            assertNull(readGameCacheManifest(marker, root, "full-v2:1", 64))
            assertThrows(IOException::class.java) {
                writeGameCacheManifest(marker, root, "full-v2:1", listOf(files[0], files[0]), 64)
            }
        } finally { base.deleteRecursively() }
    }

    @Test fun symlinkRecordsAreRejectedWithoutOverwritingTheirTargets() {
        val base = Files.createTempDirectory("game-cache-link").toFile()
        try {
            val root = File(base, "content").apply { mkdir() }
            val marker = File(base, ".unpacked")
            val file = File(root, "track.bin").apply { writeText("data") }
            val outside = File(base, "outside").apply { writeText("test") }
            val link = File(root, "link.bin")
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            marker.writeText("full-v2:1\nlink.bin\t4")
            assertNull(readGameCacheManifest(marker, root, "full-v2:1", 64))
            assertThrows(IOException::class.java) {
                writeGameCacheManifest(marker, root, "full-v2:1", listOf(link), 64)
            }
            marker.delete()
            Files.createSymbolicLink(marker.toPath(), outside.toPath())
            assertNull(readGameCacheManifest(marker, root, "full-v2:1", 64))
            writeGameCacheManifest(marker, root, "full-v2:1", listOf(file), 64)
            assertEquals("test", outside.readText())
            assertEquals(listOf(file), readGameCacheManifest(marker, root, "full-v2:1", 64))
            val alias = File(base, "parent-alias")
            Files.createSymbolicLink(alias.toPath(), base.toPath())
            val aliasRoot = File(alias, "content")
            assertEquals(listOf(File(aliasRoot, "track.bin")), readGameCacheManifest(marker, aliasRoot, "full-v2:1", 64))
            val rootLink = File(base, "linked-root")
            Files.createSymbolicLink(rootLink.toPath(), root.toPath())
            assertNull(readGameCacheManifest(marker, rootLink, "full-v2:1", 64))
            alias.delete()
        } finally { base.deleteRecursively() }
    }

    @Test fun markerDecodingAndCancellationFailClosed() {
        val base = Files.createTempDirectory("game-cache-marker-read").toFile()
        try {
            val root = File(base, "content").apply { mkdir() }
            val marker = File(base, ".unpacked")
            val file = File(root, "track.bin").apply { writeText("data") }
            val stamp = "full-v2:1"
            writeGameCacheManifest(marker, root, stamp, listOf(file), 1)
            val valid = marker.readBytes()
            for (invalid in listOf(byteArrayOf(), byteArrayOf(0xc0.toByte(), 0xaf.toByte()),
                byteArrayOf(0xe2.toByte()), valid + byteArrayOf(0xff.toByte()))) {
                marker.writeBytes(invalid)
                assertNull(readGameCacheManifest(marker, root, stamp, 1))
            }
            marker.writeBytes(valid)
            Thread.currentThread().interrupt()
            try {
                assertThrows(java.io.InterruptedIOException::class.java) {
                    readGameCacheManifest(marker, root, stamp, 1)
                }
                assertThrows(java.io.InterruptedIOException::class.java) {
                    writeGameCacheManifest(marker, root, "changed", listOf(file), 1)
                }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
            assertArrayEquals(valid, marker.readBytes())
            assertEquals(listOf(file), readGameCacheManifest(marker, root, stamp, 1))
            assertFalse(base.listFiles()!!.any { it.name.startsWith(".game-manifest-") })
            marker.delete()
            marker.mkdir()
            assertNull(readGameCacheManifest(marker, root, stamp, 1))
        } finally { base.deleteRecursively() }
    }

    @Test fun invalidStampCannotReplaceExistingMarker() {
        val base = Files.createTempDirectory("game-cache-stamp").toFile()
        try {
            val root = File(base, "content").apply { mkdir() }
            val marker = File(base, ".unpacked")
            val file = File(root, "track.bin").apply { writeText("data") }
            val stamp = "valid:é:🎮"
            writeGameCacheManifest(marker, root, stamp, listOf(file), 1)
            val valid = marker.readBytes()
            val invalid = sequence {
                for (i in 0xd800..0xdfff) yield("stamp:" + i.toChar())
                yield("stamp:\nextra")
                yield("stamp:\rextra")
                yield("x".repeat(8 * 1024 * 1024 + 1))
                yield("é".repeat(4 * 1024 * 1024 + 1))
                // Stamp alone fits, but the complete record exceeds the byte budget.
                yield("x".repeat(8 * 1024 * 1024))
            }
            for (bad in invalid) {
                assertThrows(IOException::class.java) {
                    writeGameCacheManifest(marker, root, bad, listOf(file), 1)
                }
                assertArrayEquals(valid, marker.readBytes())
            }
            assertEquals(listOf(file), readGameCacheManifest(marker, root, stamp, 1))
            assertFalse(base.listFiles()!!.any { it.name.startsWith(".game-manifest-") })
        } finally { base.deleteRecursively() }
    }

}

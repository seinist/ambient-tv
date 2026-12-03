package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RommGameCacheRecordTest {
    @Test fun newRecordsBindTheActualBytesAndStampEvenOffline() {
        val root = Files.createTempDirectory("ambient-romm-marker").toFile()
        try {
            val file = File(root, "game.zip").apply { writeBytes(ByteArray(64)) }
            val marker = File(root, ".complete")
            marker.writeText(encodeRommGameCacheRecord("server\nname", file))
            assertEquals(file, readRommGameCacheRecord(root, "server\nname", false))
            assertNull(readRommGameCacheRecord(root, "changed", false))
            assertEquals(file, readRommGameCacheRecord(root, "changed", true))
            file.writeBytes(ByteArray(63))
            assertNull(readRommGameCacheRecord(root, "server\nname", false))
            assertNull(readRommGameCacheRecord(root, "changed", true))
            file.writeBytes(ByteArray(65))
            assertNull(readRommGameCacheRecord(root, "changed", true))
        } finally { root.deleteRecursively() }
    }

    @Test fun legacyMarkersRemainReadableButUnsafeNamesAndInvalidRecordsFail() {
        val root = Files.createTempDirectory("ambient-romm-legacy").toFile()
        try {
            val file = File(root, "game.iso").apply { writeBytes(ByteArray(32)) }
            val marker = File(root, ".complete")
            marker.writeText("old\ngame.iso")
            assertEquals(file, readRommGameCacheRecord(root, "old", false))
            assertNull(readRommGameCacheRecord(root, "new", false))
            assertEquals(file, readRommGameCacheRecord(root, "new", true))
            for (name in listOf("../game.iso", ".complete", "/game.iso", "dir/game.iso", "C:/game.iso")) {
                marker.writeText("old\n$name")
                assertNull(readRommGameCacheRecord(root, "old", true))
            }
            marker.writeText("romm-v2\ninvalid\ngame.iso\n32")
            assertNull(readRommGameCacheRecord(root, "old", true))
            marker.writeText("x".repeat(17 * 1024))
            assertNull(readRommGameCacheRecord(root, "old", true))
            marker.writeText("old\ngame.iso")
            file.writeBytes(byteArrayOf())
            assertNull(readRommGameCacheRecord(root, "old", true))
        } finally { root.deleteRecursively() }
    }

    @Test fun atomicPublicationRejectsLinksAndPreservesPreviousRecordOnInterruption() {
        val base = Files.createTempDirectory("ambient-romm-publish").toFile()
        try {
            val root = File(base, "cache").apply { mkdir() }
            val main = File(root, "game.iso").apply { writeBytes(ByteArray(64)) }
            val marker = File(root, ".complete")
            publishRommGameCacheRecord(root, "old", main)
            val previous = marker.readBytes()
            assertEquals(main, readRommGameCacheRecord(root, "old", false))
            assertThrows(java.io.InterruptedIOException::class.java) {
                try {
                    Thread.currentThread().interrupt()
                    publishRommGameCacheRecord(root, "new", main)
                } finally { Thread.interrupted() }
            }
            assertArrayEquals(previous, marker.readBytes())
            assertEquals(setOf("game.iso", ".complete"), root.list()!!.toSet())
            val outside = File(base, "outside").apply { writeBytes(previous) }
            assertTrue(marker.delete())
            Files.createSymbolicLink(marker.toPath(), outside.toPath())
            assertNull(readRommGameCacheRecord(root, "old", true))
            assertThrows(java.io.IOException::class.java) { publishRommGameCacheRecord(root, "new", main) }
            assertArrayEquals(previous, outside.readBytes())
            assertTrue(marker.delete())
            publishRommGameCacheRecord(root, "old", main)
            val outsideRom = File(base, "outside.iso").apply { writeBytes(ByteArray(64)) }
            assertTrue(main.delete())
            Files.createSymbolicLink(main.toPath(), outsideRom.toPath())
            assertNull(readRommGameCacheRecord(root, "old", true))
            assertThrows(java.io.IOException::class.java) { encodeRommGameCacheRecord("old", main) }
            val alias = File(base, "alias")
            Files.createSymbolicLink(alias.toPath(), root.toPath())
            assertNull(readRommGameCacheRecord(alias, "old", true))
            assertThrows(java.io.IOException::class.java) { publishRommGameCacheRecord(alias, "old", File(alias, main.name)) }
            assertTrue(main.delete())
            main.writeBytes(ByteArray(64))
            marker.writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
            assertNull(readRommGameCacheRecord(root, "old", true))
        } finally { deleteGameCacheTree(base) }
    }

    @Test fun malformedIdentityCannotAliasAValidStampOrInvalidateExistingCache() {
        val root = Files.createTempDirectory("ambient-romm-identity").toFile()
        try {
            val main = File(root, "game.iso").apply { writeBytes(ByteArray(32)) }
            val marker = File(root, ".complete")
            publishRommGameCacheRecord(root, "?", main)
            val previous = marker.readBytes()
            for (codeUnit in 0xd800..0xdfff) {
                val malformed = codeUnit.toChar().toString()
                assertThrows(java.io.IOException::class.java) {
                    readRommGameCacheRecord(root, malformed, false)
                }
                assertThrows(java.io.IOException::class.java) {
                    readRommGameCacheRecord(File(root, "absent"), malformed, false)
                }
                assertThrows(java.io.IOException::class.java) {
                    publishRommGameCacheRecord(root, malformed, main)
                }
                assertArrayEquals(previous, marker.readBytes())
                assertEquals(main, readRommGameCacheRecord(root, malformed, true))
                assertThrows(java.io.IOException::class.java) {
                    encodeRommGameCacheRecord("?", File(root, malformed + ".iso"))
                }
            }
            for (stamp in listOf("", "server\nname", "中文", "\ud83d\udd79", "é", "e\u0301")) {
                publishRommGameCacheRecord(root, stamp, main)
                assertEquals(main, readRommGameCacheRecord(root, stamp, false))
                assertNull(readRommGameCacheRecord(root, stamp + "x", false))
            }
            marker.writeText("old\n" + main.name)
            assertThrows(java.io.IOException::class.java) {
                readRommGameCacheRecord(root, "\ud800", false)
            }
            assertEquals(main, readRommGameCacheRecord(root, "old", false))
            assertEquals(main, readRommGameCacheRecord(root, "\ud800", true))
            assertEquals(setOf("game.iso", ".complete"), root.list()!!.toSet())
        } finally { deleteGameCacheTree(root) }
    }

    @Test fun legacyLineEndingsAndReadCancellation() {
        val root = Files.createTempDirectory("ambient-romm-marker-read").toFile()
        try {
            val main = File(root, "game.iso").apply { writeBytes(ByteArray(32)) }
            val marker = File(root, ".complete")
            for (separator in listOf("\n", "\r\n", "\r")) {
                for (ending in listOf("", separator)) {
                    marker.writeText("old" + separator + main.name + ending)
                    assertEquals(main, readRommGameCacheRecord(root, "old", false))
                    assertEquals(main, readRommGameCacheRecord(root, "other", true))
                    marker.writeText(encodeRommGameCacheRecord("old", main).replace("\n", separator) + ending)
                    assertEquals(main, readRommGameCacheRecord(root, "old", false))
                }
            }
            val stamp = "x".repeat(16 * 1024 - main.name.length - 1)
            marker.writeText("$stamp\n${main.name}")
            assertEquals(16 * 1024L, marker.length())
            assertEquals(main, readRommGameCacheRecord(root, stamp, false))
            marker.appendText("\n")
            assertNull(readRommGameCacheRecord(root, stamp, true))
            marker.writeText("old\n${main.name}")
            try {
                Thread.currentThread().interrupt()
                assertThrows(java.io.InterruptedIOException::class.java) {
                    readRommGameCacheRecord(root, "old", true)
                }
            } finally { Thread.interrupted() }
            assertEquals(main, readRommGameCacheRecord(root, "old", false))
        } finally { deleteGameCacheTree(root) }
    }

    @Test fun observedSnapshotDetectsReplacementGrowthAndSameLengthMutation() {
        val root = Files.createTempDirectory("ambient-romm-snapshot").toFile()
        try {
            val main = File(root, "game.iso").apply { writeBytes(ByteArray(32)) }
            fun attrs(file: File) = Files.readAttributes(file.toPath(),
                java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            val before = attrs(main)
            val _ = main.readBytes()
            assertTrue(sameRommCacheSnapshot(before, attrs(main)))
            main.appendBytes(byteArrayOf(1))
            assertFalse(sameRommCacheSnapshot(before, attrs(main)))
            main.writeBytes(ByteArray(32))
            val current = attrs(main)
            main.writeBytes(ByteArray(32) { 1 })
            Files.setLastModifiedTime(main.toPath(),
                java.nio.file.attribute.FileTime.fromMillis(current.lastModifiedTime().toMillis() + 2000))
            assertFalse(sameRommCacheSnapshot(current, attrs(main)))
            val replaced = attrs(main)
            val old = File(root, "old.iso")
            Files.move(main.toPath(), old.toPath())
            main.writeBytes(ByteArray(32))
            Files.setLastModifiedTime(main.toPath(), replaced.lastModifiedTime())
            assertFalse(sameRommCacheSnapshot(replaced, attrs(main)))
            main.delete()
            Files.createSymbolicLink(main.toPath(), old.toPath())
            assertFalse(sameRommCacheSnapshot(replaced, attrs(main)))
        } finally { deleteGameCacheTree(root) }
    }

    @Test fun canonicalRecordSizeAndRegularMarkerAreRequired() {
        val root = Files.createTempDirectory("ambient-romm-canonical").toFile()
        try {
            val main = File(root, "game.iso").apply { writeBytes(ByteArray(32)) }
            val marker = File(root, ".complete")
            val valid = encodeRommGameCacheRecord("stamp", main)
            for (size in listOf("+32", "032", "32 ", " 32", "0", "33", "-32", "9223372036854775808")) {
                marker.writeText(valid.substringBeforeLast('\n') + "\n" + size)
                assertNull(readRommGameCacheRecord(root, "stamp", false))
                assertNull(readRommGameCacheRecord(root, "stamp", true))
            }
            publishRommGameCacheRecord(root, "stamp", main)
            assertEquals(valid, marker.readText())
            assertEquals(main, readRommGameCacheRecord(root, "stamp", false))
            assertEquals(setOf("game.iso", ".complete"), root.list()!!.toSet())
            assertTrue(marker.delete())
            assertTrue(marker.mkdir())
            val child = File(marker, "keep").apply { writeText("unchanged") }
            assertNull(readRommGameCacheRecord(root, "stamp", true))
            assertThrows(java.io.IOException::class.java) {
                publishRommGameCacheRecord(root, "stamp", main)
            }
            assertEquals("unchanged", child.readText())
            assertEquals(setOf("game.iso", ".complete"), root.list()!!.toSet())
        } finally { deleteGameCacheTree(root) }
    }

}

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

}

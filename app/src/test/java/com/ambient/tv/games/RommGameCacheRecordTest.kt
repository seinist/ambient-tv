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
}

package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class CopiedGameCacheTest {
    @Test fun legacyCopiesMigrateAndUnknownSourceSizesRetainActualLength() {
        val root = Files.createTempDirectory("copy-cache").toFile()
        try {
            val marker = File(root, ".complete")
            val main = File(root, "game.zip")
            for (size in 1..96) {
                val stamp = "$size:123"
                main.writeBytes(ByteArray(size))
                marker.writeText(stamp)
                assertTrue(copiedGameCacheMatches(marker, main, stamp, size.toLong()))
                assertTrue(marker.readText().startsWith("copy-v1:$stamp\n"))
                assertTrue(copiedGameCacheMatches(marker, main, stamp, size.toLong()))
                assertFalse(copiedGameCacheMatches(marker, main, "$size:124", size.toLong()))
                assertFalse(copiedGameCacheMatches(marker, main, stamp, size + 1L))
                assertTrue(copiedGameCacheMatches(marker, main, stamp, 0))
                main.appendBytes(byteArrayOf(1))
                assertFalse(copiedGameCacheMatches(marker, main, stamp, 0))
                main.writeBytes(ByteArray(size))
                assertTrue(copiedGameCacheMatches(marker, main, stamp, 0))
                marker.writeText("0:123")
                assertFalse(copiedGameCacheMatches(marker, main, "0:123", 0))
                publishCopiedGameCache(marker, main, "0:123")
                assertTrue(copiedGameCacheMatches(marker, main, "0:123", 0))
                main.appendBytes(byteArrayOf(1))
                assertFalse(copiedGameCacheMatches(marker, main, "0:123", 0))
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun rejectsDifferentFilesLinksAndEmptyOrInvalidRecords() {
        val root = Files.createTempDirectory("copy-cache-invalid").toFile()
        try {
            val main = File(root, "game.zip").apply { writeBytes(ByteArray(16)) }
            val other = File(root, "other.zip").apply { writeBytes(ByteArray(16)) }
            val marker = File(root, ".complete")
            publishCopiedGameCache(marker, main, "16:1")
            assertFalse(copiedGameCacheMatches(marker, other, "16:1", 16))
            marker.delete()
            val outside = File(root, "outside").apply { writeText("16:1") }
            Files.createSymbolicLink(marker.toPath(), outside.toPath())
            assertFalse(copiedGameCacheMatches(marker, main, "16:1", 16))
            assertEquals("16:1", outside.readText())
            marker.delete()
            main.delete()
            Files.createSymbolicLink(main.toPath(), other.toPath())
            marker.writeText("16:1")
            assertFalse(copiedGameCacheMatches(marker, main, "16:1", 16))
            main.delete()
            main.createNewFile()
            assertThrows(IOException::class.java) { publishCopiedGameCache(marker, main, "0:1") }
            assertFalse(copiedGameCacheMatches(marker, main, "0:1", 0))
            marker.writeText("x".repeat(1024))
            assertFalse(copiedGameCacheMatches(marker, main, "16:1", 16))
        } finally { root.deleteRecursively() }
    }
}

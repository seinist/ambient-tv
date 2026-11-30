package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class GameFirmwareDigestTest {
    @Test fun boundedHashMatchesReferenceAndRejectsUnsafeFiles() {
        val dir = Files.createTempDirectory("digest-audit").toFile()
        try {
            val f = File(dir, "bios.bin")
            val random = Random(42)
            for (size in listOf(0, 1, 7, 31, 32, 63, 64, 65, 511, 4095, 65535, 65536, 65537, 131072, 131073)) repeat(15) {
                val bytes = ByteArray(size).also(random::nextBytes)
                f.writeBytes(bytes)
                val expected = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
                assertEquals(expected, GameFirmwareDigest.md5(f))
            }
            for (size in listOf(GameFirmwareDigest.MAX_BYTES - 1, GameFirmwareDigest.MAX_BYTES)) {
                f.delete()
                RandomAccessFile(f, "rw").use { it.setLength(size) }
                val digest = MessageDigest.getInstance("MD5")
                val bytes = ByteArray(65536)
                var left = size
                while (left > 0) {
                    val count = minOf(left, bytes.size.toLong()).toInt()
                    digest.update(bytes, 0, count)
                    left -= count
                }
                assertEquals(digest.digest().joinToString("") { "%02x".format(it) }, GameFirmwareDigest.md5(f))
            }
            for (size in listOf(GameFirmwareDigest.MAX_BYTES + 1, 4L * 1024 * 1024 * 1024)) {
                RandomAccessFile(f, "rw").use { it.setLength(size) }
                assertThrows(IOException::class.java) { GameFirmwareDigest.md5(f) }
            }
            val sym = File(dir, "link")
            Files.createSymbolicLink(sym.toPath(), f.toPath())
            assertThrows(IOException::class.java) { GameFirmwareDigest.md5(sym) }
            assertThrows(IOException::class.java) { GameFirmwareDigest.md5(dir) }
            assertThrows(IOException::class.java) { GameFirmwareDigest.md5(File(dir, "absent")) }
            f.writeText("abc")
            Thread.currentThread().interrupt()
            try {
                assertThrows(InterruptedIOException::class.java) { GameFirmwareDigest.md5(f) }
            } finally { Thread.interrupted() }
            assertEquals("900150983cd24fb0d6963f7d28e17f72", GameFirmwareDigest.md5(f))
        } finally { dir.deleteRecursively() }
    }
}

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

    @Test fun firmwareSnapshotRejectsChangedIdentityEvenWithEqualSize() {
        val dir = Files.createTempDirectory("digest-identity").toFile()
        try {
            val f = File(dir, "bios.bin").apply { writeText("abc") }
            fun attributes(file: File) = Files.readAttributes(file.toPath(),
                java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            val first = attributes(f)
            assertTrue(sameFirmwareFileSnapshot(first, attributes(f)))
            assertEquals("900150983cd24fb0d6963f7d28e17f72", GameFirmwareDigest.md5(f))
            assertTrue(sameFirmwareFileSnapshot(first, attributes(f)))
            Files.setLastModifiedTime(f.toPath(), java.nio.file.attribute.FileTime.fromMillis(first.lastModifiedTime().toMillis() + 10000))
            assertFalse(sameFirmwareFileSnapshot(first, attributes(f)))
            val changed = attributes(f)
            val replacement = File(dir, "replacement.bin").apply { writeText("xyz") }
            Files.setLastModifiedTime(replacement.toPath(), changed.lastModifiedTime())
            Files.move(replacement.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            val replaced = attributes(f)
            if (changed.fileKey() != null && changed.fileKey() != replaced.fileKey())
                assertFalse(sameFirmwareFileSnapshot(changed, replaced))
            assertEquals("d16fb36f0911f878998c136191af705e", GameFirmwareDigest.md5(f))
            f.delete()
            Files.createSymbolicLink(f.toPath(), File(dir, "missing").toPath())
            assertFalse(sameFirmwareFileSnapshot(replaced, attributes(f)))
            assertThrows(IOException::class.java) { GameFirmwareDigest.md5(f) }
        } finally { dir.deleteRecursively() }
    }
}

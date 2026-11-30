package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import org.junit.Assert.*
import org.junit.Test

class GameBiosDigestCacheTest {
    private val timestamp = FileTime.fromMillis(1700000000000L)

    private fun replace(file: File, value: String) {
        val stage = Files.createTempFile(file.parentFile!!.toPath(), "replacement", ".tmp")
        Files.write(stage, value.toByteArray())
        Files.setLastModifiedTime(stage, timestamp)
        Files.move(stage, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun withFile(block: (File) -> Unit) {
        val root = Files.createTempDirectory("bios-cache").toFile()
        try { block(File(root, "firmware.bin")) } finally { root.deleteRecursively() }
    }

    @Test fun sameSizeAndTimestampReplacementNeverReusesPreviousFileDigest() = withFile { file ->
        val cache = GameBiosDigestCache { it.readText() }
        assertNull(cache.lookup(file))
        repeat(100) {
            val value = "%04d".format(it)
            replace(file, value)
            assertEquals(value, cache.lookup(file))
            assertEquals(value, cache.lookup(file))
            cache.invalidate(file)
            assertEquals(value, cache.lookup(file))
        }
        assertTrue(file.delete())
        assertNull(cache.lookup(file))
        assertTrue(file.mkdir())
        assertNull(cache.lookup(file))
    }

    @Test fun replacementDuringHashIsRetriedAndRemovalIsReportedAsMissing() = withFile { file ->
        replace(file, "old!")
        var calls = 0
        val cache = GameBiosDigestCache {
            val result = it.readText()
            if (calls++ == 0) replace(it, "new!")
            result
        }
        assertEquals("new!", cache.lookup(file))
        assertEquals(2, calls)
        val deleting = GameBiosDigestCache {
            val result = it.readText()
            assertTrue(it.delete())
            result
        }
        assertNull(deleting.lookup(file))
    }

    @Test fun unreadableOrContinuouslyChangingFirmwareIsNotVerified() = withFile { file ->
        replace(file, "old!")
        val broken = GameBiosDigestCache { throw IOException("unreadable") }
        assertEquals("", broken.lookup(file))
        var changes = 0
        val churning = GameBiosDigestCache {
            val result = it.readText()
            replace(it, "%04d".format(changes++))
            result
        }
        assertEquals("", churning.lookup(file))
        assertEquals(2, changes)
    }
    @Test fun oversizedFilesAndSymbolicLinksNeverReachDigestReader() = withFile { file ->
        replace(file, "old!")
        var calls = 0
        val cache = GameBiosDigestCache { calls++; GameFirmwareDigest.md5(it) }
        val original = GameFirmwareDigest.md5(file)
        assertEquals(original, cache.lookup(file))
        assertEquals(original, cache.lookup(file))
        assertEquals(1, calls)
        val link = File(file.parentFile, "link")
        Files.createSymbolicLink(link.toPath(), file.toPath())
        assertNull(cache.lookup(link))
        assertEquals(1, calls)
        java.io.RandomAccessFile(file, "rw").use { it.setLength(GameFirmwareDigest.MAX_BYTES + 1) }
        assertEquals("", cache.lookup(file))
        assertEquals(1, calls)
        assertTrue(file.delete())
        assertNull(cache.lookup(file))
        assertNull(cache.lookup(link))
    }


    @Test fun interruptedLookupDoesNotReportOrCacheInvalidFirmware() = withFile { file ->
        replace(file, "good")
        var calls = 0
        val cached = GameBiosDigestCache { calls++; it.readText() }
        assertEquals("good", cached.lookup(file))
        Thread.currentThread().interrupt()
        try {
            assertThrows(java.io.InterruptedIOException::class.java) { cached.lookup(file) }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally { Thread.interrupted() }
        assertEquals(1, calls)
        for (mode in 0..3) {
            var reads = 0
            val cache = GameBiosDigestCache {
                if (reads++ == 0) when (mode) {
                    0 -> throw java.io.InterruptedIOException()
                    1 -> throw java.nio.channels.ClosedByInterruptException()
                    2 -> Thread.currentThread().interrupt()
                    3 -> {
                        Thread.currentThread().interrupt()
                        throw IOException("read interrupted")
                    }
                }
                it.readText()
            }
            try {
                assertThrows(java.io.InterruptedIOException::class.java) { cache.lookup(file) }
            } finally { Thread.interrupted() }
            assertEquals("good", cache.lookup(file))
            assertEquals(2, reads)
        }
    }
}

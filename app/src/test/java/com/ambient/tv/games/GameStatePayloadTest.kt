package com.ambient.tv.games

import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class GameStatePayloadTest {
    @Test fun previewChunkBoundariesAndMixedWritesPreserveExactBytes() {
        val random = Random(594)
        for (limit in listOf(1, 7, 16383, 16384, 16385, 32768, 65537, 131111)) {
            for (size in listOf(1, limit / 2, limit).distinct().filter { it > 0 }) {
                val expected = random.nextBytes(size)
                val output = GameStatePreviewOutput(limit)
                var cursor = 0
                while (cursor < size) {
                    if (random.nextBoolean()) {
                        output.write(expected[cursor].toInt())
                        cursor++
                    } else {
                        val count = minOf(size - cursor, random.nextInt(1, 19000))
                        output.write(expected, cursor, count)
                        cursor += count
                    }
                }
                output.write(expected, expected.size, 0)
                assertArrayEquals(expected, output.finish())
            }
        }
    }

    @Test fun previewRejectsOverflowAndNeverReturnsTruncatedBytes() {
        val output = GameStatePreviewOutput(16385)
        output.write(ByteArray(16384))
        assertThrows(IOException::class.java) { output.write(byteArrayOf(1, 2)) }
        assertNull(output.finish())
        assertThrows(IOException::class.java) { output.write(1) }
        assertNull(GameStatePreviewOutput(1).finish())
        val valid = GameStatePreviewOutput(1)
        assertThrows(IndexOutOfBoundsException::class.java) { valid.write(byteArrayOf(1), Int.MAX_VALUE, 1) }
        valid.write(7)
        assertArrayEquals(byteArrayOf(7), valid.finish())
    }

    @Test fun previewAndCoreHashObserveInterrupts() {
        val file = Files.createTempFile("core-stamp", ".so").toFile()
        try {
            file.writeBytes(byteArrayOf(1))
            val output = GameStatePreviewOutput(8)
            output.write(1)
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { output.write(2) }
            assertThrows(InterruptedIOException::class.java) { output.finish() }
            assertThrows(InterruptedIOException::class.java) { gameStateCoreStamp(file) }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
            file.delete()
        }
    }

    @Test fun coreHashMatchesSha256AcrossReadBoundariesAndIgnoresMtime() {
        val file = Files.createTempFile("core-stamp", ".so").toFile()
        val random = Random(42)
        try {
            for (size in listOf(1, 31, 262143, 262144, 262145, 524289)) {
                val bytes = random.nextBytes(size)
                file.writeBytes(bytes)
                val expected = "sha256:" + MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                assertEquals(expected, gameStateCoreStamp(file, size.toLong()))
                assertTrue(file.setLastModified(file.lastModified() - 30000))
                assertEquals(expected, gameStateCoreStamp(file, size.toLong()))
                if (size > 1) assertThrows(IOException::class.java) { gameStateCoreStamp(file, size.toLong() - 1) }
            }
        } finally { file.delete() }
    }

    @Test fun coreHashRejectsEmptyMissingDirectoriesAndSymlinks() {
        val root = Files.createTempDirectory("core-stamp")
        try {
            val file = root.resolve("actual.so").toFile()
            file.writeBytes(byteArrayOf())
            assertThrows(IOException::class.java) { gameStateCoreStamp(file) }
            file.writeBytes(byteArrayOf(1, 2))
            val link = root.resolve("linked.so")
            Files.createSymbolicLink(link, file.toPath())
            assertThrows(IOException::class.java) { gameStateCoreStamp(link.toFile()) }
            assertThrows(IOException::class.java) { gameStateCoreStamp(root.toFile()) }
            assertThrows(IOException::class.java) { gameStateCoreStamp(root.resolve("missing.so").toFile()) }
            assertThrows(IOException::class.java) { gameStateCoreStamp(file, 1) }
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun interruptedEncoderCannotPublishPartialOutputAfterFlagIsCleared() {
        val output = GameStatePreviewOutput(32)
        output.write(1)
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { output.write(2) }
        } finally { Thread.interrupted() }
        assertThrows(InterruptedIOException::class.java) { output.finish() }
        assertThrows(InterruptedIOException::class.java) { output.write(3) }
    }

    @Test fun coreHashRejectsObservedGrowthShrinkReplacementAndInPlaceMutation() {
        val root = Files.createTempDirectory("core-stamp-mutation").toFile()
        val file = java.io.File(root, "active.so")
        val bytes = Random(42).nextBytes(524289)
        try {
            for (mutation in 0..3) {
                file.writeBytes(bytes)
                var checks = 0
                assertThrows(IOException::class.java) {
                    gameStateCoreStamp(file, bytes.size.toLong() + 1) {
                        if (++checks == 3) when (mutation) {
                            0 -> file.appendBytes(byteArrayOf(1))
                            1 -> java.io.RandomAccessFile(file, "rw").use { it.setLength(1) }
                            2 -> {
                                val replacement = java.io.File(root, "replacement.so")
                                replacement.writeBytes(bytes)
                                replacement.setLastModified(file.lastModified())
                                Files.move(replacement.toPath(), file.toPath(),
                                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                            }
                            else -> {
                                java.io.RandomAccessFile(file, "rw").use { it.writeByte(99) }
                                assertTrue(file.setLastModified(file.lastModified() - 30000))
                            }
                        }
                    }
                }
                assertTrue(checks >= 3)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun encoderFailureDiscardsPreviewButCannotHideObservedCancellation() {
        assertNull(encodeGameStatePreview(8) { it.write(1); false })
        assertNull(encodeGameStatePreview(8) { it.write(1); throw IOException("encoder failed") })
        assertArrayEquals(byteArrayOf(1), encodeGameStatePreview(8) { it.write(1); true })
        val cancelled = java.util.concurrent.CancellationException("cancelled")
        assertTrue(assertThrows(java.util.concurrent.CancellationException::class.java) {
            encodeGameStatePreview(8) { throw cancelled }
        } === cancelled)
        for (throwsAfterInterrupt in listOf(false, true)) {
            assertThrows(InterruptedIOException::class.java) {
                encodeGameStatePreview(8) { output ->
                    output.write(1)
                    Thread.currentThread().interrupt()
                    try {
                        assertThrows(InterruptedIOException::class.java) { output.write(2) }
                    } finally { Thread.interrupted() }
                    if (throwsAfterInterrupt) throw IOException("encoder hid interruption")
                    false
                }
            }
        }
        assertNull(encodeGameStatePreview(1) { output ->
            assertThrows(IOException::class.java) { output.write(byteArrayOf(1, 2)) }
            true
        })
    }
}

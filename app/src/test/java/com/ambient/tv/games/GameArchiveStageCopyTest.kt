package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.zip.CRC32

class GameArchiveStageCopyTest {
    @Test fun publishWaitsForDecoderCloseAndRejectsBadSizeWithoutIo() {
        val root = java.nio.file.Files.createTempDirectory("stage-close").toFile()
        val target = java.io.File(root, "rom.bin")
        val bytes = byteArrayOf(1, 2, 3)
        try {
            for (mode in 0..2) {
                val input = object : ByteArrayInputStream(bytes) {
                    override fun close() {
                        assertFalse(target.exists())
                        if (mode == 1) throw java.io.IOException("decoder close failure")
                        if (mode == 2) Thread.currentThread().interrupt()
                    }
                }
                try {
                    if (mode == 0) {
                        assertEquals(target, publishStagedGameRom(input, { target }, 3, 3, null) {})
                        assertArrayEquals(bytes, target.readBytes())
                        assertTrue(target.delete())
                    } else {
                        assertThrows(java.io.IOException::class.java) {
                            publishStagedGameRom(input, { target }, 3, 3, null) {}
                        }
                    }
                } finally { Thread.interrupted() }
                assertFalse(target.exists())
                assertEquals(0, root.listFiles()!!.size)
            }
            for (size in listOf(Long.MIN_VALUE, -2L, 0L, 4L)) {
                var closed = false
                val input = object : InputStream() {
                    override fun read(): Int = error("Invalid size must not read")
                    override fun close() { closed = true }
                }
                assertThrows(GameArchiveException::class.java) {
                    publishStagedGameRom(input, { error("Invalid size must not create target") }, size, 3, null) {}
                }
                assertTrue(closed)
                assertEquals(0, root.listFiles()!!.size)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun exactCopiesAndChecksumAcrossShortReads() {
        val bytes = ByteArray(257) { it.toByte() }
        val crc = CRC32().apply { update(bytes) }.value
        for (chunk in 1..64) for (size in listOf(-1L, 257L)) for (checksum in listOf(null, crc)) {
            val input = object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(chunk, len))
            }
            val output = ByteArrayOutputStream()
            var progress: Float? = null
            assertEquals(257L, copyStagedGameRom(input, output, size, 257L, checksum) { progress = it })
            assertArrayEquals(bytes, output.toByteArray())
            assertEquals(if (size > 0) 1f else null, progress)
        }
    }

    @Test fun malformedStreamsNeverWritePastTheLimit() {
        val bytes = ByteArray(257)
        for (size in listOf(0L, 256L, 258L)) {
            val output = ByteArrayOutputStream()
            assertThrows(GameArchiveException::class.java) {
                copyStagedGameRom(ByteArrayInputStream(bytes), output, size, 300, null) { }
            }
            assertTrue(output.size().toLong() <= size)
        }
        assertThrows(GameArchiveException::class.java) {
            copyStagedGameRom(ByteArrayInputStream(bytes), ByteArrayOutputStream(), 257, 256, null) { }
        }
        assertThrows(GameArchiveException::class.java) {
            copyStagedGameRom(ByteArrayInputStream(bytes), ByteArrayOutputStream(), 257, 257, 1L) { }
        }
        for (bad in listOf(0, -2, 1024)) {
            val source = object : InputStream() {
                override fun read() = -1
                override fun read(b: ByteArray, off: Int, len: Int) = bad
            }
            assertThrows(GameArchiveException::class.java) {
                copyStagedGameRom(source, ByteArrayOutputStream(), 16, 16, null) { }
            }
        }
        assertThrows(InterruptedIOException::class.java) {
            try {
                Thread.currentThread().interrupt()
                copyStagedGameRom(ByteArrayInputStream(bytes), ByteArrayOutputStream(), -1, 257, null) { }
            } finally { Thread.interrupted() }
        }
    }
    @Test fun decodedReadNeverRequestsBeyondBudgetPlusOne() {
        for (limit in listOf(1, 257, 131071, 131072, 131073)) {
            for (known in listOf(false, true)) for (extra in listOf(false, true)) {
                val bytes = ByteArray(limit + if (extra) 1 else 0) { it.toByte() }
                var offset = 0
                val stream = object : InputStream() {
                    override fun read(): Int = error("Expected bounded bulk read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        assertTrue(len > 0 && len <= limit - offset + 1)
                        if (offset >= bytes.size) return -1
                        val n = minOf(len, 257, bytes.size - offset)
                        bytes.copyInto(b, off, offset, offset + n)
                        offset += n
                        return n
                    }
                }
                val output = ByteArrayOutputStream()
                val expected = if (known) limit.toLong() else -1L
                if (extra) {
                    assertThrows(GameArchiveException::class.java) {
                        copyStagedGameRom(stream, output, expected, limit.toLong(), null) { }
                    }
                    assertEquals(limit + 1, offset)
                    assertTrue(output.size() <= limit)
                } else {
                    assertEquals(limit.toLong(), copyStagedGameRom(stream, output, expected, limit.toLong(), null) { })
                    assertArrayEquals(bytes, output.toByteArray())
                }
            }
        }
    }

    @Test fun interruptionDuringReadOrWriteStopsBeforeNextPublication() {
        for (duringRead in listOf(false, true)) {
            val stream = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (duringRead) Thread.currentThread().interrupt() }
            }
            val output = object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    super.write(b, off, len)
                    if (!duringRead) Thread.currentThread().interrupt()
                }
            }
            var progress = 0
            try {
                assertThrows(InterruptedIOException::class.java) {
                    copyStagedGameRom(stream, output, 3, 3, null) { progress++ }
                }
                assertEquals(0, progress)
                assertEquals(if (duringRead) 0 else 3, output.size())
            } finally { Thread.interrupted() }
        }
    }


    @Test fun invalidCrcNeverReadsOrCreatesStage() {
        for (crc in listOf(Long.MIN_VALUE, -1L, 0x100000000L, Long.MAX_VALUE)) {
            var closed = false
            val input = object : InputStream() {
                override fun read(): Int = error("Invalid CRC must not read")
                override fun close() { closed = true }
            }
            val output = ByteArrayOutputStream()
            assertThrows(GameArchiveException::class.java) {
                copyStagedGameRom(input, output, 3, 3, crc) { error("Unexpected progress") }
            }
            assertEquals(0, output.size())
            assertThrows(GameArchiveException::class.java) {
                publishStagedGameRom(input, { error("Invalid CRC must not create target") }, 3, 3, crc) {}
            }
            assertTrue(closed)
        }
    }

    @Test fun decoderCloseCannotPublishChangedStageLength() {
        val root = java.nio.file.Files.createTempDirectory("stage-length").toFile()
        val target = java.io.File(root, "rom.bin")
        val previous = byteArrayOf(9, 8)
        val bytes = byteArrayOf(1, 2, 3)
        try {
            for (length in listOf(0L, 2L, 4L)) {
                target.writeBytes(previous)
                val input = object : ByteArrayInputStream(bytes) {
                    override fun close() {
                        val stage = root.listFiles()!!.single { it.name.endsWith(".partial") }
                        java.io.RandomAccessFile(stage, "rw").use { it.setLength(length) }
                    }
                }
                assertThrows(GameArchiveException::class.java) {
                    publishStagedGameRom(input, { target }, 3, 3, null) {}
                }
                assertArrayEquals(previous, target.readBytes())
                assertEquals(listOf(target), root.listFiles()!!.toList())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun decoderCloseCannotPublishSameLengthReplacementOrSymlink() {
        val root = java.nio.file.Files.createTempDirectory("stage-identity").toFile()
        val target = java.io.File(root, "rom.bin")
        val previous = byteArrayOf(9, 8)
        val bytes = byteArrayOf(1, 2, 3)
        val replacement = java.io.File(root, "replacement.bin")
        try {
            for (symlink in listOf(false, true)) {
                target.writeBytes(previous)
                replacement.writeBytes(byteArrayOf(4, 5, 6))
                if (!symlink && java.nio.file.Files.readAttributes(replacement.toPath(),
                        java.nio.file.attribute.BasicFileAttributes::class.java).fileKey() == null) continue
                val input = object : ByteArrayInputStream(bytes) {
                    override fun close() {
                        val stage = root.listFiles()!!.single { it.name.endsWith(".partial") }
                        if (symlink) {
                            java.nio.file.Files.delete(stage.toPath())
                            java.nio.file.Files.createSymbolicLink(stage.toPath(), replacement.toPath())
                        } else {
                            java.nio.file.Files.move(replacement.toPath(), stage.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        }
                    }
                }
                assertThrows(GameArchiveException::class.java) {
                    publishStagedGameRom(input, { target }, 3, 3, null) {}
                }
                assertArrayEquals(previous, target.readBytes())
                // The old staging name is now foreign: failed publication must not unlink it.
                val foreign = root.listFiles()!!.single { it.name.endsWith(".partial") }
                assertArrayEquals(byteArrayOf(4, 5, 6), foreign.readBytes())
                assertEquals(symlink, java.nio.file.Files.isSymbolicLink(foreign.toPath()))
                java.nio.file.Files.delete(foreign.toPath())
                if (symlink) assertArrayEquals(byteArrayOf(4, 5, 6), replacement.readBytes())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun archiveOwnerMustCloseBeforeCommitAndSourceMustStillMatch() {
        val root = java.nio.file.Files.createTempDirectory("stage-owner").toFile()
        val target = java.io.File(root, "rom.bin")
        val previous = byteArrayOf(9, 8)
        val bytes = byteArrayOf(1, 2, 3)
        try {
            for (mode in 0..5) {
                target.writeBytes(previous)
                var ownerClosed = false
                var sourceVerified = false
                val owner = java.io.Closeable {
                    assertArrayEquals(previous, target.readBytes())
                    assertEquals(1, root.listFiles()!!.count { it.name.endsWith(".partial") })
                    ownerClosed = true
                    if (mode == 1) throw java.io.IOException("container close failure")
                    if (mode == 2) Thread.currentThread().interrupt()
                    if (mode == 4) {
                        val partial = root.listFiles()!!.single { it.name.endsWith(".partial") }
                        java.io.RandomAccessFile(partial, "rw").use { it.setLength(1) }
                    }
                    if (mode == 5) {
                        val partial = root.listFiles()!!.single { it.name.endsWith(".partial") }
                        val old = java.nio.file.Files.getLastModifiedTime(partial.toPath())
                        partial.writeBytes(byteArrayOf(4, 5, 6))
                        java.nio.file.Files.setLastModifiedTime(partial.toPath(),
                            java.nio.file.attribute.FileTime.fromMillis(old.toMillis() + 10_000))
                    }
                }
                val run = {
                    withGameRomStage(verifySource = {
                        assertTrue(ownerClosed)
                        sourceVerified = true
                        if (mode == 3) throw GameArchiveException("source length changed")
                    }) { transaction ->
                        owner.use {
                            transaction.prepare(ByteArrayInputStream(bytes), { target }, 3, 3, null) {}
                            assertArrayEquals(previous, target.readBytes())
                        }
                    }
                }
                try {
                    if (mode == 0) {
                        assertEquals(target, run())
                        assertArrayEquals(bytes, target.readBytes())
                    } else {
                        assertThrows(java.io.IOException::class.java) { val _ = run() }
                        assertArrayEquals(previous, target.readBytes())
                    }
                } finally { Thread.interrupted() }
                assertTrue(ownerClosed)
                assertEquals(mode !in 1..2, sourceVerified)
                assertEquals(listOf(target), root.listFiles()!!.toList())
            }
            assertNull(withGameRomStage(verifySource = { error("No candidate to publish") }) {})
        } finally { root.deleteRecursively() }
    }

    @Test fun wrappedCancellationDuringDecodeWriteOrProgressPropagates() {
        for (phase in 0..2) {
            val cancel = java.util.concurrent.CancellationException("stop")
            val wrapper = java.io.IOException("decoder", cancel)
            val input = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (phase == 0) throw wrapper
                    return super.read(b, off, len)
                }
            }
            val output = object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (phase == 1) throw wrapper
                    super.write(b, off, len)
                }
            }
            assertSame(cancel, assertThrows(java.util.concurrent.CancellationException::class.java) {
                copyStagedGameRom(input, output, 3, 3, null) { if (phase == 2) throw wrapper }
            })
            assertEquals(if (phase == 2) 3 else 0, output.size())
        }
    }
    @Test fun wrappedCloseCancellationKeepsPreviousRomAndRemovesOwnedStage() {
        val root = java.nio.file.Files.createTempDirectory("stage-wrapped-close").toFile()
        val target = java.io.File(root, "rom.bin")
        val previous = byteArrayOf(9, 8)
        val bytes = byteArrayOf(1, 2, 3)
        try {
            for (outer in listOf(false, true)) for (suppressed in listOf(false, true)) {
                target.writeBytes(previous)
                val cancel = java.util.concurrent.CancellationException("stop")
                val wrapper = java.io.IOException("close")
                if (suppressed) wrapper.addSuppressed(cancel) else wrapper.initCause(cancel)
                val input = object : ByteArrayInputStream(bytes) {
                    override fun close() { if (!outer) throw wrapper }
                }
                assertSame(cancel, assertThrows(java.util.concurrent.CancellationException::class.java) {
                    withGameRomStage {
                        java.io.Closeable { if (outer) throw wrapper }.use { _ ->
                            it.prepare(input, { target }, 3, 3, null) {}
                        }
                    }
                })
                assertArrayEquals(previous, target.readBytes())
                assertEquals(listOf(target), root.listFiles()!!.toList())
            }
        } finally { root.deleteRecursively() }
    }
}

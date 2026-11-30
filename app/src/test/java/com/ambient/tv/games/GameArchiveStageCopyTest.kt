package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.zip.CRC32

class GameArchiveStageCopyTest {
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
}

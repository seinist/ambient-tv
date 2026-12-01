package com.ambient.tv.games

import java.io.InputStream
import java.io.InterruptedIOException
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class GameGzipMetadataStreamTest {
    private fun stream(bulk: () -> Int, probe: () -> Int): InputStream = object : InputStream() {
        override fun read(): Int = probe()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            b[off] = 42
            return bulk()
        }
    }

    @Test fun eofProbeAcceptsOnlyTheInputStreamContract() {
        for (next in listOf(Int.MIN_VALUE, -2, 256, Int.MAX_VALUE)) {
            assertThrows(GameArchiveException::class.java) {
                readGzipMetadata(stream({ 1 }, { next }), 1, 1)
            }
        }
        for (next in -1..255) {
            val result = readGzipMetadata(stream({ 1 }, { next }), 1, 1)
            assertArrayEquals(byteArrayOf(42), result.prefix)
            assertEquals(1L, result.size)
            val expected = if (next == -1) CRC32().apply { update(42) }.value else null
            assertEquals(expected, result.crc)
        }
    }

    @Test fun cancellationAfterBulkReadTakesPrecedenceOverInvalidCountAndEof() {
        for (count in listOf(Int.MIN_VALUE, -2, -1, 0, 1, 2, Int.MAX_VALUE)) {
            for (limit in listOf(0L, 1L)) {
                try {
                    assertThrows(InterruptedIOException::class.java) {
                        readGzipMetadata(stream({
                            Thread.currentThread().interrupt()
                            count
                        }, { error("Unexpected EOF probe after cancellation") }), 1, limit)
                    }
                    assertTrue(Thread.currentThread().isInterrupted)
                } finally {
                    Thread.interrupted()
                }
            }
        }
    }

    @Test fun cancellationAfterEofProbeTakesPrecedenceOverInvalidByteAndEof() {
        for (next in listOf(-2, -1, 0, 255, 256)) {
            try {
                assertThrows(InterruptedIOException::class.java) {
                    readGzipMetadata(stream({ 1 }, {
                        Thread.currentThread().interrupt()
                        next
                    }), 1, 1)
                }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally {
                Thread.interrupted()
            }
        }
    }

    @Test fun preInterruptedScanNeverReadsEvenWithZeroBudget() {
        for (prefix in listOf(0, 1)) {
            try {
                Thread.currentThread().interrupt()
                assertThrows(InterruptedIOException::class.java) {
                    readGzipMetadata(stream({ error("Unexpected bulk read") },
                        { error("Unexpected EOF probe") }), prefix, 0)
                }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally {
                Thread.interrupted()
            }
        }
    }

    @Test fun prefixAndChecksumBudgetsRemainIndependentAcrossShortReads() {
        for (size in listOf(0, 1, 31, 8191, 8192, 8193, 65537, 73728, 73729)) {
            val raw = ByteArray(size) { (it * 31).toByte() }
            for (prefix in listOf(0, 1, 32, 8192, 73728)) {
                for (budget in listOf(0, 1, 32, 8192, 73728)) {
                    for (chunk in listOf(7, 8192, 65536)) {
                        var position = 0
                        var consumed = 0
                        val input = object : InputStream() {
                            override fun read(): Int {
                                if (position == size) return -1
                                consumed++
                                return raw[position++].toInt() and 255
                            }
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                if (position == size) return -1
                                val n = minOf(len, chunk, size - position)
                                raw.copyInto(b, off, position, position + n)
                                position += n
                                consumed += n
                                return n
                            }
                        }
                        val result = readGzipMetadata(input, prefix, budget.toLong())
                        assertArrayEquals(raw.copyOf(minOf(size, prefix)), result.prefix)
                        assertEquals(minOf(size, maxOf(prefix, budget)).toLong(), result.size)
                        val expected = if (size in 1..budget) CRC32().apply { update(raw) }.value else null
                        assertEquals(expected, result.crc)
                        assertTrue(consumed <= maxOf(prefix, budget) + 1)
                    }
                }
            }
        }
    }

    @Test fun wrappedIoCancellationIsNotAnInvalidGzipStream() {
        for (probe in listOf(false, true)) {
            val cause = java.nio.channels.ClosedByInterruptException()
            val failure = java.io.IOException(cause)
            try {
                val error = assertThrows(InterruptedIOException::class.java) {
                    readGzipMetadata(stream({ if (probe) 1 else throw failure }, { throw failure }), 1, 1)
                }
                assertSame(cause, error.cause)
                assertTrue(Thread.interrupted())
            } finally { Thread.interrupted() }
        }
    }
}

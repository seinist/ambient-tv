package com.ambient.tv.games.library

import com.ambient.tv.data.files.SeekableMedia
import java.io.IOException
import java.nio.channels.ClosedByInterruptException
import org.junit.Assert.*
import org.junit.Test

class GameRomProbeReaderTest {
    private class Source(val bytes: ByteArray, val chunk: Int = 8192, val delta: Long = 0,
                         val failure: IOException? = null, val fault: Int? = null) : SeekableMedia {
        var observations = 0
        var reads = 0
        override val size: Long get() = bytes.size.toLong() + if (++observations > 1) delta else 0
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            reads++
            failure?.let { throw it }
            fault?.let { return it }
            if (position >= bytes.size) return -1
            val n = minOf(count, chunk, bytes.size - position.toInt())
            bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
            return n
        }
        override fun close() = Unit
    }

    @Test fun exactWindowsHandleShortReadsAndOverflowSafeBounds() {
        val bytes = ByteArray(100000) { (it * 31).toByte() }
        for (count in listOf(1, 31, 8191, 8192, 8193, 65536)) {
            for (chunk in listOf(1, 7, 8192, 65536)) {
                val source = Source(bytes, chunk)
                assertArrayEquals(bytes.copyOfRange(123, 123 + count),
                    readRomProbeWindow(source, bytes.size.toLong(), 123, count))
                assertEquals(0, source.observations)
            }
        }
        val unused = Source(bytes)
        for ((offset, count) in listOf(-1L to 1, Long.MAX_VALUE to 4, 99999L to 2,
            0L to 0, 0L to -1, 0L to 65537)) {
            assertNull(readRomProbeWindow(unused, bytes.size.toLong(), offset, count))
        }
        assertEquals(0, unused.reads)
        for (fault in listOf(-2, -1, 0, 65537, Int.MAX_VALUE)) {
            assertThrows(IOException::class.java) {
                readRomProbeWindow(Source(bytes, fault = fault), bytes.size.toLong(), 0, 16)
            }
        }
    }

    @Test fun titleProbeKeepsFormatFallbackButPropagatesTransportAndSizeChanges() {
        val bytes = ByteArray(512)
        "GAME TITLE".toByteArray().copyInto(bytes, 0x134)
        for (chunk in 1..16) {
            val source = Source(bytes, chunk)
            assertEquals("GAME TITLE", readRomProbeTitle(source, bytes.size.toLong(), "gb", "game.gb"))
            assertEquals(2, source.observations)
        }
        val empty = Source(ByteArray(512))
        assertNull(readRomProbeTitle(empty, 512, "gb", "game.gb"))
        assertEquals(2, empty.observations)
        val short = Source(ByteArray(16))
        assertNull(readRomProbeTitle(short, 16, "gb", "game.gb"))
        assertEquals(0, short.reads)
        for (delta in listOf(-1L, 1L)) {
            assertThrows(IOException::class.java) {
                readRomProbeTitle(Source(bytes, delta = delta), 512, "gb", "game.gb")
            }
        }
        val failure = IOException("backend unavailable")
        assertSame(failure, assertThrows(IOException::class.java) {
            readRomProbeTitle(Source(bytes, failure = failure), 512, "gb", "game.gb")
        })
        try {
            val cause = ClosedByInterruptException()
            val error = assertThrows(InterruptedException::class.java) {
                readRomProbeTitle(Source(bytes, failure = IOException(cause)), 512, "gb", "game.gb")
            }
            assertSame(cause, error.cause?.cause)
            assertTrue(Thread.interrupted())
        } finally { Thread.interrupted() }
    }

    @Test fun closeMustFinishBeforeCatalogResultCanBePublished() {
        for (stage in listOf("normal", "open", "close", "close-error")) {
            var closed = false
            val failure = IOException("close failed")
            fun open(): SeekableMedia {
                if (stage == "open") Thread.currentThread().interrupt()
                return object : SeekableMedia {
                    override val size = 1L
                    override fun read(position: Long, buffer: ByteArray, count: Int) = 1
                    override fun close() {
                        closed = true
                        if (stage == "close") Thread.currentThread().interrupt()
                        if (stage == "close-error") throw failure
                    }
                }
            }
            fun read() = gameCatalogIo {
                open().use { GameRomChecksums.read("gb", 1, it) }
            }
            try {
                when (stage) {
                    "normal" -> assertNotNull(read().crc32)
                    "close-error" -> assertSame(failure, assertThrows(IOException::class.java) { read() })
                    else -> assertThrows(InterruptedException::class.java) { read() }
                }
                assertTrue(closed)
                assertEquals(stage in listOf("open", "close"), Thread.interrupted())
            } finally { Thread.interrupted() }
        }
    }

    @Test fun suppressedCloseInterruptionOverridesOrdinaryReadFailure() {
        val cause = ClosedByInterruptException()
        val primary = IOException("read failed")
        val media = object : SeekableMedia {
            override val size = 1L
            override fun read(position: Long, buffer: ByteArray, count: Int): Int = throw primary
            override fun close() { throw IOException(cause) }
        }
        try {
            val error = assertThrows(InterruptedException::class.java) {
                gameCatalogIo { media.use { GameRomChecksums.read("gb", 1, it) } }
            }
            assertSame(cause, error.cause?.cause)
            assertTrue(Thread.interrupted())
            assertEquals(1, primary.suppressed.size)
        } finally { Thread.interrupted() }

        val normal = IOException("read failed")
        val timeout = java.net.SocketTimeoutException("close timeout")
        normal.addSuppressed(timeout)
        timeout.addSuppressed(normal)
        assertSame(normal, assertThrows(IOException::class.java) {
            gameCatalogIo { throw normal }
        })
    }
}

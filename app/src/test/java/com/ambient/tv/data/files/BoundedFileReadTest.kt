package com.ambient.tv.data.files

import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test

class BoundedFileReadTest {
    private class Source(
        val bytes: ByteArray, override val size: Long, val chunk: Int = 7, val fault: Int? = null,
    ) : SeekableMedia {
        var calls = 0
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            calls++
            fault?.let { return it }
            if (position >= bytes.size) return -1
            val n = minOf(count, chunk, bytes.size - position.toInt())
            bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
            return n
        }
        override fun close() = Unit
    }

    @Test fun exactAndUnknownSizesPreserveAllBytes() {
        val bytes = ByteArray(257) { it.toByte() }
        for (chunk in 1..64) {
            for (size in listOf(257L, 0L, -1L)) {
                val source = Source(bytes, size, chunk)
                assertArrayEquals(bytes, readBoundedFile(source, 257))
                assertEquals((257 + chunk - 1) / chunk + if (size <= 0L) 1 else 0, source.calls)
            }
        }
        for (size in listOf(0L, -1L)) assertArrayEquals(ByteArray(0), readBoundedFile(Source(ByteArray(0), size), 0))
    }

    @Test fun rejectsOversizedTruncatedAndInvalidReads() {
        val bytes = ByteArray(257)
        for (size in listOf(257L, 0L, -1L)) {
            assertThrows(IOException::class.java) { readBoundedFile(Source(bytes, size), 256) }
        }
        assertThrows(IOException::class.java) { readBoundedFile(Source(bytes, 258), 258) }
        for (fault in listOf(0, -2, 999)) {
            assertThrows(IOException::class.java) { readBoundedFile(Source(bytes, 257, fault = fault), 257) }
        }
        assertThrows(IOException::class.java) { readBoundedFile(Source(bytes, -1), 0) }
        assertThrows(IllegalArgumentException::class.java) { readBoundedFile(Source(bytes, 257), -1) }
    }

    @Test fun interruptedReadDoesNotReturnPartialContent() {
        val source = Source(ByteArray(257), 257)
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { readBoundedFile(source, 257) }
            assertEquals(0, source.calls)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun lazyBlocksPreserveLargeShortReadsAndOneByteBudgetProbe() {
        for (size in listOf(8191, 8192, 8193, 65537, 262144)) {
            val bytes = ByteArray(size) { (it * 31).toByte() }
            for (chunk in listOf(1, 31, 4096, 8192, 65536)) {
                for (observed in listOf(size.toLong(), 0L, -1L)) {
                    assertArrayEquals(bytes, readBoundedFile(Source(bytes, observed, chunk), size))
                }
            }
        }
        var largestEnd = 0L
        val oversized = object : SeekableMedia {
            override val size = -1L
            override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                largestEnd = maxOf(largestEnd, position + count)
                return count
            }
            override fun close() = Unit
        }
        assertThrows(IOException::class.java) { readBoundedFile(oversized, 8193) }
        assertEquals(8194L, largestEnd)
    }

    @Test fun observedSizeChangesAndInterruptedCallbacksNeverPublishText() {
        val raw = ByteArray(37) { it.toByte() }
        for (initial in listOf(raw.size.toLong(), -1L, 0L)) {
            for (final in listOf(raw.size.toLong(), raw.size.toLong() + 1, -1L, 0L)) {
                val media = object : SeekableMedia {
                    var observations = 0
                    override val size: Long get() = if (++observations == 1) initial else final
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                        if (position == raw.size.toLong()) return -1
                        val n = minOf(count, raw.size - position.toInt())
                        raw.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
                        return n
                    }
                    override fun close() = Unit
                }
                val accepted = final == raw.size.toLong() || (initial <= 0L && final <= 0L)
                if (accepted) assertArrayEquals(raw, readBoundedFile(media, 100))
                else assertThrows(IOException::class.java) { readBoundedFile(media, 100) }
            }
        }
        for (stage in listOf("first", "read", "last")) {
            for (invalid in listOf(false, true)) {
                val media = object : SeekableMedia {
                    var observations = 0
                    override val size: Long
                        get() {
                            val cancel = (++observations == 1 && stage == "first") ||
                                (observations == 2 && stage == "last")
                            if (cancel) Thread.currentThread().interrupt()
                            return raw.size.toLong() + if (cancel && invalid) 100 else 0
                        }
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                        check(stage != "first")
                        if (stage == "read") Thread.currentThread().interrupt()
                        return if (stage == "read" && invalid) 0 else count
                    }
                    override fun close() = Unit
                }
                try {
                    assertThrows(InterruptedIOException::class.java) { readBoundedFile(media, 100) }
                    assertTrue(Thread.interrupted())
                } finally { Thread.interrupted() }
            }
        }
    }

    @Test fun textDecodeRunsOnlyAfterSuccessfulCloseAndHonorsInterrupt() {
        val raw = "test".toByteArray()
        for (stage in listOf("none", "open", "close", "close-error", "decode")) {
            var closed = false
            var decoded = false
            fun open(): SeekableMedia {
                if (stage == "open") Thread.currentThread().interrupt()
                return object : SeekableMedia {
                    override val size = raw.size.toLong()
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                        raw.copyInto(buffer, 0, position.toInt(), position.toInt() + count)
                        return count
                    }
                    override fun close() {
                        closed = true
                        if (stage == "close") Thread.currentThread().interrupt()
                        if (stage == "close-error") throw IOException("close failed")
                    }
                }
            }
            fun read(): String = readBoundedText(10, ::open) {
                assertTrue(closed)
                decoded = true
                if (stage == "decode") Thread.currentThread().interrupt()
                String(it)
            }
            try {
                when (stage) {
                    "none" -> assertEquals("test", read())
                    "close-error" -> assertThrows(IOException::class.java) { read() }
                    else -> assertThrows(InterruptedIOException::class.java) { read() }
                }
                assertTrue(closed)
                assertEquals(stage in listOf("none", "decode"), decoded)
                assertEquals(stage in listOf("open", "close", "decode"), Thread.interrupted())
            } finally { Thread.interrupted() }
        }
    }

    @Test fun ioFailureWithInterruptRetainsCauseAndNormalFailureKeepsIdentity() {
        for (stage in listOf("open", "size", "read", "close", "decode")) for (cancel in listOf(false, true)) {
            val failure = IOException("transport")
            fun fail(): Nothing {
                if (cancel) Thread.currentThread().interrupt()
                throw failure
            }
            fun open(): SeekableMedia {
                if (stage == "open") fail()
                return object : SeekableMedia {
                    override val size: Long get() = if (stage == "size") fail() else 1L
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int =
                        if (stage == "read") fail() else 1
                    override fun close() { if (stage == "close") fail() }
                }
            }
            try {
                val error = assertThrows(IOException::class.java) {
                    readBoundedText(10, ::open) { if (stage == "decode") fail() else "ok" }
                }
                if (cancel) {
                    assertTrue(error is InterruptedIOException)
                    assertSame(failure, error.cause)
                } else assertSame(failure, error)
                assertEquals(cancel, Thread.interrupted())
            } finally { Thread.interrupted() }
        }
    }
}

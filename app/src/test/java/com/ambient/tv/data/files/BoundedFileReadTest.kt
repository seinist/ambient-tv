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
}

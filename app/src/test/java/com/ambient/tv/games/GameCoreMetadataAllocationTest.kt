package com.ambient.tv.games

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test

class GameCoreMetadataAllocationTest {
    @Test fun exactSizeReadsReuseTheResultBufferAndProbeSeparately() {
        for (size in listOf(0, 1, 7, 127, 8191, 8192, 8193, 65536)) {
            for (delta in -2..2) for (chunk in listOf(1, 7, 8192)) {
                val actual = size + delta
                if (actual < 0) continue
                val source = ByteArray(actual) { (it * 31).toByte() }
                var consumed = 0
                var dataBuffer: ByteArray? = null
                var probes = 0
                val stream = object : InputStream() {
                    override fun read(): Int = error("Unexpected scalar read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        assertTrue(len in 1..8192)
                        if (consumed < size) {
                            assertEquals(size, b.size)
                            assertEquals(consumed, off)
                            assertTrue(len <= size - consumed)
                            if (dataBuffer == null) dataBuffer = b else assertSame(dataBuffer, b)
                        } else {
                            assertEquals(1, b.size)
                            assertEquals(0, off)
                            assertEquals(1, len)
                            probes++
                        }
                        if (consumed == actual) return -1
                        val count = minOf(actual - consumed, chunk, len)
                        source.copyInto(b, off, consumed, consumed + count)
                        consumed += count
                        return count
                    }
                }
                if (actual == size) {
                    val result = readCoreLocalMetadataBytes(stream, size)
                    assertArrayEquals(source, result)
                    if (size > 0) assertSame(dataBuffer, result)
                    assertEquals(1, probes)
                } else {
                    assertThrows(IOException::class.java) { readCoreLocalMetadataBytes(stream, size) }
                }
                assertEquals(minOf(actual, size + 1), consumed)
            }
        }
    }

    @Test fun invalidReadCountsAndInterruptsAreRejected() {
        for (size in listOf(0, 1, 7, 8193)) {
            for (bad in listOf(-2, 0, 8193)) {
                val stream = object : InputStream() {
                    override fun read(): Int = error("Unexpected scalar read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int = bad
                }
                assertThrows(IOException::class.java) { readCoreLocalMetadataBytes(stream, size) }
            }
            val interrupted = object : InputStream() {
                override fun read(): Int = error("Unexpected scalar read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    Thread.currentThread().interrupt()
                    return -1
                }
            }
            try {
                assertThrows(InterruptedIOException::class.java) {
                    readCoreLocalMetadataBytes(interrupted, size)
                }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        }
    }

    @Test fun exactUtf8EncodingMatchesJdkAcrossWindowBoundariesAndBudgets() {
        val random = kotlin.random.Random(594)
        val cases = mutableListOf("", "a", "é", "☃", "😀",
            "x".repeat(4095) + "😀" + "é".repeat(4096),
            "😀".repeat(8193), "☃".repeat(8193))
        repeat(500) {
            cases += buildString {
                repeat(random.nextInt(0, 1000)) {
                    var cp = random.nextInt(0x110000)
                    if (cp in 0xD800..0xDFFF) cp = 0xfffd
                    appendCodePoint(cp)
                }
            }
        }
        for (text in cases) {
            val expected = text.toByteArray(Charsets.UTF_8)
            assertArrayEquals(expected, encodeCoreLocalMetadata(text, maxOf(1, expected.size)))
            assertArrayEquals(expected, encodeCoreLocalMetadata(text, Int.MAX_VALUE))
            if (expected.size > 1) assertThrows(IOException::class.java) {
                encodeCoreLocalMetadata(text, expected.size - 1)
            }
        }
        for (bad in listOf("\uD800", "\uDC00", "x".repeat(4095) + "\uD800x",
            "😀".repeat(4096) + "\uDC00")) {
            assertThrows(IOException::class.java) { encodeCoreLocalMetadata(bad, Int.MAX_VALUE) }
        }
    }

    @Test fun encodingChecksCancellationDuringBothPasses() {
        val text = "a".repeat(4095) + "😀é☃".repeat(8193)
        var checkpoints = 0
        encodeCoreLocalMetadata(text, 128 * 1024) { checkpoints++ }
        assertTrue(checkpoints > 10)
        for (point in 1..checkpoints) {
            var calls = 0
            val cancelled = java.util.concurrent.CancellationException()
            assertSame(cancelled, runCatching {
                encodeCoreLocalMetadata(text, 128 * 1024) {
                    if (++calls == point) throw cancelled
                }
            }.exceptionOrNull())
            assertEquals(point, calls)
        }
    }
}

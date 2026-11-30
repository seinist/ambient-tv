package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException

class GameRomCopyTest {
    private class Source(val bytes: ByteArray, val chunk: Int,
                         override val size: Long = bytes.size.toLong(),
                         val fault: Int? = null) : SeekableMedia {
        var calls = 0
        var maxEnd = 0L
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            calls++
            maxEnd = maxOf(maxEnd, position + count)
            fault?.let { return it }
            if (position >= bytes.size) return -1
            val n = minOf(count, chunk, bytes.size - position.toInt())
            bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
            return n
        }
        override fun close() = Unit
    }

    @Test fun boundedCopiesPreserveBytesWithoutAnExtraEofRequest() {
        val bytes = ByteArray(257) { it.toByte() }
        for (chunk in 1..64) {
            val source = Source(bytes, chunk)
            val output = ByteArrayOutputStream()
            var progress = 0f
            assertEquals(257L, copyGameMedia(source, 257, 257, false, output, {}, { progress = it!! }))
            assertArrayEquals(bytes, output.toByteArray())
            assertEquals((257 + chunk - 1) / chunk, source.calls)
            assertTrue(source.maxEnd <= 257L)
            assertEquals(1f, progress, 0f)
        }
    }

    @Test fun staleSizesAndTruncatedOrStalledSourcesAreNotCompleted() {
        val bytes = ByteArray(257)
        for (source in listOf(Source(bytes, 3, 300), Source(bytes, 3, 257, 0),
                Source(bytes, 3, 257, -2), Source(bytes, 3, 257, 999))) {
            assertThrows(IOException::class.java) {
                copyGameMedia(source, 257, 300, false, ByteArrayOutputStream(), {}, {})
            }
        }
        assertThrows(IOException::class.java) {
            copyGameMedia(Source(bytes, 3, 300), 300, 300, false, ByteArrayOutputStream(), {}, {})
        }
        assertThrows(IOException::class.java) {
            copyGameMedia(Source(bytes, 3), 257, 256, false, ByteArrayOutputStream(), {}, {})
        }
        assertThrows(IOException::class.java) {
            copyGameMedia(Source(ByteArray(0), 1), 0, 1, false, ByteArrayOutputStream(), {}, {})
        }
        assertEquals(0L, copyGameMedia(Source(ByteArray(0), 1), 0, 0, true, ByteArrayOutputStream(), {}, {}))
    }

    @Test fun unknownSourceLengthVerifiesListingAtEof() {
        val bytes = ByteArray(257) { it.toByte() }
        for (size in listOf(0L, -1L)) {
            val source = Source(bytes, 7, size)
            val output = ByteArrayOutputStream()
            assertEquals(257L, copyGameMedia(source, 257, 257, false, output, {}, {}))
            assertArrayEquals(bytes, output.toByteArray())
            assertEquals(38, source.calls)
            assertThrows(IOException::class.java) {
                copyGameMedia(Source(bytes, 7, size), 256, 256, false, ByteArrayOutputStream(), {}, {})
            }
            assertThrows(IOException::class.java) {
                copyGameMedia(Source(bytes, 7, size), 258, 258, false, ByteArrayOutputStream(), {}, {})
            }
        }
        // Engine assets can legitimately be empty, but an unknown-size source must prove it.
        assertEquals(0L, copyGameMedia(Source(ByteArray(0), 1, -1), 0, 0, true,
            ByteArrayOutputStream(), {}, {}))
        assertThrows(IOException::class.java) {
            copyGameMedia(Source(bytes, 1, -1), 0, 0, true, ByteArrayOutputStream(), {}, {})
        }
        assertThrows(IOException::class.java) {
            copyGameMedia(Source(bytes, 7, -1), 256, 256, true, ByteArrayOutputStream(), {}, {})
        }
    }

    @Test fun exactCopiesProbeKnownLengthWithoutWritingExtraBytes() {
        for (size in 0..64) for (delta in -1..1) {
            if (size + delta < 0) continue
            val bytes = ByteArray(size + delta) { it.toByte() }
            val source = Source(bytes, 7, size.toLong())
            val output = ByteArrayOutputStream()
            if (delta == 0) {
                assertEquals(size.toLong(), copyGameMedia(source, size.toLong(), size.toLong(),
                    true, output, {}, {}))
                assertArrayEquals(bytes, output.toByteArray())
                assertEquals(size.toLong() + 1, source.maxEnd)
            } else {
                assertThrows(IOException::class.java) {
                    copyGameMedia(source, size.toLong(), size.toLong(), true, output, {}, {})
                }
                assertTrue(output.size() <= size)
            }
        }
    }

    @Test fun unknownSizeCannotExceedBudgetAndCancellationPropagates() {
        val bytes = ByteArray(257)
        for (size in listOf(0L, -1L)) {
            val source = Source(bytes, 7, size)
            val output = ByteArrayOutputStream()
            assertEquals(257L, copyGameMedia(source, 0, 257, false, output, {}, {}))
            assertArrayEquals(bytes, output.toByteArray())
            assertEquals(38, source.calls)
            assertThrows(IOException::class.java) {
                copyGameMedia(Source(bytes, 7, size), 0, 256, false, ByteArrayOutputStream(), {}, {})
            }
        }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            copyGameMedia(Source(bytes, 1), 257, 257, false, ByteArrayOutputStream(),
                { if (++checks == 3) throw CancellationException() }, {})
        }
    }
}

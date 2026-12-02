package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException

class GameArchiveDecoderCopyTest {
    @Test fun preservesShortReadsAndRejectsMalformedCounts() {
        for (capacity in 1..32) {
            val data = ByteArray(97) { it.toByte() }
            val out = ByteArrayOutputStream()
            var offset = 0
            copyGameArchiveDecodedEntry("test", ByteArray(capacity), { buffer ->
                if (offset == data.size) -1 else minOf(buffer.size, data.size - offset).also {
                    data.copyInto(buffer, 0, offset, offset + it)
                    offset += it
                }
            }) { bytes, count -> out.write(bytes, 0, count) }
            assertArrayEquals(data, out.toByteArray())
            for (count in listOf(-2, 0, capacity + 1, Int.MAX_VALUE)) {
                assertThrows(GameArchiveException::class.java) {
                    copyGameArchiveDecodedEntry("test", ByteArray(capacity), { count }) { _, _ ->
                        error("Invalid decoder count reached output")
                    }
                }
            }
        }
    }

    @Test fun cancellationWinsOverDecoderEofAndMalformedCount() {
        for (count in listOf(-2, -1, 0, 1, 8, 9, Int.MAX_VALUE)) {
            try {
                assertThrows(InterruptedIOException::class.java) {
                    copyGameArchiveDecodedEntry("test", ByteArray(8), {
                        Thread.currentThread().interrupt()
                        count
                    }) { _, _ -> error("Cancelled decoder reached output") }
                }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        }
    }

    @Test fun cancellationAfterWritePreventsNextDecoderRead() {
        var reads = 0
        try {
            assertThrows(InterruptedIOException::class.java) {
                copyGameArchiveDecodedEntry("test", ByteArray(8), { reads++; 1 }) { _, _ ->
                    Thread.currentThread().interrupt()
                }
            }
            assertEquals(1, reads)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally { Thread.interrupted() }
    }
    @Test fun wrappedDecoderAndOutputCancellationAreNotOrdinaryIoErrors() {
        for (duringRead in listOf(false, true)) {
            val cancel = java.util.concurrent.CancellationException("stop")
            val failure = java.io.IOException("adapter").apply { addSuppressed(cancel) }
            assertSame(cancel, assertThrows(java.util.concurrent.CancellationException::class.java) {
                copyGameArchiveDecodedEntry("test", ByteArray(8), {
                    if (duringRead) throw failure
                    1
                }) { _, _ -> throw failure }
            })
        }
    }
}

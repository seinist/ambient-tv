package com.ambient.tv.games.metadata

import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.junit.Assert.*
import org.junit.Test

class GameSidecarInputTest {
    @Test fun nonzeroOffsetsReuseBoundedScratchAndPreserveUnwrittenBytes() {
        val size = 100_000
        val data = ByteArray(size) { (it * 31).toByte() }
        var previous: ByteArray? = null
        var position = 0
        val source = GameSidecarInput(size.toLong(), {}) { at, target, count ->
            assertEquals(position.toLong(), at)
            assertTrue(count <= 32 * 1024)
            previous?.let { assertSame(it, target) }
            previous = target
            data.copyInto(target, 0, position, position + count)
            position += count
            count
        }
        while (position < size) {
            val before = position
            val buffer = ByteArray(50_002) { 0x55 }
            val n = source.read(buffer, 1, 50_000)
            assertArrayEquals(data.copyOfRange(before, before + n), buffer.copyOfRange(1, n + 1))
            assertEquals(0x55.toByte(), buffer[0])
            assertEquals(0x55.toByte(), buffer[n + 1])
        }
        assertEquals(-1, source.read())
        assertEquals(0, source.read(ByteArray(0)))
    }

    @Test fun invalidReadsNeverAdvanceTheLogicalPosition() {
        for (invalid in listOf(-2, -1, 0, 9, Int.MAX_VALUE)) {
            var result = invalid
            val source = GameSidecarInput(8, {}) { position, buffer, _ ->
                assertEquals(0L, position)
                buffer[0] = 42
                result
            }
            assertThrows(IOException::class.java) { source.read(ByteArray(8)) }
            result = 1
            assertEquals(42, source.read())
        }
        assertThrows(IOException::class.java) { GameSidecarInput(-1, {}) { _, _, _ -> 0 } }
    }

    @Test fun cancellationAndInterruptDuringReadAreNotSuccessfulReads() {
        val job = Job()
        val cancelled = GameSidecarInput(8, { job.ensureActive() }) { _, _, _ -> job.cancel(); 1 }
        assertThrows(CancellationException::class.java) { cancelled.read() }
        val interrupted = GameSidecarInput(8, {}) { _, _, _ -> Thread.currentThread().interrupt(); 1 }
        try {
            assertThrows(InterruptedIOException::class.java) { interrupted.read() }
        } finally { Thread.interrupted() }
    }
}

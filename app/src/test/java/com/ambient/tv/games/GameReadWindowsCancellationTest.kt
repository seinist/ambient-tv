package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test

class GameReadWindowsCancellationTest {
    @Test fun interruptedReadIsNotPublishedEvenWhenBackendReturnsAnInvalidCount() {
        for (fault in listOf(-2, -1, 0, 1, 4096, 4097, Int.MAX_VALUE)) {
            var calls = 0
            var cancel = true
            val media = object : SeekableMedia {
                override val size = 4096L
                override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                    calls++
                    buffer.fill(if (cancel) 0x11 else 0x22)
                    if (cancel) {
                        Thread.currentThread().interrupt()
                        return fault
                    }
                    return count
                }
                override fun close() = Unit
            }
            val windows = GameReadWindows(media, 4096, 1)
            val output = ByteArray(4096)
            try {
                assertThrows(InterruptedIOException::class.java) {
                    windows.read(0, output, output.size)
                }
                assertTrue(Thread.currentThread().isInterrupted)
                assertEquals(1, calls)
            } finally { Thread.interrupted() }
            cancel = false
            assertEquals(output.size, windows.read(0, output, output.size))
            assertEquals(2, calls)
            assertTrue(output.all { it == 0x22.toByte() })
        }
    }

    @Test fun interruptedCachedAndEmptyRequestsDoNotSucceed() {
        var calls = 0
        val media = object : SeekableMedia {
            override val size = 4096L
            override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                calls++
                buffer.fill(0x33)
                return count
            }
            override fun close() = Unit
        }
        val windows = GameReadWindows(media, 4096, 1)
        val output = ByteArray(16)
        assertEquals(16, windows.read(0, output, 16))
        for ((offset, count) in listOf(0L to 16, 0L to 0, 4096L to 16, Long.MAX_VALUE to 16)) {
            try {
                Thread.currentThread().interrupt()
                assertThrows(InterruptedIOException::class.java) { windows.read(offset, output, count) }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        }
        assertEquals(16, windows.read(0, output, 16))
        assertEquals(0, windows.read(4096, output, 16))
        assertEquals(1, calls)
    }
}

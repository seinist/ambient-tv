package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

class GameLaunchHeaderTest {
    private class Source(private val bytes: ByteArray, private val chunk: Int, private val declared: Long = bytes.size.toLong()) : SeekableMedia {
        override val size = declared
        var readBytes = 0
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(count, chunk, bytes.size - position.toInt())
            bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
            readBytes += n
            return n
        }
        override fun close() = Unit
    }

    @Test fun authoritativeDiscAndWadHeadersSurvivePartialReadsBeforeLaunch() {
        val wii = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN).putInt(0x18, 0x5D1C9EA3).array()
        val cube = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN).putInt(0x1c, 0xC2339F3D.toInt()).array()
        val doom = "IWAD".toByteArray() + ByteArray(60)
        val wad = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN).putInt(0, 0x20).putShort(4, 0x4973.toShort()).array()
        for ((filename, data, system) in listOf(Triple("game.iso", wii, "wii"),
                Triple("game.iso", cube, "gamecube"), Triple("game.wad", doom, "doom"), Triple("game.wad", wad, "wii"))) {
            for (chunk in 1..32) {
                val source = Source(data, chunk)
                val header = readGameLaunchHeader(source, filename)
                assertEquals(system, GameSystems.forDiscHeader(filename, header)?.id)
                assertEquals(32, source.readBytes)
            }
        }
        assertEquals("doom", GameSystems.forDiscHeader("tiny.wad",
            readGameLaunchHeader(Source("IWAD".toByteArray(), 1), "tiny.wad"))?.id)
    }

    @Test fun malformedSizesAndOversizedReadsCannotProduceAHeader() {
        for (size in listOf(Long.MIN_VALUE, -4294967264L, -1L, 0L, 3L)) {
            assertThrows(IOException::class.java) {
                readGameLaunchHeader(Source(ByteArray(32), 1, size), "game.wad")
            }
        }
        for (fault in listOf(-2, -1, 0, 5, 32, Int.MAX_VALUE)) {
            val media = object : SeekableMedia {
                override val size = 4L
                override fun read(position: Long, buffer: ByteArray, count: Int) = fault
                override fun close() = Unit
            }
            assertThrows(IOException::class.java) { readGameLaunchHeader(media, "game.wad") }
        }
    }

    @Test fun socketTimeoutsAllowFallbackButWrappedCancellationPropagates() {
        rethrowDirectGameCancellation(java.net.SocketTimeoutException())
        rethrowDirectGameCancellation(IOException(java.net.SocketTimeoutException()))
        rethrowDirectGameCancellation(IOException("ordinary IO error"))
        val cancelled = CancellationException()
        assertSame(cancelled, assertThrows(CancellationException::class.java) {
            rethrowDirectGameCancellation(IOException(cancelled))
        })
        val interrupted = java.io.InterruptedIOException()
        assertSame(interrupted, assertThrows(java.io.InterruptedIOException::class.java) {
            rethrowDirectGameCancellation(IOException(interrupted))
        })
        try {
            val cause = InterruptedException()
            assertSame(cause, assertThrows(InterruptedException::class.java) {
                rethrowDirectGameCancellation(IOException(cause))
            })
            assertTrue(Thread.currentThread().isInterrupted)
        } finally { Thread.interrupted() }
        try {
            Thread.currentThread().interrupt()
            assertThrows(java.io.InterruptedIOException::class.java) {
                rethrowDirectGameCancellation(java.net.SocketTimeoutException())
            }
        } finally { Thread.interrupted() }
    }

    @Test fun changedSizeOrCancellationDuringIoCannotPublishHeader() {
        for (chunk in 1..32) {
            for (finalSize in listOf(63L, 65L)) {
                val media = object : SeekableMedia {
                    var stats = 0
                    override val size: Long get() = if (++stats == 1) 64L else finalSize
                    override fun read(position: Long, buffer: ByteArray, count: Int) = minOf(chunk, count)
                    override fun close() = Unit
                }
                assertThrows(IOException::class.java) { readGameLaunchHeader(media, "game.iso") }
            }
            for (fault in listOf(-1, 0, Int.MAX_VALUE)) {
                val media = object : SeekableMedia {
                    override val size = 64L
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                        Thread.currentThread().interrupt()
                        return fault
                    }
                    override fun close() = Unit
                }
                try {
                    assertThrows(java.io.InterruptedIOException::class.java) {
                        readGameLaunchHeader(media, "game.iso")
                    }
                    assertTrue(Thread.currentThread().isInterrupted)
                } finally { Thread.interrupted() }
            }
        }
        val untouched = object : SeekableMedia {
            override val size: Long get() = error("Stat must not run after cancellation")
            override fun read(position: Long, buffer: ByteArray, count: Int): Int = error("Unexpected read")
            override fun close() = Unit
        }
        assertThrows(CancellationException::class.java) {
            readGameLaunchHeader(untouched, "game.iso") { throw CancellationException() }
        }
    }

    @Test fun truncatedOrCancelledHeaderNeverBecomesAFolderGuess() {
        assertThrows(IOException::class.java) { readGameLaunchHeader(Source(ByteArray(31), 3), "game.iso") }
        assertThrows(IOException::class.java) { readGameLaunchHeader(Source(ByteArray(10), 3, 64), "game.iso") }
        assertThrows(IOException::class.java) { readGameLaunchHeader(Source(ByteArray(10), 3, 64), "game.wad") }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            readGameLaunchHeader(Source(ByteArray(64), 1), "game.iso") {
                if (++checks == 3) throw CancellationException()
            }
        }
    }

    @Test fun closedChannelInterruptionNeverTriggersFallback() {
        for (wrapped in listOf(false, true)) {
            val cause = java.nio.channels.ClosedByInterruptException()
            try {
                val thrown = assertThrows(java.io.InterruptedIOException::class.java) {
                    rethrowDirectGameCancellation(if (wrapped) IOException(cause) else cause)
                }
                assertSame(cause, thrown.cause)
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        }
        rethrowDirectGameCancellation(java.nio.channels.ClosedChannelException())
    }

    @Test fun wrappedIoCancellationPropagatesFromEveryHeaderCallback() {
        for (stage in listOf("initial", "read", "final")) {
            for (wrapped in listOf(false, true)) {
                val cause = java.nio.channels.ClosedByInterruptException()
                fun fail(): Nothing = throw if (wrapped) IOException(cause) else cause
                val media = object : SeekableMedia {
                    var observations = 0
                    override val size: Long
                        get() {
                            if (++observations == if (stage == "initial") 1 else if (stage == "final") 2 else -1) fail()
                            return 64L
                        }
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int =
                        if (stage == "read") fail() else count
                    override fun close() = Unit
                }
                try {
                    val error = assertThrows(java.io.InterruptedIOException::class.java) {
                        readGameLaunchHeader(media, "game.iso")
                    }
                    assertSame(cause, error.cause)
                    assertTrue(Thread.interrupted())
                } finally { Thread.interrupted() }
            }
        }
        val timeout = java.net.SocketTimeoutException("ordinary timeout")
        val media = object : SeekableMedia {
            override val size = 64L
            override fun read(position: Long, buffer: ByteArray, count: Int): Int = throw timeout
            override fun close() = Unit
        }
        assertSame(timeout, assertThrows(java.net.SocketTimeoutException::class.java) {
            readGameLaunchHeader(media, "game.iso")
        })
    }
}

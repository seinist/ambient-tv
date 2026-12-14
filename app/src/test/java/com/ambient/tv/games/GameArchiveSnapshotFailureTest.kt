package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class GameArchiveSnapshotFailureTest {
    private class Source : SeekableMedia {
        var length = 8L
        var calls = 0
        var readAction: () -> Int = { 1 }
        var sizeAction: () -> Unit = {}
        override val size: Long get() { sizeAction(); return length }
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            calls++
            return readAction()
        }
        override fun close() = Unit
    }

    @Test fun strictReadViolationRemainsTerminalEvenWhenDecoderRecovers() {
        for (invalid in listOf(Int.MIN_VALUE, -1, 0, 5, Int.MAX_VALUE)) {
            val media = Source()
            assertThrows(GameArchiveException::class.java) {
                withArchiveMediaSnapshot<String>(media) { snapshot ->
                    media.readAction = { invalid }
                    val original = assertThrows(GameArchiveException::class.java) { snapshot.read(0, ByteArray(4), 4) }
                    media.readAction = { 4 }
                    val later = assertThrows(GameArchiveException::class.java) { snapshot.read(0, ByteArray(4), 4) }
                    assertNotSame(original, later)
                    assertEquals(1, media.calls)
                    "buffered metadata"
                }
            }
        }
    }

    @Test fun failedPostReadSizeCheckCannotEraseAnObservedStrictViolation() {
        for (invalid in listOf(-1, 0, 5)) {
            val media = Source()
            assertThrows(GameArchiveException::class.java) {
                withArchiveMediaSnapshot<String>(media) { snapshot ->
                    media.readAction = {
                        media.sizeAction = { throw SocketTimeoutException() }
                        invalid
                    }
                    assertThrows(SocketTimeoutException::class.java) { snapshot.read(0, ByteArray(4), 4) }
                    media.sizeAction = {}
                    assertThrows(GameArchiveException::class.java) { snapshot.checkedSize() }
                    "buffered metadata"
                }
            }
        }
    }

    @Test fun validShortReadsOptionalProbeFailuresAndUninterruptedTimeoutRemainRecoverable() {
        val media = Source()
        val result = withArchiveMediaSnapshot<String>(media) { snapshot ->
            for (invalid in listOf(-1, 0, 5)) {
                media.readAction = { invalid }
                assertEquals(invalid, snapshot.read(0, ByteArray(4), 4, allowShortFailure = true))
                assertEquals(8L, snapshot.checkedSize())
            }
            media.readAction = { throw SocketTimeoutException() }
            assertThrows(SocketTimeoutException::class.java) { snapshot.read(0, ByteArray(4), 4) }
            media.readAction = { 2 }
            assertEquals(2, snapshot.read(0, ByteArray(4), 4))
            assertThrows(GameArchiveException::class.java) { snapshot.read(7, ByteArray(4), 4) }
            assertEquals(2, snapshot.read(2, ByteArray(4), 4))
            "valid metadata"
        }
        assertEquals("valid metadata", result)
    }

    @Test fun swallowedInterruptRemainsCancellationAfterFlagIsCleared() {
        val media = Source()
        try {
            assertThrows(InterruptedIOException::class.java) {
                withArchiveMediaSnapshot<String>(media) { snapshot ->
                    media.readAction = { Thread.currentThread().interrupt(); 1 }
                    assertThrows(InterruptedIOException::class.java) { snapshot.read(0, ByteArray(4), 4) }
                    assertTrue(Thread.interrupted())
                    assertThrows(InterruptedIOException::class.java) { snapshot.checkedSize() }
                    "buffered metadata"
                }
            }
        } finally { Thread.interrupted() }
    }

    @Test fun backendCancellationExceptionsCannotBeConvertedIntoMetadata() {
        for (error in listOf(InterruptedIOException(), ClosedByInterruptException(), InterruptedException(), CancellationException())) {
            val media = Source()
            try {
                val expected = if (error is CancellationException) CancellationException::class.java else InterruptedIOException::class.java
                assertThrows(expected) {
                    withArchiveMediaSnapshot<String>(media) { snapshot ->
                        media.readAction = { throw error }
                        assertThrows(Exception::class.java) { snapshot.read(0, ByteArray(4), 4) }
                        Thread.interrupted()
                        "buffered metadata"
                    }
                }
            } finally { Thread.interrupted() }
        }
        val media = Source()
        assertThrows(CancellationException::class.java) {
            withArchiveMediaSnapshot<String>(media) { snapshot ->
                media.sizeAction = { throw CancellationException() }
                assertThrows(CancellationException::class.java) { snapshot.checkedSize() }
                media.sizeAction = {}
                "buffered metadata"
            }
        }
    }
    @Test fun wrappedOrSuppressedCancellationCannotBeConvertedIntoMetadata() {
        for (suppressed in listOf(false, true)) for (timeout in listOf(false, true)) {
            for (cause in listOf(InterruptedIOException(), ClosedByInterruptException(),
                InterruptedException(), CancellationException())) {
                val media = Source()
                val wrapper = if (timeout) SocketTimeoutException() else java.io.IOException()
                if (suppressed) wrapper.addSuppressed(cause) else wrapper.initCause(cause)
                try {
                    val expected = if (cause is CancellationException) CancellationException::class.java
                        else InterruptedIOException::class.java
                    assertThrows(expected) {
                        withArchiveMediaSnapshot<String>(media) { snapshot ->
                            media.readAction = { throw wrapper }
                            assertThrows(Exception::class.java) { snapshot.read(0, ByteArray(4), 4) }
                            Thread.interrupted()
                            "buffered metadata"
                        }
                    }
                } finally { Thread.interrupted() }
            }
        }
    }
    @Test fun outerDecoderFailuresCannotHidePreviouslyObservedCancellation() {
        for (cause in listOf(InterruptedIOException(), CancellationException())) {
            val media = Source()
            val expected = if (cause is CancellationException) CancellationException::class.java
                else InterruptedIOException::class.java
            assertThrows(expected) {
                gameArchiveProbeOrNull<String> {
                    withArchiveMediaSnapshot<String>(media) { snapshot ->
                        media.readAction = { throw java.io.IOException("wrapped", cause) }
                        assertThrows(Exception::class.java) { snapshot.read(0, ByteArray(4), 4) }
                        Thread.interrupted()
                        throw java.io.IOException("unrelated decoder error")
                    }
                }
            }
        }
        assertNull(gameArchiveProbeOrNull<String> { throw SocketTimeoutException() })
        assertNull(gameArchiveProbeOrNull<String> { throw java.io.IOException("ordinary") })
        assertEquals("metadata", gameArchiveProbeOrNull { "metadata" })
        val cancellation = CancellationException("stop")
        assertSame(cancellation, assertThrows(CancellationException::class.java) {
            gameArchiveProbeOrNull<String> {
                throw java.io.IOException("close failed").apply { addSuppressed(cancellation) }
            }
        })
        try {
            assertThrows(InterruptedIOException::class.java) {
                gameArchiveProbeOrNull { Thread.currentThread().interrupt(); "metadata" }
            }
        } finally { Thread.interrupted() }
    }
}

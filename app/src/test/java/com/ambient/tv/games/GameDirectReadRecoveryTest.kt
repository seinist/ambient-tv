package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException
import java.util.IdentityHashMap
import java.util.concurrent.CancellationException
import org.junit.Test

class GameDirectReadRecoveryTest {
    private class Media(
        val buffers: IdentityHashMap<ByteArray, Boolean>,
        val chunk: Int,
        var generation: Int,
        override val size: Long = 8L * 4096,
    ) : SeekableMedia {
        var calls = 0
        var fault: Int? = null
        var error: IOException? = null
        var interrupt = false
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            calls++
            buffers[buffer] = true
            if (interrupt) Thread.currentThread().interrupt()
            error?.let { throw it }
            fault?.let { return it }
            val n = minOf(count.toLong(), chunk.toLong(), size - position).toInt()
            if (n <= 0) return -1
            for (i in 0 until n) buffer[i] = expected(position + i)
            return n
        }
        fun expected(position: Long) = (position / 17 + generation).toByte()
        override fun close() = Unit
    }

    @Test fun failedTrackInvalidatesOnlyItsCachedBytesAndReusesAllBuffers() {
        for (chunk in listOf(4096, 777, 17)) {
            val buffers = IdentityHashMap<ByteArray, Boolean>()
            val cache = GameDirectReadCache(4096, 4)
            val a = Media(buffers, chunk, 1)
            val b = Media(buffers, chunk, 51)
            val first = GameReadWindows(a, cache)
            val second = GameReadWindows(b, cache)
            val out = ByteArray(97)
            fun read(reader: GameReadWindows, media: Media, offset: Long) {
                check(reader.read(offset, out, out.size) == out.size)
                check(out.indices.all { out[it] == media.expected(offset + it) })
            }
            repeat(40) { round ->
                read(first, a, 0)
                read(first, a, 4096)
                read(second, b, 0)
                val otherCalls = b.calls
                a.generation++
                a.fault = listOf(0, -1, -2, 4097, Int.MAX_VALUE, null, null)[round % 7]
                a.error = if (round % 7 == 5) SocketTimeoutException("retry") else null
                a.interrupt = round % 7 == 6
                try {
                    val failure = runCatching { first.read(8192, out, out.size) }.exceptionOrNull()
                    check(if (a.interrupt) failure is InterruptedIOException else failure is IOException)
                } finally { Thread.interrupted() }
                a.fault = null
                a.error = null
                a.interrupt = false
                read(second, b, 0)
                check(b.calls == otherCalls)
                read(first, a, 0)
                read(first, a, 4096)
            }
            check(buffers.size <= 4 + if (chunk < 4096) 1 else 0)
            first.close()
            second.close()
        }
    }

    @Test fun equalButDistinctOwnersNeverShareOrReleaseEachOthersBytes() {
        data class EqualOwner(val value: Int)
        val a = EqualOwner(1)
        val b = EqualOwner(1)
        check(a == b && a !== b)
        val cache = GameDirectReadCache(4096, 2)
        val buffers = IdentityHashMap<ByteArray, Boolean>()
        val first = Media(buffers, 4096, 1)
        val second = Media(buffers, 4096, 51)
        val out = ByteArray(64)
        check(cache.read(a, first, first.size, 0, out, out.size) == out.size)
        check(out.indices.all { out[it] == first.expected(it.toLong()) })
        check(cache.read(b, second, second.size, 0, out, out.size) == out.size)
        check(out.indices.all { out[it] == second.expected(it.toLong()) })
        cache.release(a)
        val calls = second.calls
        check(cache.read(b, second, second.size, 0, out, out.size) == out.size)
        check(second.calls == calls)
        check(out.indices.all { out[it] == second.expected(it.toLong()) })
        cache.release(b)
    }

    @Test fun lookupProbeNeverRekeysStoredEntriesAndPreservesLru() {
        for (limit in 1..16) {
            val cache = GameDirectReadCache(4096, limit)
            val buffers = IdentityHashMap<ByteArray, Boolean>()
            val owner = Any()
            val other = Any()
            val media = Media(buffers, 4096, 1, 32L * 4096)
            val second = Media(buffers, 4096, 51, 32L * 4096)
            val out = ByteArray(64)
            fun read(key: Any, source: Media, offset: Long) {
                check(cache.read(key, source, source.size, offset, out, out.size) == out.size)
                check(out.indices.all { out[it] == source.expected(offset + it) })
            }
            repeat(limit) { read(owner, media, it * 4096L) }
            val initial = media.calls
            // Alternate hits across all keys while mutating the reusable probe.
            repeat(12) {
                for (i in 0 until limit) read(owner, media, i * 4096L + 17)
            }
            check(media.calls == initial)
            read(owner, media, 0)
            read(other, second, 0)
            val before = media.calls
            if (limit > 1) {
                read(owner, media, 0)
                check(media.calls == before)
                // The original second-oldest window, not the refreshed first, was evicted.
                read(owner, media, 4096)
                check(media.calls == before + 1)
            } else {
                read(owner, media, 0)
                check(media.calls == before + 1)
            }
            cache.release(owner)
            media.generation++
            read(owner, media, 0)
            check(media.calls == before + 2)
            cache.release(owner)
            cache.release(other)
            check(buffers.size <= limit + 2) // release may retire and replace buffers
        }
    }

    @Test fun tailAtLongMaxAndZeroLengthKeepTheBoundedReadContract() {
        val media = Media(IdentityHashMap(), 777, 3, Long.MAX_VALUE)
        val windows = GameReadWindows(media, 4096, 2)
        val out = ByteArray(1024) { 42 }
        val offset = Long.MAX_VALUE - 63
        check(windows.read(offset, out, out.size) == 63)
        check((0 until 63).all { out[it] == media.expected(offset + it) })
        check((63 until out.size).all { out[it] == 42.toByte() })
        val calls = media.calls
        check(windows.read(Long.MAX_VALUE, out, out.size) == 0)
        check(windows.read(0, out, 0) == 0)
        check(media.calls == calls)
        windows.close()
    }

    @Test fun openChecksAndErrorClassificationPreserveCancellation() {
        val cancellation = CancellationException("cancelled")
        val timeout = SocketTimeoutException("timeout")
        val interrupted = InterruptedIOException("interrupted")
        for (error in listOf(cancellation, timeout, interrupted)) {
            check(runCatching { throwGameDirectOpenFailure("open", error) }.exceptionOrNull() === error)
        }
        val closed = ClosedByInterruptException()
        val converted = runCatching { throwGameDirectOpenFailure("open", closed) }.exceptionOrNull()
        check(converted is InterruptedIOException && converted.cause === closed)
        val io = IOException("failed")
        val wrapped = runCatching { throwGameDirectOpenFailure("open", io) }.exceptionOrNull()
        check(wrapped is IOException && wrapped.cause === io)
        var calls = 0
        try {
            Thread.currentThread().interrupt()
            check(runCatching { checkGameDirectOpenActive { calls++ } }.exceptionOrNull() is InterruptedIOException)
            check(calls == 0)
            check(runCatching { throwGameDirectOpenFailure("open", io) }.exceptionOrNull() is InterruptedIOException)
        } finally { Thread.interrupted() }
        try {
            check(runCatching { checkGameDirectOpenActive { calls++; Thread.currentThread().interrupt() } }
                .exceptionOrNull() is InterruptedIOException)
            check(calls == 1)
        } finally { Thread.interrupted() }
        check(runCatching { checkGameDirectOpenActive { throw cancellation } }.exceptionOrNull() === cancellation)
    }

    @Test fun cleanupCannotEraseObservedInterruptAndTimeoutRemainsRetryableOtherwise() {
        val timeout = SocketTimeoutException("timed out")
        val cleanupError = IOException("close failed")
        for (throws in listOf(false, true)) {
            try {
                Thread.currentThread().interrupt()
                val result = runCatching {
                    cleanupGameDirectPreservingInterrupt {
                        check(Thread.interrupted())
                        if (throws) throw cleanupError
                    }
                }
                check(result.exceptionOrNull() === if (throws) cleanupError else null)
                check(Thread.currentThread().isInterrupted)
                val failure = runCatching { throwGameDirectOpenFailure("open", timeout) }.exceptionOrNull()
                check(failure is InterruptedIOException && failure !== timeout && failure.cause === timeout)
            } finally { Thread.interrupted() }
        }
        cleanupGameDirectPreservingInterrupt { check(!Thread.currentThread().isInterrupted) }
        check(runCatching { throwGameDirectOpenFailure("open", timeout) }.exceptionOrNull() === timeout)
    }

}

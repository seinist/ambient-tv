package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.IOException
import java.io.InterruptedIOException
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test

class GameDirectMountTest {
    private class Media(val id: Int, val chunk: Int, val buffers: IdentityHashMap<ByteArray, Boolean>) : SeekableMedia {
        override val size = 7L * 1024 * 1024 * 1024 + 17
        var calls = 0
        var failure: Int? = null
        var interrupt = false
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            calls++
            buffers[buffer] = true
            if (interrupt) Thread.currentThread().interrupt()
            failure?.let { return it }
            val n = minOf(count, chunk)
            for (i in 0 until n) buffer[i] = expected(position + i)
            return n
        }
        fun expected(position: Long) = ((position / 17 + id * 31) and 255).toByte()
        override fun close() = Unit
    }

    @Test fun allNineFilesShareOneGlobalLruWithoutCrossTrackBytes() {
        for (limit in 1..4) for (chunk in listOf(4096, 777, 17)) {
            val buffers = IdentityHashMap<ByteArray, Boolean>()
            val cache = GameDirectReadCache(4096, limit)
            val media = List(9) { Media(it, chunk, buffers) }
            val readers = media.map { GameReadWindows(it, cache) }
            val output = ByteArray(97)
            for (round in 0..15) for (track in media.indices) {
                val offset = 5L * 1024 * 1024 * 1024 + round * 4096L + 4050
                check(readers[track].read(offset, output, output.size) == output.size)
                check(output.indices.all { output[it] == media[track].expected(offset + it) })
            }
            check(buffers.size <= limit + if (chunk < 4096) 1 else 0)
            val last = readers.last()
            val lastMedia = media.last()
            val calls = lastMedia.calls
            check(last.read(5L * 1024 * 1024 * 1024 + 16 * 4096L, output, 1) == 1)
            check(lastMedia.calls == calls)
            readers.dropLast(1).forEach { it.close(); it.close() }
            check(last.read(5L * 1024 * 1024 * 1024 + 16 * 4096L, output, 1) == 1)
            check(lastMedia.calls == calls)
            last.close()
            check(runCatching { last.read(0, output, 1) }.exceptionOrNull() is IOException)
        }
    }

    @Test fun failedOrInterruptedTrackCannotPublishRecycledBytes() {
        for (fault in listOf(-2, -1, 0, 4097, Int.MAX_VALUE)) for (interrupt in listOf(false, true)) {
            val buffers = IdentityHashMap<ByteArray, Boolean>()
            val cache = GameDirectReadCache(4096, 1)
            val a = Media(1, 4096, buffers)
            val b = Media(2, 4096, buffers)
            val first = GameReadWindows(a, cache)
            val second = GameReadWindows(b, cache)
            val out = ByteArray(1)
            first.read(0, out, 1)
            b.failure = fault
            b.interrupt = interrupt
            try {
                val failure = runCatching { second.read(0, out, 1) }.exceptionOrNull()
                check(if (interrupt) failure is InterruptedIOException else failure is IOException)
                check(out[0] == a.expected(0))
            } finally { Thread.interrupted() }
            b.failure = null
            b.interrupt = false
            check(second.read(0, out, 1) == 1 && out[0] == b.expected(0))
            check(first.read(0, out, 1) == 1 && out[0] == a.expected(0))
            first.close()
            second.close()
        }
    }

    @Test fun builderAndProxyLeasesReleaseExactlyOnceInEveryOrder() {
        val pool = Executors.newFixedThreadPool(10)
        try {
            for (count in 0..9) repeat(20) {
                val shutdowns = AtomicInteger()
                val mount = GameDirectMountLifetime { shutdowns.incrementAndGet() }
                val leases = List(count) { mount.retain() }
                val start = CountDownLatch(1)
                val tasks = (leases + mount).shuffled().map { lease ->
                    pool.submit { start.await(); lease.close(); lease.close() }
                }
                start.countDown()
                tasks.forEach { it.get() }
                check(shutdowns.get() == 1)
                check(runCatching { mount.retain() }.isFailure)
            }
        } finally { pool.shutdownNow() }
        val shutdowns = AtomicInteger()
        val mount = GameDirectMountLifetime { shutdowns.incrementAndGet() }
        val lease = mount.retain()
        mount.close()
        check(shutdowns.get() == 0)
        lease.close()
        check(shutdowns.get() == 1)
    }

    @Test fun failedCleanupDoesNotRepeatOrPreventOtherLeasesFromClosing() {
        val shutdowns = AtomicInteger()
        val mount = GameDirectMountLifetime { shutdowns.incrementAndGet() }
        val first = mount.retain()
        val second = mount.retain()
        val cleanup = AtomicInteger()
        val failing = GameDirectCloseOnce {
            try { cleanup.incrementAndGet(); throw IOException("remote close failed") } finally { first.close() }
        }
        mount.close()
        check(runCatching { failing.close() }.exceptionOrNull() is IOException)
        failing.close()
        check(cleanup.get() == 1 && shutdowns.get() == 0)
        second.close()
        check(shutdowns.get() == 1)
    }
}

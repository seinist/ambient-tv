package com.ambient.tv.games

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Test

class GameCoreUnsignedDownloadTest {
    @Test fun cancellationWinsBeforeValidationAndDuringCallbacks() {
        val cancelled = InterruptedIOException("cancelled")
        var reads = 0
        val input = object : ByteArrayInputStream(byteArrayOf(1, 2)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reads++
                return super.read(b, off, len)
            }
        }
        val out = ByteArrayOutputStream()
        check(runCatching {
            copyUnsignedCoreArchive(input, out, -1, null, {}, { throw cancelled })
        }.exceptionOrNull() === cancelled)
        check(reads == 0 && out.size() == 0)

        var active = true
        var notifications = 0
        check(runCatching {
            copyUnsignedCoreArchive(input, out, 2, null, {
                notifications++
                active = false
            }, { if (!active) throw cancelled })
        }.exceptionOrNull() === cancelled)
        check(reads == 1 && notifications == 1 && out.size() == 2)
    }

    @Test fun allCooperativeCancellationPointsAndByteLimits() {
        for (size in 1..64) for (chunk in 1..9) for (known in listOf(false, true)) {
            val data = ByteArray(size) { it.toByte() }
            val length = if (known) size.toLong() else null
            fun source(bytes: ByteArray) = object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, minOf(len, chunk))
            }
            var checks = 0
            val exact = ByteArrayOutputStream()
            copyUnsignedCoreArchive(source(data), exact, size.toLong(), length, {}, { checks++ })
            check(exact.toByteArray().contentEquals(data))
            for (cancelAt in 1..checks) {
                var visited = 0
                val output = ByteArrayOutputStream()
                val cancelled = InterruptedIOException()
                val failure = runCatching {
                    copyUnsignedCoreArchive(source(data), output, size.toLong(), length, {}, {
                        if (++visited == cancelAt) throw cancelled
                    })
                }.exceptionOrNull()
                check(failure === cancelled && visited == cancelAt)
                check(output.size() <= size)
                check(data.copyOf(output.size()).contentEquals(output.toByteArray()))
            }
            val excess = source(data + byteArrayOf(1, 2))
            val output = ByteArrayOutputStream()
            check(runCatching {
                copyUnsignedCoreArchive(excess, output, size.toLong(), length, {})
            }.exceptionOrNull() is IOException)
            check(output.toByteArray().contentEquals(data))
            check(excess.available() == 1)
        }
    }
}

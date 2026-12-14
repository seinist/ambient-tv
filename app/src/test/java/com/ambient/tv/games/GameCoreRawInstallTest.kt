package com.ambient.tv.games

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test

class GameCoreRawInstallTest {
    @Test fun exactLimitAndTrailingProbe() {
        val data = ByteArray(65537) { it.toByte() }
        val out = ByteArrayOutputStream()
        copyRawCoreBinary(data.inputStream(), out, data.size.toLong())
        assertArrayEquals(data, out.toByteArray())
        val extra = (data + byteArrayOf(1, 2)).inputStream()
        val rejected = ByteArrayOutputStream()
        assertTrue(runCatching {
            copyRawCoreBinary(extra, rejected, data.size.toLong())
        }.exceptionOrNull() is GameCoreIncompatibleException)
        assertArrayEquals(data, rejected.toByteArray())
        assertEquals(1, extra.available())
    }

    @Test fun emptyAndInvalidReadsAreRejected() {
        assertTrue(runCatching {
            copyRawCoreBinary(ByteArray(0).inputStream(), ByteArrayOutputStream(), 64)
        }.exceptionOrNull() is GameCoreIncompatibleException)
        for (bad in listOf(0, -2, 65)) {
            var calls = 0
            val broken = object : InputStream() {
                override fun read(): Int = error("unexpected single-byte read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    calls++
                    return bad
                }
            }
            val out = ByteArrayOutputStream()
            assertTrue(runCatching {
                copyRawCoreBinary(broken, out, 64)
            }.exceptionOrNull() is IOException)
            assertEquals(1, calls)
            assertEquals(0, out.size())
        }
    }

    @Test fun cancellationBeforeValidationAndImmediatelyAfterWrite() {
        val noRead = object : InputStream() {
            override fun read(): Int = error("Unexpected read")
            override fun read(b: ByteArray, off: Int, len: Int): Int = error("Unexpected read")
        }
        assertThrows(InterruptedIOException::class.java) {
            copyRawCoreBinary(noRead, ByteArrayOutputStream(), 0) { throw InterruptedIOException() }
        }
        var reads = 0
        var cancelled = false
        val input = object : InputStream() {
            override fun read(): Int = error("Unexpected single-byte read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                assertFalse(cancelled)
                reads++
                b[off] = 42
                return 1
            }
        }
        val output = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                super.write(b, off, len)
                cancelled = true
            }
        }
        assertThrows(InterruptedIOException::class.java) {
            copyRawCoreBinary(input, output, 64) { if (cancelled) throw InterruptedIOException() }
        }
        assertEquals(1, reads)
        assertArrayEquals(byteArrayOf(42), output.toByteArray())
    }

    @Test fun cancellationAfterReadPrecedesWrite() {
        val out = ByteArrayOutputStream()
        var checks = 0
        assertTrue(runCatching {
            copyRawCoreBinary(ByteArray(64).inputStream(), out, 64) {
                if (++checks == 3) throw InterruptedIOException()
            }
        }.exceptionOrNull() is InterruptedIOException)
        assertEquals(0, out.size())
    }
}

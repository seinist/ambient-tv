package com.ambient.tv.romm

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RommDownloadCopyTest {
    @Test fun lengthsMustAgreeAndFitBudget() {
        assertEquals(7L, rommTransferLength(7, 7, 7))
        assertEquals(7L, rommTransferLength(-1, 7, 7))
        assertEquals(7L, rommTransferLength(7, null, 7))
        assertNull(rommTransferLength(-1, null, 7))
        for ((declared, expected, max) in listOf(
            Triple(7L, 8L, 9L), Triple(8L, null, 7L), Triple(-1L, 8L, 7L),
            Triple(0L, null, 7L), Triple(0L, 7L, 7L)
        )) assertThrows(IOException::class.java) { rommTransferLength(declared, expected, max) }
    }

    @Test fun exactAndUnknownLengthsNeverWriteBeyondBudget() {
        for (n in 1..128) {
            val bytes = ByteArray(n) { it.toByte() }
            for (known in listOf(null, n.toLong())) {
                val out = ByteArrayOutputStream()
                val progress = mutableListOf<Float?>()
                assertEquals(n.toLong(), copyRommDownload(ByteArrayInputStream(bytes), out, known,
                    n.toLong(), {}, { progress.add(it) }))
                assertArrayEquals(bytes, out.toByteArray())
                assertEquals(if (known == null) null else 1f, progress.last())
            }
            val out = ByteArrayOutputStream()
            assertThrows(IOException::class.java) {
                copyRommDownload(ByteArrayInputStream(bytes), out, null, n.toLong() - 1, {}, {})
            }
            assertTrue(out.size() < n)
            assertThrows(IOException::class.java) {
                copyRommDownload(ByteArrayInputStream(bytes), ByteArrayOutputStream(),
                    n.toLong() + 1, n.toLong() + 1, {}, {})
            }
        }
    }

    @Test fun invalidReadsAndCancellationCannotComplete() {
        for (invalid in listOf(0, -2, 999)) {
            val input = object : InputStream() {
                override fun read(): Int = invalid
                override fun read(b: ByteArray, off: Int, len: Int): Int = invalid
            }
            assertThrows(IOException::class.java) {
                copyRommDownload(input, ByteArrayOutputStream(), 7, 7, {}, {})
            }
        }
        assertThrows(IOException::class.java) {
            copyRommDownload(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream(), null, 7, {}, {})
        }
        assertThrows(CancellationException::class.java) {
            copyRommDownload(ByteArrayInputStream(byteArrayOf(1)), ByteArrayOutputStream(), 1, 1,
                { throw CancellationException() }, {})
        }
    }
}

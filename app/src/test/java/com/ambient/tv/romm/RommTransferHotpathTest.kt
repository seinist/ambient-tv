package com.ambient.tv.romm

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RommTransferHotpathTest {
    @Test fun unknownLengthEmitsOnlyOneIndeterminateProgressNotification() {
        val source = ByteArray(100) { it.toByte() }
        val input = object : ByteArrayInputStream(source) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(1, len))
        }
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Float?>()
        assertEquals(100L, copyRommDownload(input, output, null, 100, {}, { progress += it }))
        assertArrayEquals(source, output.toByteArray())
        assertEquals(listOf<Float?>(null), progress)
    }

    @Test fun cancellationDuringBlockingReadDoesNotWriteTheReturnedChunk() {
        var canceled = false
        val input = object : InputStream() {
            override fun read(): Int = error("Unexpected single-byte read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                canceled = true
                b[off] = 7
                return 1
            }
        }
        val output = ByteArrayOutputStream()
        assertThrows(CancellationException::class.java) {
            copyRommDownload(input, output, 1, 1, { if (canceled) throw CancellationException() }, {})
        }
        assertEquals(0, output.size())
    }

    @Test fun directAndChunkedAssetsPreserveBoundsAndShortReadSemantics() {
        for (size in listOf(1, 65_535, 65_536, 65_537, 1_048_576, 1_048_577)) {
            val bytes = ByteArray(size) { it.toByte() }
            val short = object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(17, len))
            }
            assertArrayEquals(bytes, readRommAssetBytes(short, size.toLong(), size.toLong()))
            assertThrows(IOException::class.java) {
                readRommAssetBytes(ByteArrayInputStream(bytes), size.toLong() + 1, size.toLong() + 1)
            }
        }
    }
}

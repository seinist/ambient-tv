package com.ambient.tv.util

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HeapBudgetTest {
    private val mib = 1024L * 1024

    @Test fun smallHeapsGetProportionalLimitsLargeHeapsTheFormerValues() {
        assertTrue(HeapBudget.small(192 * mib))
        assertFalse(HeapBudget.small(512 * mib))
        assertEquals(16_384, HeapBudget.libraryItemLimit(192 * mib))
        assertEquals(50_000, HeapBudget.libraryItemLimit(1024 * mib))
        assertEquals(8_000, HeapBudget.libraryItemLimit(64 * mib))
        assertEquals(32 * mib, HeapBudget.imageReadLimit(192 * mib).toLong())
        assertEquals(40 * mib, HeapBudget.imageReadLimit(512 * mib).toLong())
        assertEquals(1, HeapBudget.parallelImageReads(192 * mib))
        assertEquals(3, HeapBudget.parallelImageReads(512 * mib))
        assertEquals(16 * mib, HeapBudget.largeTextLimit(192 * mib))
        assertEquals(32 * mib, HeapBudget.largeTextLimit(1024 * mib))
        assertTrue(HeapBudget.cachedLibraryItemBudget(192 * mib) >= HeapBudget.libraryItemLimit(192 * mib) / 2)
        // A start-up restore reads at most 4 MiB of snapshots on the 192 MB heap of a 32-bit TV.
        assertEquals(4 * mib, HeapBudget.restoredSnapshotBytes(192 * mib))
        assertEquals(48 * mib, HeapBudget.restoredSnapshotBytes(4096 * mib))
    }

    @Test fun boundedStringDecodesLikeOkHttp() {
        assertEquals("grüße", "grüße".toResponseBody().boundedString(100))
        assertEquals("ok", Buffer().write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())).writeUtf8("ok")
            .readByteArray().toResponseBody().boundedString(100))
        assertEquals("ä", "ä".toByteArray(Charsets.ISO_8859_1).toResponseBody("text/plain; charset=ISO-8859-1".toMediaType())
            .boundedString(100))
        assertEquals("x".repeat(100), "x".repeat(100).toResponseBody().boundedString(100))
    }

    @Test fun largerBodiesFailBeforeTheyAreBuffered() {
        assertThrows(TooLargeException::class.java) { "x".repeat(101).toResponseBody().boundedString(100) }
        // Declared length alone is enough; chunked bodies stop after limit + 1 bytes.
        val declared = object : ResponseBody() {
            override fun contentType() = null
            override fun contentLength() = 10L * mib
            override fun source(): BufferedSource = error("must not be read")
        }
        assertThrows(TooLargeException::class.java) { declared.boundedBytes(mib) }
        var served = 0L
        val endless = object : ResponseBody() {
            override fun contentType() = null
            override fun contentLength() = -1L
            override fun source(): BufferedSource = (object : okio.Source {
                override fun read(sink: Buffer, byteCount: Long): Long { sink.writeUtf8("x".repeat(byteCount.toInt())); served += byteCount; return byteCount }
                override fun timeout() = okio.Timeout.NONE
                override fun close() {}
            }).buffer()
        }
        assertThrows(TooLargeException::class.java) { endless.boundedBytes(mib) }
        assertTrue(served <= mib + 64 * 1024)
    }
}

package com.ambient.tv.games

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class GameCoreArchiveDownloadTest {
    private val data = ByteArray(600_000) { (it % 251).toByte() }
    private val integrity = CoreArchiveIntegrity(GameCoreChannel.sha256(data), data.size.toLong())

    private fun response(bytes: ByteArray, code: Int = 200, contentRange: String? = null): okhttp3.Call =
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(bytes.toResponseBody())
                .apply { if (contentRange != null) header("Content-Range", contentRange) }.build()
        }.build().newCall(Request.Builder().url("https://example.invalid/core.zip").build())

    @Test fun signedAndUnsignedTransfersUseBoundedStreaming() = runBlocking {
        for (expected in listOf(integrity, null)) {
            val out = ByteArrayOutputStream()
            val progress = mutableListOf<Float?>()
            awaitCoreArchiveDownload(response(data), out, data.size.toLong(), expected) { progress.add(it) }
            assertArrayEquals(data, out.toByteArray())
            assertEquals(1f, progress.last()!!, 0f)
            assertTrue(progress.zipWithNext().all { it.first!! < it.second!! })
        }
    }

    @Test fun invalidLengthHashStatusAndBudgetFailClosed() = runBlocking {
        suspend fun failure(bytes: ByteArray, max: Long, expected: CoreArchiveIntegrity?, code: Int = 200) =
            runCatching { awaitCoreArchiveDownload(response(bytes, code), ByteArrayOutputStream(), max, expected) {} }.exceptionOrNull()
        assertTrue(failure(data, 1, integrity) is GameCoreSignatureException)
        assertTrue(failure(data.copyOf(1), data.size.toLong(), integrity) is GameCoreSignatureException)
        assertTrue(failure(data, data.size.toLong(), integrity.copy(sha256 = "0".repeat(64))) is GameCoreSignatureException)
        assertTrue(failure(data, 1, null) is IOException)
        assertTrue(failure(byteArrayOf(), 1, null) is IOException)
        assertTrue(failure(data, data.size.toLong(), null, 206) is IOException)
    }

    @Test fun partialResponseHeaderIsRejectedBeforeAnyWriteOrProgress() = runBlocking {
        for (expected in listOf(integrity, null)) {
            for (range in listOf("", "bytes 0-599999/1200000", "bytes 0-599999/600000", "invalid")) {
                val out = ByteArrayOutputStream()
                var progress = 0
                val error = runCatching {
                    awaitCoreArchiveDownload(response(data, 200, range), out, data.size.toLong(), expected) { progress++ }
                }.exceptionOrNull()
                assertTrue(error is IOException)
                assertEquals(0, out.size())
                assertEquals(0, progress)
            }
        }
    }

    @Test fun unsignedStreamEnforcesLimitAndRejectsBrokenReads() {
        for (length in listOf(null, 16L)) {
            val out = ByteArrayOutputStream()
            val input = java.io.ByteArrayInputStream(ByteArray(18) { it.toByte() })
            assertTrue(runCatching {
                copyUnsignedCoreArchive(input, out, 16, length, {})
            }.exceptionOrNull() is IOException)
            assertArrayEquals(ByteArray(16) { it.toByte() }, out.toByteArray())
            assertEquals(1, input.available())
            for (bad in listOf(0, -2, 17)) {
                val broken = object : java.io.InputStream() {
                    override fun read(): Int = error("unexpected single-byte read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int = bad
                }
                val rejected = ByteArrayOutputStream()
                assertTrue(runCatching {
                    copyUnsignedCoreArchive(broken, rejected, 16, length, {})
                }.exceptionOrNull() is IOException)
                assertEquals(0, rejected.size())
            }
            val exact = ByteArrayOutputStream()
            copyUnsignedCoreArchive(java.io.ByteArrayInputStream(ByteArray(16)), exact, 16, length, {})
            assertEquals(16, exact.size())
        }
    }

    @Test fun unsignedStreamCancellationPrecedesWrite() {
        val out = ByteArrayOutputStream()
        var checks = 0
        val error = runCatching {
            copyUnsignedCoreArchive(java.io.ByteArrayInputStream(data), out, data.size.toLong(), null, {}, {
                if (++checks == 2) throw java.io.InterruptedIOException()
            })
        }.exceptionOrNull()
        assertTrue(error is java.io.InterruptedIOException)
        assertEquals(0, out.size())
    }
}

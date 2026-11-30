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

    private fun response(bytes: ByteArray, code: Int = 200): okhttp3.Call =
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(bytes.toResponseBody()).build()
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
}

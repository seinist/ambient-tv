package com.ambient.tv.games

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class GameCoreMetadataRequestTest {
    private fun response(code: Int, bytes: ByteArray, contentRange: String? = null): okhttp3.Call =
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(bytes.toResponseBody()).apply {
                    if (contentRange != null) header("Content-Range", contentRange)
                }.build()
        }.build().newCall(Request.Builder().url("https://example.invalid/core").build())

    @Test fun boundedMetadataAndOptional404() = runBlocking {
        assertArrayEquals(byteArrayOf(1, 2, 3), awaitCoreMetadata(response(200, byteArrayOf(1, 2, 3)), 3, false))
        assertTrue(runCatching {
            awaitCoreMetadata(response(200, ByteArray(4)), 3, false)
        }.exceptionOrNull() is CoreMetadataLimitException)
        assertTrue(runCatching {
            awaitCoreMetadata(response(404, byteArrayOf()), 3, true)
        }.exceptionOrNull() is CoreIndexNotFoundException)
        val missing = runCatching { awaitCoreMetadata(response(404, byteArrayOf()), 3, false) }.exceptionOrNull()
        assertTrue(missing is IOException && missing !is CoreIndexNotFoundException)
    }

    @Test fun partialSuccessfulResponsesCannotEstablishAbsence() = runBlocking {
        for (code in listOf(201, 202, 204, 205, 206, 226)) {
            val error = runCatching {
                awaitCoreMetadata(response(code, "[]".toByteArray()), 16, true)
            }.exceptionOrNull()
            assertTrue(error is IOException && error !is CoreIndexNotFoundException)
        }
        assertThrows(IOException::class.java) {
            requireCompleteCoreMetadataResponse(200, "bytes 0-1/200")
        }
        requireCompleteCoreMetadataResponse(200, null)
    }

    @Test fun declaredMetadataLengthMustMatchActualBody() {
        for (size in 0..64) {
            val bytes = ByteArray(size) { it.toByte() }
            for (length in listOf(-1L, size.toLong())) {
                assertArrayEquals(bytes, readCoreMetadataBody(bytes.inputStream(), 64, length, {}))
            }
            for (length in 0L..64L) {
                if (length == size.toLong()) continue
                assertThrows(IOException::class.java) {
                    readCoreMetadataBody(bytes.inputStream(), 64, length, {})
                }
            }
        }
        assertThrows(CoreMetadataLimitException::class.java) {
            readCoreMetadataBody(byteArrayOf().inputStream(), 64, 65, {})
        }
    }

    @Test fun declaredMetadataLengthLimitsActualReads() {
        for (declared in 0..64) {
            var consumed = 0
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("Expected bounded bulk read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    assertTrue(len in 1..(declared - consumed + 1))
                    val n = minOf(len, 7)
                    b.fill(1, off, off + n)
                    consumed += n
                    return n
                }
            }
            val error = assertThrows(IOException::class.java) {
                readCoreMetadataBody(stream, 1024, declared.toLong(), {})
            }
            assertFalse(error is CoreMetadataLimitException)
            assertEquals(declared + 1, consumed)
        }
        val untouched = object : java.io.InputStream() {
            override fun read(): Int = error("Unexpected read")
        }
        assertThrows(IOException::class.java) {
            readCoreMetadataBody(untouched, 1024, -2, {})
        }
        assertThrows(CancellationException::class.java) {
            readCoreMetadataBody(untouched, 1024, 0) { throw CancellationException() }
        }
    }

    @Test fun cancellationCancelsInFlightHttpCall() = runBlocking {
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val started = CountDownLatch(1)
            val finished = CountDownLatch(1)
            val release = CountDownLatch(1)
            val worker = thread(isDaemon = true) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = socket.getInputStream().bufferedReader()
                        while (true) { val line = input.readLine() ?: break; if (line.isEmpty()) break }
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 100000\r\nConnection: close\r\n\r\nx".toByteArray())
                            flush()
                        }
                        started.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                } finally {
                    finished.countDown()
                }
            }
            val client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
            val call = client.newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/").build())
            val job = launch(Dispatchers.IO) { awaitCoreMetadata(call, 200_000, false) }
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS))
                withTimeout(5000) { job.cancelAndJoin() }
                assertTrue(call.isCanceled())
            } finally {
                job.cancel()
                release.countDown()
                server.close()
                assertTrue(finished.await(5, TimeUnit.SECONDS))
                worker.join(1000)
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }
    @Test fun metadataStreamsFailClosedOnInvalidReads() {
        for (invalid in listOf(0, -2, Int.MAX_VALUE)) {
            var reads = 0
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("Expected bounded bulk read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    check(++reads == 1) { "Invalid read was retried" }
                    return invalid
                }
            }
            val error = assertThrows(IOException::class.java) {
                readBoundedCoreMetadata(stream, 16, {})
            }
            assertFalse(error is CoreMetadataLimitException)
            assertEquals(1, reads)
        }
    }

    @Test fun metadataStreamReadsAtMostOneByteBeyondBudget() {
        for (limit in listOf(0, 1, 7, 16383, 16384, 16385)) {
            for (size in listOf(0, limit, limit + 1, limit + 9).distinct()) {
                val bytes = ByteArray(size) { it.toByte() }
                var offset = 0
                val stream = object : java.io.InputStream() {
                    override fun read(): Int = error("Expected bounded bulk read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        assertTrue(len in 1..16384)
                        assertTrue(len <= limit - offset + 1)
                        if (offset >= size) return -1
                        val n = minOf(len, 257, size - offset)
                        bytes.copyInto(b, off, offset, offset + n)
                        offset += n
                        return n
                    }
                }
                if (size > limit) {
                    assertThrows(CoreMetadataLimitException::class.java) {
                        readBoundedCoreMetadata(stream, limit.toLong(), {})
                    }
                    assertEquals(limit + 1, offset)
                } else {
                    assertArrayEquals(bytes, readBoundedCoreMetadata(stream, limit.toLong(), {}))
                    assertEquals(size, offset)
                }
            }
        }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            readBoundedCoreMetadata(byteArrayOf(1).inputStream(), 16) {
                if (++checks == 2) throw CancellationException()
            }
        }
    }


    @Test fun metadataChunkAllocationIsBoundedByReceivedBytes() {
        for (size in listOf(0, 1, 16383, 16384, 16385, 32768, 65539)) {
            for (limit in listOf(size.toLong(), Int.MAX_VALUE.toLong()).distinct()) {
                val expected = ByteArray(size) { (it * 31).toByte() }
                var consumed = 0
                var first: ByteArray? = null
                var previous: ByteArray? = null
                var probes = 0
                val stream = object : java.io.InputStream() {
                    override fun read(): Int = error("Expected bounded bulk read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        assertTrue(b.size in 1..16384)
                        assertTrue(len in 1..16384)
                        assertTrue(len.toLong() <= limit - consumed + 1)
                        if (consumed.toLong() == limit) {
                            assertEquals(1, b.size)
                            assertEquals(0, off)
                            assertEquals(1, len)
                            probes++
                        } else {
                            if (first == null) first = b
                            if (previous !== b) {
                                assertEquals(0, off)
                                previous = b
                            }
                        }
                        if (consumed == size) return -1
                        val count = minOf(len, 137, size - consumed)
                        expected.copyInto(b, off, consumed, consumed + count)
                        consumed += count
                        return count
                    }
                }
                val result = readBoundedCoreMetadata(stream, limit, {})
                assertArrayEquals(expected, result)
                assertEquals(size, consumed)
                assertEquals(if (limit == size.toLong()) 1 else 0, probes)
                if (size == 16384 || (size in 1..16384 && limit == size.toLong()))
                    assertSame(first, result)
            }
        }
    }

    @Test fun cancellationAfterEofPreventsMetadataAssembly() {
        val payload = ByteArray(32769)
        val delegate = payload.inputStream()
        var afterEof = false
        var checksAfterEof = 0
        val stream = object : java.io.InputStream() {
            override fun read(): Int = error("Expected bounded bulk read")
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                delegate.read(b, off, len).also { if (it == -1) afterEof = true }
        }
        assertThrows(CancellationException::class.java) {
            readBoundedCoreMetadata(stream, 65536) {
                if (afterEof && ++checksAfterEof == 3) throw CancellationException()
            }
        }
        assertEquals(3, checksAfterEof)
    }

    @Test fun rangedNotFoundCannotAuthorizeOptionalIndexFallback() = runBlocking {
        for (range in listOf("", "bytes 0-1/200", "bytes */200")) {
            val error = runCatching {
                awaitCoreMetadata(response(404, byteArrayOf(), range), 16, true)
            }.exceptionOrNull()
            assertTrue(error is IOException && error !is CoreIndexNotFoundException)
        }
        assertTrue(runCatching {
            awaitCoreMetadata(response(404, byteArrayOf()), 16, true)
        }.exceptionOrNull() is CoreIndexNotFoundException)
    }
}

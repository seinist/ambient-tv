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
    private fun response(code: Int, bytes: ByteArray): okhttp3.Call =
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(bytes.toResponseBody()).build()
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
}

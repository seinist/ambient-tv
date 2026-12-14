package com.ambient.tv.data.radio

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class RadioBrowserCallFactoryTest {
    private fun verifySingleExchange(code: Int, extraHeaders: String = "", fails: Boolean = false) {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 4000
            val executor = Executors.newSingleThreadExecutor()
            try {
                val exchange = executor.submit {
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        assertTrue(input.readLine().startsWith("GET /json/url/station "))
                        while (true) {
                            val header = input.readLine() ?: error("Missing end of request headers")
                            if (header.isEmpty()) break
                        }
                        val reply = "HTTP/1.1 $code Fixture\r\nContent-Length: 0\r\nConnection: close\r\n$extraHeaders\r\n"
                        socket.getOutputStream().apply { write(reply.toByteArray(Charsets.US_ASCII)); flush() }
                    }
                    server.soTimeout = 300
                    try {
                        server.accept().use { fail("Click request was replayed on another connection") }
                    } catch (_: SocketTimeoutException) { /* Exactly one request. */ }
                }
                val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).callTimeout(3, TimeUnit.SECONDS).build()
                val factory = radioBrowserCallFactory(client)
                val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/json/url/station").build()
                if (fails) {
                    assertThrows(IOException::class.java) { factory.newCall(request).execute().close() }
                } else factory.newCall(request).execute().use { assertEquals(code, it.code) }
                exchange.get(5, TimeUnit.SECONDS)
                client.connectionPool.evictAll()
            } finally { executor.shutdownNow() }
        }
    }

    @Test fun clickDoesNotFollowRedirectsOrRetryServerErrors() {
        verifySingleExchange(302, "Location: /json/url/station\r\n")
        verifySingleExchange(408, "Retry-After: 0\r\n")
        verifySingleExchange(503, "Retry-After: 0\r\n")
        verifySingleExchange(503, "Retry-After: 00\r\n")
        verifySingleExchange(421, fails = true)
    }
}

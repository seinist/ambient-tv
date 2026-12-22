package com.ambient.tv.diagnostics

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticShareServerTest {
    private val payload = ByteArray(200_000) { (it % 251).toByte() }

    private fun request(url: String, method: String = "GET"): Pair<Int, ByteArray> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        return try {
            val code = connection.responseCode
            code to (if (code == 200 && method == "GET") connection.inputStream.use { it.readBytes() } else ByteArray(0))
        } finally {
            connection.disconnect()
        }
    }

    @Test fun `only a complete download of the file reports delivery, once`() {
        val deliveries = AtomicInteger()
        val delivered = CountDownLatch(1)
        val share = DiagnosticShareServer.serve(InetAddress.getLoopbackAddress(), payload, "log.zip", "application/zip") {
            deliveries.incrementAndGet()
            delivered.countDown()
        }!!
        try {
            // A wrong token and a HEAD probe (link preview, download manager) are not a download.
            assertEquals(404, request(share.url.replaceAfterLast('/', "").dropLast(1).replaceAfterLast('/', "wrong/log.zip")).first)
            assertEquals(200, request(share.url, "HEAD").first)
            assertFalse(delivered.await(300, TimeUnit.MILLISECONDS))

            val (code, body) = request(share.url)
            assertEquals(200, code)
            assertArrayEquals(payload, body)
            assertTrue(delivered.await(5, TimeUnit.SECONDS))

            // A browser fetching again still gets the file; the dialog is not closed twice.
            assertArrayEquals(payload, request(share.url).second)
            Thread.sleep(200)
            assertEquals(1, deliveries.get())
        } finally {
            share.stop()
        }
    }
}

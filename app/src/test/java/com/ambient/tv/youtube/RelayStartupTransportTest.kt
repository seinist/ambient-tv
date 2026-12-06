package com.ambient.tv.youtube

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.Proxy
import java.io.IOException
import okhttp3.Protocol
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayStartupTransportTest {
    @Test fun `local warmup and registration do not contact upstream and retries retain startup correlation`() {
        val payload = ByteArray(12) { it.toByte() }
        val requests = AtomicInteger()
        val seen = CopyOnWriteArrayList<RelayStartupRequestTrace?>()
        val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/media") { exchange ->
                try {
                    if (requests.getAndIncrement() == 0) {
                        exchange.sendResponseHeaders(403, -1)
                    } else {
                        val (start, requestedEnd) = ChunkedStreamRelay.parseRange(
                            exchange.requestHeaders.getFirst("Range"))!!
                        val end = minOf(requestedEnd ?: payload.lastIndex.toLong(), payload.lastIndex.toLong())
                        exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
                        exchange.sendResponseHeaders(206, end - start + 1)
                        exchange.responseBody.use { it.write(payload, start.toInt(), (end - start + 1).toInt()) }
                    }
                } finally { exchange.close() }
            }
            start()
        }
        try {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                seen += chain.request().tag(RelayStartupRequestTrace::class.java)
                chain.proceed(chain.request())
            }.build()
            val relay = ChunkedStreamRelay(client, chunkBytes = 4)
            val started = System.nanoTime()
            relay.warmup()
            val url = relay.register("http://127.0.0.1:${upstream.address.port}/media",
                emptyMap(), launchStartedNs = started, refresh = { null })
            assertEquals(0, requests.get())
            assertTrue(seen.isEmpty())
            OkHttpClient().newCall(Request.Builder().url(url).build()).execute().use {
                assertEquals(200, it.code)
                assertArrayEquals(payload, it.body.bytes())
            }
            assertEquals(4, requests.get())
            assertEquals(4, seen.size)
            val first = seen[0]
            val retry = seen[1]
            assertNotNull(first)
            assertNotNull(retry)
            assertEquals(started, first!!.launchStartedNs)
            assertEquals(started, retry!!.launchStartedNs)
            assertEquals(first.openedAtNs, retry.openedAtNs)
            assertEquals(1, first.attempt)
            assertEquals(2, retry.attempt)
            assertEquals(0L, retry.rangeStart)
            assertNull(seen[2])
            assertNull(seen[3])
        } finally { upstream.stop(0) }
    }

    @Test fun `ambiguous shared relay url never claims a second launch`() {
        val first = 100L
        val association = RelayLaunchAssociation(first)
        assertEquals(first, association.active(first + 1))
        association.note(first + 2)
        assertEquals(0L, association.active(first + 3))
        association.note(first + 4)
        assertEquals(0L, association.active(first + 5))
    }

    @Test fun `overlapping connection attempts retain independent timings`() {
        var clock = 1_000_000L
        val events = mutableListOf<Pair<String, String>>()
        val trace = RelayStartupRequestTrace(1L, 2L, false, 2, 100L)
        val listener = RelayStartupEventListener(trace, now = { clock }) { stage, facts ->
            events += stage to facts
        }
        val call = OkHttpClient().newCall(Request.Builder().url("http://127.0.0.1/").build())
        val first = InetSocketAddress("127.0.0.1", 80)
        val second = InetSocketAddress("127.0.0.2", 80)
        listener.callStart(call)
        listener.connectStart(call, first, Proxy.NO_PROXY)
        clock = 11_000_000L
        listener.connectStart(call, second, Proxy.NO_PROXY)
        clock = 21_000_000L
        listener.connectFailed(call, first, Proxy.NO_PROXY, null, IOException("secret-url"))
        clock = 31_000_000L
        listener.connectEnd(call, second, Proxy.NO_PROXY, Protocol.HTTP_1_1)
        val connects = events.filter { it.first == "cdn_connect" }.map { it.second }
        assertEquals(2, connects.size)
        assertTrue(connects[0].contains("stage_ms=20 failed=true"))
        assertTrue(connects[1].contains("stage_ms=20 failed=false"))
        assertTrue(connects.all { it.contains("attempt=2 offset=100") })
        assertTrue(connects.none { it.contains("secret-url") || it.contains("127.0.0.") })
    }

    @Test fun `failed event sink cannot escape a network callback`() {
        val listener = RelayStartupEventListener(RelayStartupRequestTrace(1, 2, false),
            now = { 1_000_000L }) { _, _ -> error("logging unavailable") }
        val call = OkHttpClient().newCall(Request.Builder().url("http://127.0.0.1/").build())
        listener.callStart(call)
        listener.callFailed(call, IOException("not logged"))
    }
}

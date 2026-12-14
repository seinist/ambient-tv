package com.ambient.tv.ui.player.backend

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class AuthenticatedStreamProxyTest {
    private val payload = ByteArray(5_000) { (it % 251).toByte() }
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/recording") { exchange ->
            if (exchange.requestHeaders.getFirst("Authorization") != "Basic dGVzdDp0ZXN0" ||
                exchange.requestHeaders.getFirst("Accept-Encoding") != "identity") {
                exchange.sendResponseHeaders(401, -1); exchange.close(); return@createContext
            }
            val range = exchange.requestHeaders.getFirst("Range")
            val from = range?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            if (from >= payload.size) {
                exchange.responseHeaders.add("Content-Range", "bytes */${payload.size}")
                exchange.sendResponseHeaders(416, -1); exchange.close(); return@createContext
            }
            val to = minOf(range?.substringAfter('-')?.toIntOrNull() ?: payload.lastIndex, payload.lastIndex)
            val count = to - from + 1
            exchange.responseHeaders.add("Content-Type", "video/mp2t")
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("Content-Length", count.toString())
            if (range != null) exchange.responseHeaders.add("Content-Range", "bytes $from-$to/${payload.size}")
            val code = if (range == null) 200 else 206
            if (exchange.requestMethod == "HEAD") {
                exchange.sendResponseHeaders(code, -1); exchange.close()
            } else {
                exchange.sendResponseHeaders(code, count.toLong())
                exchange.responseBody.use { it.write(payload, from, count) }
            }
        }
        this.executor = this@AuthenticatedStreamProxyTest.executor
        start()
    }
    private val proxy = AuthenticatedStreamProxy("http://127.0.0.1:${server.address.port}/recording",
        mapOf("authorization" to "Basic dGVzdDp0ZXN0"))
    private val client = OkHttpClient()

    @After fun close() { proxy.close(); server.stop(0); executor.shutdownNow() }

    private fun get(range: String? = null, method: String = "GET", url: String = proxy.url) = client.newCall(
        Request.Builder().url(url).method(method, null).apply { range?.let { header("Range", it) } }.build()
    ).execute()

    @Test fun recordingHeadAndRepeatedSeeksKeepAuthAndExactOffsets() {
        get(method = "HEAD").use {
            assertEquals(200, it.code)
            assertEquals("5000", it.header("Content-Length"))
            assertEquals("bytes", it.header("Accept-Ranges"))
            assertEquals(0, it.body.bytes().size)
        }
        for (range in listOf("bytes=4000-4999", "bytes=0-199", "bytes=2000-")) {
            get(range).use {
                val from = range.substringAfter('=').substringBefore('-').toInt()
                val to = range.substringAfter('-').toIntOrNull() ?: payload.lastIndex
                assertEquals(206, it.code)
                assertEquals("bytes $from-$to/5000", it.header("Content-Range"))
                assertArrayEquals(payload.copyOfRange(from, to + 1), it.body.bytes())
            }
        }
    }

    @Test fun beyondEofPreservesSizeForDemuxerAndUnknownCapabilityIsRejected() {
        get("bytes=6000-").use {
            assertEquals(416, it.code)
            assertEquals("bytes */5000", it.header("Content-Range"))
        }
        get(url = proxy.url.substringBeforeLast('/') + "/unknown").use { assertEquals(404, it.code) }
    }
    @Test fun splitStreamsRequireSameOriginAndDirectMedia() {
        assertTrue(vlcDirectHttpRelaySupported("https://media.example/video.mp4?ticket=1"))
        assertFalse(vlcDirectHttpRelaySupported("https://media.example/live.M3U8?ticket=1"))
        assertFalse(vlcDirectHttpRelaySupported("https://media.example/live.mpd"))
        assertFalse(vlcDirectHttpRelaySupported("file:///sdcard/video.mp4"))
        assertTrue(vlcSameHttpOrigin("https://media.example/video", "https://media.example/audio"))
        assertFalse(vlcSameHttpOrigin("https://media.example/video", "https://other.example/audio"))
        assertFalse(vlcSameHttpOrigin("https://media.example/video", "https://media.example:8443/audio"))
        assertFalse(vlcSameHttpOrigin("https://media.example/video", "http://media.example/audio"))
    }

    @Test fun redirectNeverForwardsCustomCredentialsToAnotherOrigin() {
        val other = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val received = java.util.concurrent.atomic.AtomicBoolean(false)
        other.createContext("/") { exchange ->
            received.set(true)
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        other.start()
        server.createContext("/redirect") { exchange ->
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${other.address.port}/")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        try {
            AuthenticatedStreamProxy("http://127.0.0.1:${server.address.port}/redirect",
                mapOf("X-Custom-Token" to "test-only", "Cookie" to "session=test-only")).use { relay ->
                val _ = runCatching { get(url = relay.url).use { it.body.bytes() } }
                assertFalse(received.get())
            }
        } finally { other.stop(0) }
    }

    @Test fun hlsPlaylistRewritesOnlyReferencedResourcesAndKeepsHeaders() {
        val tokenSeen = mutableListOf<String?>()
        server.createContext("/hls/master.m3u8") { exchange ->
            tokenSeen += exchange.requestHeaders.getFirst("X-Stream-Token")
            val body = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=200000\nchild.m3u8?ticket=abc\n".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/hls/child.m3u8") { exchange ->
            tokenSeen += exchange.requestHeaders.getFirst("X-Stream-Token")
            assertEquals("ticket=abc", exchange.requestURI.rawQuery)
            val body = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\nsegment.m4s\n".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/x-mpegurl")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/hls/segment.m4s") { exchange ->
            tokenSeen += exchange.requestHeaders.getFirst("X-Stream-Token")
            val data = byteArrayOf(5, 6, 7)
            exchange.responseHeaders.add("Content-Type", "video/mp4")
            exchange.sendResponseHeaders(200, data.size.toLong())
            exchange.responseBody.use { it.write(data) }
        }
        AuthenticatedStreamProxy("http://127.0.0.1:${server.address.port}/hls/master.m3u8",
            mapOf("X-Stream-Token" to "test")).use { relay ->
            val master = get(url = relay.url).use { response -> assertEquals(200, response.code); response.body.string() }
            val child = master.lineSequence().first { it.startsWith("http://") }
            assertTrue(child.startsWith(relay.url + "/"))
            val media = get(url = child).use { response -> assertEquals(200, response.code); response.body.string() }
            assertTrue(media.contains("#EXT-X-MAP:URI=\"" + relay.url + "/"))
            val segment = media.lineSequence().first { it.startsWith("http://") }
            get(url = segment).use { assertArrayEquals(byteArrayOf(5, 6, 7), it.body.bytes()) }
            get(url = relay.url + "/not-registered").use { assertEquals(404, it.code) }
            assertEquals(listOf("test", "test", "test"), tokenSeen)
        }
    }


    @Test fun unknownCapabilityIsRejectedBeforeHeaderCompletion() {
        val uri = java.net.URI(proxy.url)
        java.net.Socket(uri.host, uri.port).use { socket ->
            socket.soTimeout = 2_000
            socket.getOutputStream().write("GET /unknown HTTP/1.1\r\n".toByteArray())
            socket.getOutputStream().flush()
            assertTrue(socket.getInputStream().bufferedReader().readLine().contains("404"))
        }
    }

    @Test fun slowHeaderBytesCannotExtendTheAbsoluteDeadline() {
        val upstream = "http://127.0.0.1:${server.address.port}/recording"
        AuthenticatedStreamProxy(upstream, emptyMap(), headerTimeoutMs = 250).use { relay ->
            val uri = java.net.URI(relay.url)
            java.net.Socket(uri.host, uri.port).use { socket ->
                socket.soTimeout = 2_000
                val output = socket.getOutputStream()
                output.write("GET ${uri.rawPath} HTTP/1.1\r\nX-Slow: ".toByteArray())
                output.flush()
                val running = java.util.concurrent.atomic.AtomicBoolean(true)
                val writer = kotlin.concurrent.thread(isDaemon = true) {
                    try {
                        while (running.get()) {
                            output.write('x'.code)
                            output.flush()
                            Thread.sleep(25)
                        }
                    } catch (_: Exception) { }
                }
                try {
                    // There is no complete request. The relay must close even
                    // though bytes keep arriving well within each read timeout.
                    assertEquals(-1, socket.getInputStream().read())
                } finally {
                    running.set(false)
                    socket.close()
                    writer.join(1_000)
                }
            }
        }
    }
}

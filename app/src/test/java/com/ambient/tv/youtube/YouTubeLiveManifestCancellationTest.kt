package com.ambient.tv.youtube

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeLiveManifestCancellationTest {
    private val url = "https://example.invalid/master.m3u8"
    private val playlist = """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=100,RESOLUTION=320x180
        low.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=200,RESOLUTION=1280x720
        high.m3u8
    """.trimIndent()

    @Test fun lookupUsesOneRequestAndPreservesQualityAndHeaders() = runBlocking {
        val requests = AtomicInteger()
        val seenHeader = AtomicReference<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            seenHeader.set(chain.request().header("X-Test"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(playlist.toResponseBody()).build()
        }.build()
        try {
            assertEquals("https://example.invalid/low.m3u8",
                resolveYouTubeLiveMpvUrl(url, mapOf("X-Test" to "test-value"), 360, client))
            assertEquals(1, requests.get())
            assertEquals("test-value", seenHeader.get())
        } finally { client.dispatcher.executorService.shutdown() }
    }

    @Test fun partialManifestDoesNotReplaceMaster() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(206).message("Partial Content").header("Content-Range", "bytes 0-127/200")
                .body(playlist.toResponseBody()).build()
        }.build()
        try { assertEquals(url, resolveYouTubeLiveMpvUrl(url, emptyMap(), 720, client)) }
        finally { client.dispatcher.executorService.shutdown() }
    }

    @Test fun cancellationCancelsTheCallBeforeBlockedNetworkWorkerReturns() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val call = AtomicReference<Call>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            call.set(chain.call())
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(playlist.toResponseBody()).build()
        }.build()
        val pending = async(Dispatchers.Default) { resolveYouTubeLiveMpvUrl(url, emptyMap(), 720, client) }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            withTimeout(2_000) { pending.cancelAndJoin() }
            assertTrue(pending.isCancelled)
            assertTrue(call.get().isCanceled())
        } finally {
            release.countDown()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun refreshedSameUrlBypassesInitialVariantAndObsoleteLookup() {
        assertTrue(shouldResolveYouTubeLiveVariant(url, url, 0, 0))
        assertFalse(shouldResolveYouTubeLiveVariant(url, url, 0, 1))
        assertFalse(shouldResolveYouTubeLiveVariant(url, "$url?new=1", 0, 0))
        assertFalse(shouldResolveYouTubeLiveVariant(null, url, 0, 0))
    }

    @Test fun liveWindowSummaryNeverEchoesUntrustedTagValues() {
        val summary = describeYouTubeLiveWindow("""
            #EXTM3U
            #EXT-X-TARGETDURATION:https://example.invalid/secret
            #EXT-X-MEDIA-SEQUENCE:token
            #EXT-X-PLAYLIST-TYPE:private
            #EXTINF:5.0,
            segment.ts
        """.trimIndent())!!
        assertEquals("segments=1 window_s=5 target_s=? first_sequence=? type=none ended=false dated=false", summary)
    }
}

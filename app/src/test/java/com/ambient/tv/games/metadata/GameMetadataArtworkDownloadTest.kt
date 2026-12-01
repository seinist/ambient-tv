package com.ambient.tv.games.metadata

import android.app.Application
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.data.local.memoryPreferences
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Collections
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, manifest = Config.NONE)
class GameMetadataArtworkDownloadTest {
    @get:Rule val temporary = TemporaryFolder()
    private val provider = GameMetadataProviderIds.LIBRETRO
    private val canonical = "https://thumbnails.libretro.com/Nintendo%20-%20Game%20Boy/Named_Boxarts/Tetris%20(World)%20(Rev%201).png"
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9Zl9sAAAAASUVORK5CYII=")

    private class Fixture(val providers: GameMetadataProviders, val client: OkHttpClient, val requests: List<Request>, val tokens: TokenStore) : AutoCloseable {
        override fun close() {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
        }
    }

    private fun fixture(answer: (Request) -> Response): Fixture {
        val preferences = AppPreferences(memoryPreferences())
        val tokens = TokenStore(memoryPreferences(), preferences).apply {
            setGameMetadataCredentials(GameMetadataCredentials(theGamesDbApiKey = "private-other-provider-key"))
        }
        val providers = GameMetadataProviders(GameMetadataSettings(preferences, tokens), Json,
            ConnectionPool(), Dispatcher(), RuntimeEnvironment.getApplication())
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val field = providers.javaClass.getDeclaredField("client").apply { isAccessible = true }
        val client = (field.get(providers) as OkHttpClient).newBuilder().addInterceptor { chain ->
            requests += chain.request()
            answer(chain.request())
        }.build()
        field.set(providers, client)
        return Fixture(providers, client, requests, tokens)
    }

    private fun response(request: Request, code: Int = 200, body: ResponseBody = png.toResponseBody("image/png".toMediaType()),
        location: String? = null): Response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        .code(code).message("Test response").body(body).apply { if (location != null) header("Location", location) }.build()

    private fun missing(request: Request) = response(request, 404, byteArrayOf().toResponseBody())
    private fun destination() = File(temporary.newFolder(), "artwork.part").apply { writeText("stale staging bytes") }

    @Test fun completeArtworkIndexSuppressesAutomaticMissesButNotExplicitRefresh() = runBlocking {
        fixture { request ->
            if (request.url.host == "api.github.com") response(request, body =
                """{"truncated":false,"tree":[{"path":"Named_Boxarts/Another Game.png","type":"blob"}]}"""
                    .toResponseBody("application/json".toMediaType()))
            else missing(request)
        }.use { fixture ->
            // Use an isolated cache directory: other tests must not inherit index hints.
            val cache = File(RuntimeEnvironment.getApplication().cacheDir, "game_libretro_artwork_index")
            cache.deleteRecursively()
            try {
                fixture.providers.prepareLibretroArtworkIndexes(listOf("gb"))
                val before = fixture.requests.size
                assertTrue(before > 0)
                assertFalse(fixture.providers.downloadArtwork(provider, canonical, destination(), useIndex = true))
                assertEquals(before, fixture.requests.size)
                assertFalse(fixture.providers.downloadArtwork(provider, canonical, destination()))
                assertEquals(before + 2, fixture.requests.size)
            } finally { cache.deleteRecursively() }
        }
    }

    @Test fun truncatedOrMalformedIndexCannotBecomeAnAuthoritativeMiss() {
        for (value in listOf(
            """{"truncated":true,"tree":[{"path":"Named_Boxarts/Test.png","type":"blob"}]}""",
            """{"tree":[{"path":"Named_Boxarts/Test.png","type":"blob"}]}""",
            """{"truncated":false,"tree":[{"path":"../Test.png","type":"blob"}]}""")) {
            assertNull(parseLibretroArtworkIndex(Json.parseToJsonElement(value) as kotlinx.serialization.json.JsonObject))
        }
    }

    @Test fun primaryNotFoundUsesTheOfficialMirrorWithoutForwardingQueriesOrCredentials() = runBlocking {
        fixture { request -> if (request.url.host == "thumbnails.libretro.com") missing(request) else response(request) }.use { fixture ->
            val target = destination()
            assertTrue(withTimeout(5_000) { fixture.providers.downloadArtwork(provider, "$canonical?apikey=secret&download=1#secret", target) })
            assertArrayEquals(png, target.readBytes())
            assertEquals(2, fixture.requests.size)
            val mirror = fixture.requests.last()
            assertEquals(listOf("libretro-thumbnails", "Nintendo_-_Game_Boy", "master", "Named_Boxarts",
                "Tetris (World) (Rev 1).png"), mirror.url.pathSegments)
            assertEquals("raw.githubusercontent.com", mirror.url.host)
            assertNull(mirror.url.query)
            assertNull(mirror.url.fragment)
            fixture.requests.forEach { assertNull(it.header("Authorization")); assertNull(it.url.queryParameter("apikey")) }
        }
    }

    @Test fun aValidPrimaryImageDoesNotContactTheMirror() = runBlocking {
        fixture { response(it) }.use { fixture ->
            val target = destination()
            assertTrue(fixture.providers.downloadArtwork(provider, canonical, target))
            assertArrayEquals(png, target.readBytes())
            assertEquals(1, fixture.requests.size)
        }
    }

    @Test fun invalidMimeEmptyAndOversizedBodiesCanRecoverAndNeverLeavePartialPrimaryBytes() = runBlocking {
        for (invalid in listOf("mime", "empty", "declared-size", "stream-size")) {
            fixture { request ->
                if (request.url.host != "thumbnails.libretro.com") response(request)
                else response(request, body = when (invalid) {
                    "mime" -> "upstream error page".toResponseBody("text/html".toMediaType())
                    "empty" -> byteArrayOf().toResponseBody("image/png".toMediaType())
                    else -> object : ResponseBody() {
                        private val source = Buffer().write(
                            if (invalid == "declared-size") png else ByteArray(GameMetadataProviders.MAX_IMAGE_BYTES.toInt() + 1))
                        override fun contentType(): MediaType = "image/png".toMediaType()
                        override fun contentLength(): Long = if (invalid == "declared-size") GameMetadataProviders.MAX_IMAGE_BYTES + 1 else -1
                        override fun source(): BufferedSource = source
                    }
                })
            }.use { fixture ->
                val target = destination()
                assertTrue(withTimeout(5_000) { fixture.providers.downloadArtwork(provider, canonical, target) })
                assertArrayEquals(invalid, png, target.readBytes())
                assertEquals(invalid, 2, fixture.requests.size)
            }
        }
    }

    @Test fun onlyTwoRealMissesReturnFalseWhileAnyInvalidAlternativeRemainsAnError() = runBlocking {
        for (primaryInvalid in listOf(false, true)) for (mirrorInvalid in listOf(false, true)) {
            fixture { request ->
                if (if (request.url.host == "thumbnails.libretro.com") primaryInvalid else mirrorInvalid)
                    response(request, body = "bad body".toResponseBody("text/html".toMediaType())) else missing(request)
            }.use { fixture ->
                val target = destination()
                val result = runCatching { fixture.providers.downloadArtwork(provider, canonical, target) }
                if (primaryInvalid || mirrorInvalid) {
                    assertEquals(GameMetadataFailure.INVALID_RESPONSE, (result.exceptionOrNull() as? GameMetadataProviderException)?.kind)
                } else assertEquals(false, result.getOrThrow())
                assertFalse(target.exists())
                assertEquals(2, fixture.requests.size)
            }
        }
    }

    @Test fun credentialsRateLimitsAndNetworkFailuresNeverTriggerFallback() = runBlocking {
        for ((status, expected) in listOf(401 to GameMetadataFailure.CREDENTIALS, 403 to GameMetadataFailure.CREDENTIALS,
            429 to GameMetadataFailure.RATE_LIMIT, 503 to GameMetadataFailure.NETWORK, 0 to GameMetadataFailure.NETWORK)) {
            fixture { request -> if (status == 0) throw IOException("offline") else response(request, status) }.use { fixture ->
                val target = destination()
                val failure = runCatching { fixture.providers.downloadArtwork(provider, canonical, target) }.exceptionOrNull()
                assertEquals(expected, (failure as? GameMetadataProviderException)?.kind)
                assertEquals(1, fixture.requests.size)
                assertFalse(target.exists())
            }
        }
    }

    @Test fun foreignMirrorRedirectsAreRejectedBeforeAnyForeignRequest() = runBlocking {
        fixture { request -> if (request.url.host == "thumbnails.libretro.com") missing(request)
            else response(request, 302, location = "https://raw.githubusercontent.com/other/private/master/file.png")
        }.use { fixture ->
            val target = destination()
            val failure = runCatching { fixture.providers.downloadArtwork(provider, canonical, target) }.exceptionOrNull()
            assertEquals(GameMetadataFailure.INVALID_RESPONSE, (failure as? GameMetadataProviderException)?.kind)
            assertEquals(2, fixture.requests.size)
            assertFalse(target.exists())
        }
    }

    @Test fun anotherProviderNeverUsesLibretroAsAnAutomaticFallback() = runBlocking {
        fixture { missing(it) }.use { fixture ->
            val target = destination()
            assertFalse(fixture.providers.downloadArtwork(GameMetadataProviderIds.THEGAMESDB,
                "https://cdn.thegamesdb.net/images/large/boxart/front/42.png", target))
            assertEquals(1, fixture.requests.size)
            assertFalse(target.exists())
        }
    }

    @Test fun partialOrLengthMismatchedPrimaryCannotPublishAndUsesMirror() = runBlocking {
        for (invalid in listOf("partial", "content-range", "created", "short", "long")) {
            fixture { request ->
                if (request.url.host != "thumbnails.libretro.com") response(request)
                else when (invalid) {
                    "partial" -> response(request, 206)
                    "created" -> response(request, 201)
                    "content-range" -> response(request).newBuilder().header("Content-Range", "bytes 0-1/2").build()
                    else -> response(request, body = object : ResponseBody() {
                        private val bytes = Buffer().write(png)
                        override fun contentType(): MediaType = "image/png".toMediaType()
                        override fun contentLength(): Long = png.size.toLong() + if (invalid == "short") 1 else -1
                        override fun source(): BufferedSource = bytes
                    })
                }
            }.use { fixture ->
                val target = destination()
                assertTrue(invalid, fixture.providers.downloadArtwork(provider, canonical, target))
                assertArrayEquals(invalid, png, target.readBytes())
                assertEquals(invalid, 2, fixture.requests.size)
            }
        }
    }

    @Test fun redirectResponseIsClosedBeforeFollowingLocation() = runBlocking {
        val closed = java.util.concurrent.atomic.AtomicBoolean()
        val mirror = "https://thumbnails.libretro.com/Nintendo%20-%20Game%20Boy/Named_Boxarts/redirected.png"
        fixture { request ->
            if (request.url.encodedPath.endsWith("/redirected.png")) {
                assertTrue(closed.get())
                response(request)
            } else {
                val body = object : ResponseBody() {
                    private val buffer = object : okio.ForwardingSource(Buffer()) {
                        override fun close() { closed.set(true); super.close() }
                    }.buffer()
                    override fun contentType(): MediaType = "text/plain".toMediaType()
                    override fun contentLength(): Long = 0
                    override fun source(): BufferedSource = buffer
                }
                response(request, 302, body, mirror)
            }
        }.use { fixture ->
            val target = destination()
            assertTrue(withTimeout(5_000) { fixture.providers.downloadArtwork(provider, canonical, target) })
            assertTrue(closed.get())
            assertArrayEquals(png, target.readBytes())
            assertEquals(2, fixture.requests.size)
        }
    }

    @Test fun providerJsonRejectsPartialMalformedAndDeepResponses() = runBlocking {
        for (invalid in listOf("partial", "content-range", "utf8", "depth", "length")) {
            fixture { request ->
                val data = when (invalid) {
                    "utf8" -> byteArrayOf(0x7b, 0x22, 0xff.toByte(), 0x22, 0x3a, 0x30, 0x7d)
                    "depth" -> ("{\"a\":" + "[".repeat(128) + "0" + "]".repeat(128) + "}").toByteArray()
                    else -> "{}".toByteArray()
                }
                val body = object : ResponseBody() {
                    private val bytes = Buffer().write(data)
                    override fun contentType(): MediaType = "application/json".toMediaType()
                    override fun contentLength(): Long = data.size.toLong() + if (invalid == "length") 1 else 0
                    override fun source(): BufferedSource = bytes
                }
                response(request, if (invalid == "partial") 206 else 200, body).newBuilder().apply {
                    if (invalid == "content-range") header("Content-Range", "bytes 0-1/2")
                }.build()
            }.use { fixture ->
                val failure = withTimeout(5_000) {
                    runCatching { fixture.providers.search(GameMetadataQuery("gb", "Tetris", "Tetris.gb"),
                        GameMetadataProviderIds.THEGAMESDB) }.exceptionOrNull()
                }
                assertEquals(invalid, GameMetadataFailure.INVALID_RESPONSE, (failure as? GameMetadataProviderException)?.kind)
                assertTrue(fixture.requests.isNotEmpty())
            }
        }
    }

    @Test fun redirectAndRateLimitRetainTheOriginalAccountAfterCredentialChange() = runBlocking {
        val oldKey = "private-other-provider-key"
        val newKey = "replacement-provider-key"
        val calls = java.util.concurrent.atomic.AtomicInteger()
        lateinit var active: Fixture
        active = fixture { request ->
            when (calls.incrementAndGet()) {
                1 -> {
                    assertEquals(oldKey, request.url.queryParameter("apikey"))
                    active.tokens.setGameMetadataCredentials(GameMetadataCredentials(theGamesDbApiKey = newKey))
                    response(request, 302, location = "https://api.thegamesdb.net/v1/Platforms?apikey=untrusted")
                }
                2 -> {
                    assertEquals(oldKey, request.url.queryParameter("apikey"))
                    response(request, 429).newBuilder().header("Retry-After", "60").build()
                }
                else -> {
                    assertEquals(newKey, request.url.queryParameter("apikey"))
                    response(request, 429).newBuilder().header("Retry-After", "60").build()
                }
            }
        }
        active.use { fixture ->
            suspend fun limited() {
                val failure = withTimeout(5_000) {
                    runCatching { fixture.providers.search(GameMetadataQuery("gb", "Tetris", "Tetris.gb"),
                        GameMetadataProviderIds.THEGAMESDB) }.exceptionOrNull()
                }
                assertEquals(GameMetadataFailure.RATE_LIMIT, (failure as? GameMetadataProviderException)?.kind)
            }
            limited()
            assertEquals(2, calls.get())
            limited()
            assertEquals(3, calls.get())
            fixture.tokens.setGameMetadataCredentials(GameMetadataCredentials(theGamesDbApiKey = oldKey))
            limited()
            assertEquals(3, calls.get())
        }
    }
}

package com.ambient.tv.ui.common.shadertoy

import com.ambient.tv.BuildConfig
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.util.boundedBytes
import com.ambient.tv.util.boundedString
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** One search hit: readable and supported ([shader]), or why it cannot be shown here. */
data class ShadertoySearchHit(
    val id: String,
    val shader: ShadertoyApiShader? = null,
    /** The `Shader` object as received; stored unchanged on download. */
    internal val json: String? = null,
    val unsupported: ShadertoyUnsupportedException.Reason? = null,
)

data class ShadertoySearchPage(val total: Int, val hits: List<ShadertoySearchHit>)

/** Shadertoy.com reports a bad or missing key as an answer, not as an HTTP status. */
class ShadertoyKeyException(message: String) : IOException(message)

/**
 * The Shadertoy.com API (https://www.shadertoy.com/howto): search and download of shaders whose
 * authors made them "Public + API". Needs an app key: built into the build, or the user's own.
 */
@Singleton
class ShadertoyApi @Inject constructor(
    private val tokens: TokenStore,
    @com.ambient.tv.di.SharedOkHttp connectionPool: okhttp3.ConnectionPool,
    @com.ambient.tv.di.SharedOkHttp dispatcher: okhttp3.Dispatcher,
) {
    private val http = OkHttpClient.Builder()
        .connectionPool(connectionPool).dispatcher(dispatcher)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    val configured: Boolean get() = !tokens.shadertoyApiKey.isNullOrBlank()

    enum class Sort(val key: String) { POPULAR("popular"), LOVE("love"), HOT("hot"), NEWEST("newest") }

    enum class Filter(val key: String?) { AUDIO("musicstream"), MICROPHONE("soundinput"), ALL(null) }

    /**
     * One page of [query] (an empty query lists everything). Each hit is read in full, a few at
     * a time, so the list shows names, authors and whether the shader works here.
     */
    suspend fun search(query: String, sort: Sort, filter: Filter, from: Int, count: Int = PAGE): ShadertoySearchPage =
        withContext(Dispatchers.IO) {
            val term = query.trim()
            val first = from.coerceAtLeast(0)
            val size = count.coerceIn(1, 50)
            // An empty search lists all shaders with the same sort, paging and filter.
            val url = (if (term.isEmpty()) "$BASE/api/v1/shaders".toHttpUrl().newBuilder()
                else "$BASE/api/v1/shaders/query".toHttpUrl().newBuilder().addPathSegment(term))
                .addQueryParameter("sort", sort.key)
                .addQueryParameter("from", first.toString())
                .addQueryParameter("num", size.toString())
                .apply { filter.key?.let { addQueryParameter("filter", it) } }
                .addQueryParameter("key", key())
                .build()
            val (total, all) = try {
                ShadertoyFormat.queryResults(get(url.toString()))
            } catch (error: IllegalStateException) {
                throw keyOrIo(error)
            }
            // Should the service ignore paging, page the complete list here.
            val ids = if (all.size > size) all.drop(first).take(size) else all
            val permits = Semaphore(4)
            val hits = coroutineScope {
                ids.map { id ->
                    async {
                        permits.withPermit {
                            try {
                                hit(id)
                            } catch (error: ShadertoyKeyException) {
                                throw error
                            } catch (error: IOException) {
                                ShadertoySearchHit(id, unsupported = ShadertoyUnsupportedException.Reason.FORMAT)
                            } catch (error: RuntimeException) {
                                ShadertoySearchHit(id, unsupported = ShadertoyUnsupportedException.Reason.FORMAT)
                            }
                        }
                    }
                }.awaitAll()
            }
            ShadertoySearchPage(total, hits)
        }

    /** Reads one shader by its id (as in shadertoy.com/view/<id>). */
    suspend fun shader(id: String): ShadertoySearchHit = withContext(Dispatchers.IO) { hit(id) }

    /** Fetches the images of [hit]; the caller stores them with the shader. */
    suspend fun media(hit: ShadertoySearchHit): Map<String, ByteArray> = withContext(Dispatchers.IO) {
        val shader = checkNotNull(hit.shader)
        shader.media.associateWith { path ->
            checkNotNull(ShadertoyFormat.mediaFileName(path))
            val request = Request.Builder().url(BASE + path).header("User-Agent", USER_AGENT).build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                response.body.boundedBytes(MAX_MEDIA_BYTES, "Shadertoy image")
            }
        }
    }

    private fun hit(id: String): ShadertoySearchHit {
        val url = "$BASE/api/v1/shaders".toHttpUrl().newBuilder().addPathSegment(id).addQueryParameter("key", key()).build()
        val text = get(url.toString())
        val root = json.parseToJsonElement(text).jsonObject
        root["Error"]?.let { throw keyOrIo(IllegalStateException(it.toString().trim('"'))) }
        val inner = root["Shader"]?.jsonObject ?: throw IOException("No shader in answer")
        return try {
            ShadertoySearchHit(id, ShadertoyFormat.apiShader(inner), inner.toString())
        } catch (error: ShadertoyUnsupportedException) {
            ShadertoySearchHit(id, unsupported = error.reason)
        }
    }

    private fun get(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            response.body.boundedString(MAX_JSON_BYTES, "Shadertoy answer")
        }
    }

    private fun key(): String = tokens.shadertoyApiKey?.takeIf(String::isNotBlank)
        ?: throw ShadertoyKeyException("No Shadertoy API key")

    private fun keyOrIo(error: IllegalStateException): IOException {
        val message = error.message.orEmpty()
        return if (message.contains("key", ignoreCase = true)) ShadertoyKeyException(message) else IOException(message)
    }

    companion object {
        private const val BASE = "https://www.shadertoy.com"
        const val PAGE = 20
        private const val MAX_JSON_BYTES = 4L * 1024 * 1024
        private const val MAX_MEDIA_BYTES = 8L * 1024 * 1024
        private val USER_AGENT = "AmbientTV/${BuildConfig.VERSION_NAME}"
    }
}

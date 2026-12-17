package com.ambient.tv.data.mymedia.scrape

import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.trailers.isTmdbV3Key
import com.ambient.tv.util.boundedString
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Why a scraper request failed (plan section 6.1, as `GameMetadataFailure`). */
sealed class TmdbFailure(message: String) : java.io.IOException(message) {
    /** No key, or TMDB rejected it: the whole run stops. */
    class Credentials : TmdbFailure("TMDB key missing or rejected")
    class RateLimited(val retryAfterSeconds: Long) : TmdbFailure("TMDB rate limit")
    class NotFound : TmdbFailure("TMDB: not found")
    class Invalid(message: String) : TmdbFailure(message)
}

/**
 * The few TMDB v3 endpoints "My Media" needs. Uses the app's TMDB key (built in, or the one set
 * for Trailers). Never sends media-server credentials; at most four requests at a time and a
 * short pause between them, so a large first scrape stays well below TMDB's limits.
 */
@Singleton
class TmdbClient internal constructor(private val tokens: TokenStore, private val client: OkHttpClient) {
    @Inject constructor(
        tokens: TokenStore,
        @com.ambient.tv.di.SharedOkHttp connectionPool: okhttp3.ConnectionPool,
        @com.ambient.tv.di.SharedOkHttp dispatcher: okhttp3.Dispatcher,
    ) : this(tokens, OkHttpClient.Builder().connectionPool(connectionPool).dispatcher(dispatcher)
        .callTimeout(20, TimeUnit.SECONDS).addInterceptor(com.ambient.tv.diagnostics.DiagnosticHttpInterceptor).build())

    private val json = Json { ignoreUnknownKeys = true }
    private val permits = Semaphore(4)
    @Volatile private var blockedUntil = 0L

    val configured: Boolean get() = !tokens.tmdbApiKey.isNullOrBlank()

    data class SearchHit(val id: String, val title: String, val originalTitle: String?, val year: Int?, val popularity: Double,
                         val overview: String?, val posterPath: String?)

    suspend fun searchMovies(query: String, year: Int?, language: String): List<SearchHit> =
        search("search/movie", query, year?.let { mapOf("year" to it.toString()) }.orEmpty(), language, "title", "original_title", "release_date")

    suspend fun searchShows(query: String, year: Int?, language: String): List<SearchHit> =
        search("search/tv", query, year?.let { mapOf("first_air_date_year" to it.toString()) }.orEmpty(), language, "name", "original_name", "first_air_date")

    private suspend fun search(path: String, query: String, extra: Map<String, String>, language: String,
                               titleKey: String, originalKey: String, dateKey: String): List<SearchHit> {
        val body = get(path, mapOf("query" to query.take(200), "language" to language, "include_adult" to "false") + extra)
        return body["results"]?.array().orEmpty().mapNotNull { element ->
            val o = element.obj() ?: return@mapNotNull null
            SearchHit(id = o.string("id") ?: return@mapNotNull null, title = o.string(titleKey).orEmpty(),
                originalTitle = o.string(originalKey), year = o.string(dateKey)?.take(4)?.toIntOrNull(),
                popularity = o.double("popularity") ?: 0.0, overview = o.string("overview"), posterPath = o.string("poster_path"))
        }
    }

    /** TMDB id of an IMDb (`tt…`) or TheTVDB id; [tv] picks the result list. */
    suspend fun find(externalId: String, source: String, tv: Boolean): String? {
        val body = get("find/$externalId", mapOf("external_source" to source))
        val list = body[if (tv) "tv_results" else "movie_results"]?.array().orEmpty()
        return list.firstOrNull()?.obj()?.string("id")
    }

    suspend fun movie(id: String, language: String): JsonObject = get("movie/$id", mapOf("language" to language,
        "append_to_response" to "credits,images,release_dates,external_ids,videos",
        "include_image_language" to imageLanguages(language)))

    suspend fun show(id: String, language: String): JsonObject = get("tv/$id", mapOf("language" to language,
        "append_to_response" to "credits,images,content_ratings,external_ids",
        "include_image_language" to imageLanguages(language)))

    suspend fun season(showId: String, number: Int, language: String): JsonObject = get("tv/$showId/season/$number", mapOf("language" to language))

    suspend fun alternativeImages(path: String, language: String): JsonObject = get("$path/images", mapOf("include_image_language" to imageLanguages(language)))

    private fun imageLanguages(language: String) = listOf(language.substringBefore('-'), "en", "null").distinct().joinToString(",")

    private suspend fun get(path: String, parameters: Map<String, String>): JsonObject {
        val key = tokens.tmdbApiKey?.trim()?.takeIf(String::isNotEmpty) ?: throw TmdbFailure.Credentials()
        val v3 = isTmdbV3Key(key)
        val url = "https://api.themoviedb.org/3/$path".toHttpUrl().newBuilder().apply {
            parameters.forEach { (name, value) -> addQueryParameter(name, value) }
            if (v3) addQueryParameter("api_key", key)
        }.build()
        repeat(3) { attempt ->
            val wait = blockedUntil - System.currentTimeMillis()
            if (wait > 0) delay(wait.coerceAtMost(30_000))
            val result = permits.withPermit {
                runInterruptible(Dispatchers.IO) {
                    client.newCall(Request.Builder().url(url).header("Accept", "application/json").apply {
                        if (!v3) header("Authorization", "Bearer $key")
                    }.build()).execute().use { response ->
                        when {
                            response.isSuccessful -> Result.success(json.parseToJsonElement(response.body.boundedString(4L * 1024 * 1024, "TMDB response")).jsonObject)
                            response.code == 401 || response.code == 403 -> Result.failure(TmdbFailure.Credentials())
                            response.code == 404 -> Result.failure(TmdbFailure.NotFound())
                            response.code == 429 -> Result.failure(TmdbFailure.RateLimited(response.header("Retry-After")?.toLongOrNull() ?: 5L))
                            response.code in 500..599 -> Result.failure(java.io.IOException("TMDB HTTP ${response.code}"))
                            else -> Result.failure(TmdbFailure.Invalid("TMDB HTTP ${response.code}"))
                        }
                    }
                }
            }
            result.getOrNull()?.let { delay(PAUSE_MS); return it }
            val error = result.exceptionOrNull()!!
            if (error is TmdbFailure.RateLimited && attempt < 2) {
                blockedUntil = System.currentTimeMillis() + error.retryAfterSeconds.coerceIn(1, 60) * 1000
                return@repeat
            }
            throw error
        }
        throw TmdbFailure.RateLimited(30)
    }

    companion object {
        private const val PAUSE_MS = 120L
        const val IMAGE_BASE = "https://image.tmdb.org/t/p/"

        fun image(path: String?, size: String): String? = path?.takeIf { it.startsWith("/") }?.let { "$IMAGE_BASE$size$it" }
    }
}

// ---- tolerant JSON access ------------------------------------------------------------------------

internal fun JsonElement.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement.array(): JsonArray? = this as? JsonArray
internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.mapNotNull { it.obj() }.orEmpty()
internal fun JsonObject.child(key: String): JsonObject? = this[key]?.obj()

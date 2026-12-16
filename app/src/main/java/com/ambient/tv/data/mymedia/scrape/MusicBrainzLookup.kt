package com.ambient.tv.data.mymedia.scrape

import com.ambient.tv.BuildConfig
import com.ambient.tv.data.mymedia.ArtRef
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaSettings
import com.ambient.tv.data.mymedia.MyMediaWriter
import com.ambient.tv.data.mymedia.args
import com.ambient.tv.data.mymedia.list
import com.ambient.tv.data.mymedia.scan.FileNameParser
import com.ambient.tv.data.mymedia.scan.MyMediaMusicScanner
import com.ambient.tv.data.mymedia.values
import com.ambient.tv.util.boundedString
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

/**
 * Optional album lookup for music libraries (plan sections 5.3 and stage 6, off by default):
 * albums without a MusicBrainz id are searched on MusicBrainz by album and album artist; a clear
 * hit stores the release-group id and, for albums without a cover, the Cover Art Archive front
 * cover as a remote picture (the picture phase stores it). One request per second as MusicBrainz
 * asks, a descriptive User-Agent, nothing but album and artist names is sent. An album without a
 * hit is marked (empty id) and not asked again until "Reload all metadata".
 */
@Singleton
class MusicBrainzLookup internal constructor(
    private val db: MyMediaDatabase,
    private val settings: MyMediaSettings,
    private val client: OkHttpClient,
) {
    @Inject constructor(
        db: MyMediaDatabase,
        settings: MyMediaSettings,
        @com.ambient.tv.di.SharedOkHttp connectionPool: okhttp3.ConnectionPool,
        @com.ambient.tv.di.SharedOkHttp dispatcher: okhttp3.Dispatcher,
    ) : this(db, settings, OkHttpClient.Builder().connectionPool(connectionPool).dispatcher(dispatcher)
        .callTimeout(20, TimeUnit.SECONDS).addInterceptor(com.ambient.tv.diagnostics.DiagnosticHttpInterceptor).build())

    private val json = Json { ignoreUnknownKeys = true }

    data class Album(val id: Long, val title: String, val artist: String, val year: Int?, val compilation: Boolean, val hasCover: Boolean)

    data class Hit(val id: String, val title: String, val artist: String, val year: Int?, val score: Int)

    /** Looks up at most [limit] albums; returns how many got an id. */
    suspend fun run(limit: Int = MAX_PER_RUN, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): Int {
        if (!settings.musicBrainz) return 0
        val albums = db.read { database ->
            database.list("""SELECT a.id, a.title, ar.name, a.year, a.compilation,
                    EXISTS(SELECT 1 FROM artwork w WHERE w.owner_type='album' AND w.owner_id=a.id AND w.kind='poster')
                FROM album a JOIN artist ar ON ar.id=a.artist_id WHERE a.mbid IS NULL ORDER BY a.added_at DESC LIMIT ${limit.coerceIn(1, 1000)}""") {
                Album(it.getLong(0), it.getString(1), it.getString(2), if (it.isNull(3)) null else it.getInt(3), it.getInt(4) == 1, it.getInt(5) == 1)
            }
        }
        var found = 0
        albums.forEachIndexed { index, album ->
            currentCoroutineContext().ensureActive()
            onProgress(index, albums.size)
            val hit = try {
                best(album, search(album))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // Offline or MusicBrainz busy: stop and try the rest next time.
                Timber.tag("mymedia").i(error, "MusicBrainz lookup stopped")
                onProgress(albums.size, albums.size)
                return found
            }
            db.write { database ->
                database.update("album", values("mbid" to (hit?.id ?: "")), "id=? AND mbid IS NULL", args(album.id))
                if (hit != null) {
                    if (album.year == null && hit.year != null) database.update("album", values("year" to hit.year), "id=?", args(album.id))
                    MyMediaWriter.setArtwork(database, MyMediaDatabase.ALBUM, album.id,
                        ArtRef("poster", "remote", "$COVER_ART/release-group/${hit.id}/front-500", provider = "coverartarchive"), overwrite = false)
                }
            }
            if (hit != null) found++
            delay(PAUSE_MS)
        }
        onProgress(albums.size, albums.size)
        return found
    }

    private suspend fun search(album: Album): List<Hit> {
        val artistQuery = if (album.compilation || album.artist == MyMediaMusicScanner.UNKNOWN) "" else " AND artist:\"${escape(album.artist)}\""
        val url = "$API/release-group/".toHttpUrl().newBuilder()
            .addQueryParameter("query", "releasegroup:\"${escape(album.title)}\"$artistQuery")
            .addQueryParameter("fmt", "json").addQueryParameter("limit", "5").build()
        val body = runInterruptible(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", USER_AGENT).build())
                .execute().use { response ->
                    if (response.code == 503) throw java.io.IOException("MusicBrainz busy")
                    if (!response.isSuccessful) throw java.io.IOException("MusicBrainz HTTP ${response.code}")
                    response.body.boundedString(MAX_BYTES, "MusicBrainz response")
                }
        }
        return parse(json.parseToJsonElement(body).jsonObject)
    }

    companion object {
        private const val API = "https://musicbrainz.org/ws/2"
        private const val COVER_ART = "https://coverartarchive.org"
        private const val PAUSE_MS = 1_100L
        private const val MAX_PER_RUN = 200
        private const val MAX_BYTES = 512L * 1024
        private val USER_AGENT = "AmbientTV/${BuildConfig.VERSION_NAME} ( https://github.com/seinist/ambient-tv )"

        /** Lucene query syntax: quotes and backslashes are escaped inside a phrase. */
        internal fun escape(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"")

        internal fun parse(root: JsonObject): List<Hit> = root["release-groups"]?.jsonArray.orEmpty().mapNotNull { element ->
            val group = element.jsonObject
            val id = group["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val title = group["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val artist = group["artist-credit"]?.jsonArray.orEmpty().joinToString("") { credit ->
                val c = credit.jsonObject
                (c["name"]?.jsonPrimitive?.contentOrNull ?: c["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()) +
                    c["joinphrase"]?.jsonPrimitive?.contentOrNull.orEmpty()
            }
            val year = group["first-release-date"]?.jsonPrimitive?.contentOrNull?.take(4)?.toIntOrNull()
            Hit(id, title, artist, year, group["score"]?.jsonPrimitive?.intOrNull ?: 0)
        }

        /** A hit counts only when the album title matches exactly (normalized) and, unless a compilation, the artist too. */
        internal fun best(album: Album, hits: List<Hit>): Hit? {
            val title = FileNameParser.normalize(album.title)
            val artist = FileNameParser.normalize(album.artist)
            return hits.filter { hit ->
                hit.score >= 90 && FileNameParser.normalize(hit.title) == title &&
                    (album.compilation || album.artist == MyMediaMusicScanner.UNKNOWN || FileNameParser.normalize(hit.artist) == artist)
            }.sortedWith(compareByDescending<Hit> { album.year != null && it.year == album.year }.thenByDescending { it.score }).firstOrNull()
        }
    }
}

package com.ambient.tv.data.mymedia

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.R
import com.ambient.tv.data.browse.PlaybackAccessProbe
import com.ambient.tv.data.files.FileListing
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.domain.model.ThemeMusic
import com.ambient.tv.data.files.FileKinds
import com.ambient.tv.data.files.FilePaths
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.files.MediaFileServer
import com.ambient.tv.data.files.SidecarSubtitles
import com.ambient.tv.data.files.SubtitleText
import com.ambient.tv.data.mymedia.scan.ExtrasFilter
import com.ambient.tv.data.mymedia.scan.FileNameParser
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import com.ambient.tv.domain.model.ArtworkChoice
import com.ambient.tv.domain.model.ArtworkKind
import com.ambient.tv.domain.model.LibraryRecommendation
import com.ambient.tv.domain.model.LibrarySection
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.model.VideoNeighbors
import com.ambient.tv.domain.model.MediaTrack
import com.ambient.tv.domain.model.MediaTrackType
import com.ambient.tv.domain.model.MediaVersion
import com.ambient.tv.domain.model.MetadataEditSupport
import com.ambient.tv.domain.model.MetadataField
import com.ambient.tv.domain.model.MetadataFields
import com.ambient.tv.domain.model.MetadataMatch
import com.ambient.tv.domain.model.PlexServerIdentity
import com.ambient.tv.domain.repository.MediaRepository
import com.ambient.tv.util.suspendResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "My Media" as a [MediaRepository]: sections are libraries, the shared section, detail and
 * player screens show and play its entries. Everything comes from `my_media.db`; only playback
 * opens the source (through the loopback bridge, like Files), and nothing here wakes a NAS
 * except a playback request on a source with automatic wake.
 */
@Singleton
class MyMediaRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: MyMediaDatabase,
    private val libraries: MyMediaLibraries,
    private val settings: MyMediaSettings,
    private val artwork: MyMediaArtwork,
    private val files: FileStore,
    private val access: FileAccess,
    private val server: MediaFileServer,
    private val scanner: MyMediaScanner,
    private val editing: dagger.Lazy<MyMediaEditing>,
) : MediaRepository {

    @Volatile private var sectionsCache: List<LibrarySection>? = null
    private val itemCache = object : LinkedHashMap<String, MediaItem>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MediaItem>?) = size > 200
    }
    private val sectionItemsCache = HashMap<String, Pair<Long, List<MediaItem>>>()

    private fun visibleStates(): String = if (settings.showUnrecognized) "('matched','pending','uncertain','unmatched')" else "('matched','pending')"

    // ---- caches -------------------------------------------------------------------------------

    override fun cachedLibrarySections(): List<LibrarySection>? = sectionsCache
    override fun cachedOnDeck(): List<MediaItem>? = null
    override fun cachedSectionItems(sectionKey: String): List<MediaItem>? = synchronized(sectionItemsCache) {
        sectionItemsCache[sectionKey]?.takeIf { it.first == db.revision.value }?.second
    }
    override fun cachedMediaItem(ratingKey: String): MediaItem? = synchronized(itemCache) { itemCache[ratingKey] }
    override fun invalidateCaches() {
        sectionsCache = null
        synchronized(itemCache) { itemCache.clear() }
        synchronized(sectionItemsCache) { sectionItemsCache.clear() }
    }
    override fun invalidateSectionCache(sectionKey: String) { synchronized(sectionItemsCache) { sectionItemsCache.remove(sectionKey) } }

    private fun remember(item: MediaItem): MediaItem = item.also { synchronized(itemCache) { itemCache[item.ratingKey] = item } }

    override suspend fun getIdentity(): Result<PlexServerIdentity> = Result.success(PlexServerIdentity("mymedia", null, true))

    // ---- sections -----------------------------------------------------------------------------

    /** Sections without touching the database file when no library was ever set up. */
    fun hasLibraries(): Boolean = db.exists() && (sectionsCache?.isNotEmpty() ?: true)

    override suspend fun getLibrarySections(): Result<List<LibrarySection>> = suspendResult {
        libraries.libraries().map { LibrarySection(MyMediaKeys.section(it.id), it.name, it.type.sectionType, null, null) }
            .also { sectionsCache = it }
    }

    override fun cachedLibrarySection(sectionKey: String): LibrarySection? = sectionsCache?.firstOrNull { it.key == sectionKey }

    private fun libraryOf(sectionKey: String): Long = MyMediaKeys.require(sectionKey, MyMediaKeys.Kind.SECTION).id

    private fun libraryType(database: SQLiteDatabase, libraryId: Long): LibraryType =
        LibraryType.of(database.first("SELECT type FROM library WHERE id=?", args(libraryId)) { it.getString(0) })

    override suspend fun getSectionItems(sectionKey: String, onPage: suspend (List<MediaItem>) -> Unit): Result<List<MediaItem>> = suspendResult {
        val libraryId = libraryOf(sectionKey)
        val revision = db.revision.value
        val items = db.read { database ->
            when (libraryType(database, libraryId)) {
                LibraryType.MOVIES -> movies(database, "m.library_id=? AND m.match_state IN ${visibleStates()}", args(libraryId), "COALESCE(m.sort_title, m.title) COLLATE NOCASE")
                LibraryType.SHOWS -> shows(database, "s.library_id=? AND s.match_state IN ${visibleStates()}", args(libraryId), "COALESCE(s.sort_title, s.title) COLLATE NOCASE")
                LibraryType.MUSIC -> artists(database, "a.library_id=?", args(libraryId))
            }
        }
        items.chunked(PAGE).forEach { onPage(it) }
        synchronized(sectionItemsCache) { sectionItemsCache[sectionKey] = revision to items }
        items
    }

    override suspend fun getSectionPreview(sectionKey: String, sort: String, limit: Int): Result<List<MediaItem>> = suspendResult {
        val libraryId = libraryOf(sectionKey)
        db.read { database ->
            when (libraryType(database, libraryId)) {
                LibraryType.MOVIES -> {
                    val order = when (sort.substringBefore(':')) {
                        "addedAt" -> "m.added_at DESC"
                        "originallyAvailableAt" -> "COALESCE(m.premiered, m.year) DESC"
                        "lastViewedAt" -> "(SELECT last_played FROM play_state p WHERE p.owner_type='movie' AND p.owner_id=m.id) DESC"
                        "rating" -> "m.rating DESC"
                        else -> "COALESCE(m.sort_title, m.title) COLLATE NOCASE"
                    }
                    movies(database, "m.library_id=? AND m.match_state IN ${visibleStates()}", args(libraryId), order, limit)
                }
                LibraryType.SHOWS -> {
                    val order = when (sort.substringBefore(':')) {
                        "addedAt" -> "(SELECT MAX(added_at) FROM episode e WHERE e.show_id=s.id) DESC"
                        "originallyAvailableAt" -> "(SELECT MAX(aired) FROM episode e WHERE e.show_id=s.id) DESC"
                        "rating" -> "s.rating DESC"
                        else -> "COALESCE(s.sort_title, s.title) COLLATE NOCASE"
                    }
                    shows(database, "s.library_id=? AND s.match_state IN ${visibleStates()}", args(libraryId), order, limit)
                }
                LibraryType.MUSIC -> albums(database, "al.library_id=?", args(libraryId), "al.added_at DESC", limit)
            }
        }
    }

    override suspend fun getRecentEpisodes(sectionKey: String, limit: Int): Result<List<MediaItem>> = suspendResult {
        val libraryId = libraryOf(sectionKey)
        db.read { database ->
            episodes(database, "s.library_id=? AND s.match_state IN ${visibleStates()} AND f.state='present'", args(libraryId), "e.added_at DESC, e.id DESC", limit)
        }
    }

    override suspend fun getRecommendation(sectionKey: String, recommendation: LibraryRecommendation, limit: Int): Result<List<MediaItem>> = suspendResult {
        val libraryId = libraryOf(sectionKey)
        db.read { database ->
            val type = libraryType(database, libraryId)
            if (type == LibraryType.MUSIC) return@read emptyList()
            val (alias, owner) = if (type == LibraryType.MOVIES) "m" to "movie" else "s" to "show"
            val base = "$alias.library_id=? AND $alias.match_state IN ${visibleStates()}"
            when (recommendation) {
                LibraryRecommendation.RecentlyWatched -> if (type == LibraryType.MOVIES)
                    movies(database, "$base AND EXISTS(SELECT 1 FROM play_state p WHERE p.owner_type='movie' AND p.owner_id=m.id AND p.play_count>0)",
                        args(libraryId), "(SELECT last_played FROM play_state p WHERE p.owner_type='movie' AND p.owner_id=m.id) DESC", limit)
                    else shows(database, "$base AND EXISTS(SELECT 1 FROM episode e JOIN play_state p ON p.owner_type='episode' AND p.owner_id=e.id WHERE e.show_id=s.id AND p.play_count>0)",
                        args(libraryId), "(SELECT MAX(p.last_played) FROM episode e JOIN play_state p ON p.owner_type='episode' AND p.owner_id=e.id WHERE e.show_id=s.id) DESC", limit)
                LibraryRecommendation.TopUnwatched -> {
                    val unwatched = if (type == LibraryType.MOVIES) "NOT EXISTS(SELECT 1 FROM play_state p WHERE p.owner_type='movie' AND p.owner_id=m.id AND p.play_count>0)"
                        else "EXISTS(SELECT 1 FROM episode e WHERE e.show_id=s.id AND NOT EXISTS(SELECT 1 FROM play_state p WHERE p.owner_type='episode' AND p.owner_id=e.id AND p.play_count>0))"
                    if (type == LibraryType.MOVIES) movies(database, "$base AND $unwatched AND m.rating IS NOT NULL", args(libraryId), "m.rating DESC", limit)
                    else shows(database, "$base AND $unwatched AND s.rating IS NOT NULL", args(libraryId), "s.rating DESC", limit)
                }
                is LibraryRecommendation.TopGenre -> {
                    val genre = "EXISTS(SELECT 1 FROM genre_link l JOIN genre g ON g.id=l.genre_id WHERE l.owner_type='$owner' AND l.owner_id=$alias.id AND g.name=?)"
                    if (type == LibraryType.MOVIES) movies(database, "$base AND $genre", args(libraryId, recommendation.genre), "m.rating DESC, m.added_at DESC", limit)
                    else shows(database, "$base AND $genre", args(libraryId, recommendation.genre), "s.rating DESC, s.added_at DESC", limit)
                }
            }
        }
    }

    override suspend fun getGenres(sectionKey: String): Result<List<String>> = suspendResult {
        val libraryId = libraryOf(sectionKey)
        db.read { database ->
            val type = libraryType(database, libraryId)
            val owner = if (type == LibraryType.SHOWS) "show" else "movie"
            database.list("""SELECT g.name, COUNT(*) n FROM genre_link l JOIN genre g ON g.id=l.genre_id JOIN $owner o ON o.id=l.owner_id
                WHERE l.owner_type=? AND o.library_id=? GROUP BY g.id ORDER BY n DESC, g.name""", args(owner, libraryId)) { it.getString(0) }
        }
    }

    // ---- lists --------------------------------------------------------------------------------

    private fun movies(database: SQLiteDatabase, where: String, a: Array<String>, order: String, limit: Int = Int.MAX_VALUE): List<MediaItem> {
        // The film series rides along, so Home's collection rows work as for the servers.
        val rows = database.list("""SELECT m.*, (SELECT title FROM movie_set ms WHERE ms.id=m.set_id) AS set_title FROM movie m
            WHERE $where ORDER BY $order LIMIT $limit""", a) { c -> c.lng("id")!! to snapshot(c) }
        val ids = rows.map { it.first }
        val art = MyMediaRows.art(database, MyMediaDatabase.MOVIE, ids)
        val play = MyMediaRows.play(database, MyMediaDatabase.MOVIE, ids)
        val locks = locks(database, MyMediaDatabase.MOVIE, ids)
        indexFiles(database, "SELECT mf.movie_id, f.source_id, f.path FROM movie_file mf JOIN media_file f ON f.id=mf.file_id WHERE mf.role<>'extra' AND mf.movie_id IN", ids) { MyMediaKeys.movie(it) }
        // Genres and the files' picture facts make the library filters (genre, 4K/HD/SD, HDR) and the
        // cards' quality marks work as for the servers; streams are registered only on the details.
        val genres = MyMediaRows.genres(database, MyMediaDatabase.MOVIE, ids)
        val versions = listVersions(database, ids)
        return rows.map { (id, row) -> row.use {
            MyMediaItemFactory.movie(it, art[id], play[id], artwork, locks[id].orEmpty())
                .copy(genres = genres[id].orEmpty(), mediaVersions = versions[id].orEmpty())
        } }
    }

    private fun shows(database: SQLiteDatabase, where: String, a: Array<String>, order: String, limit: Int = Int.MAX_VALUE): List<MediaItem> {
        val rows = database.list("""SELECT s.*,
            (SELECT COUNT(*) FROM episode e WHERE e.show_id=s.id AND e.file_id IS NOT NULL AND e.season_no>0) leaves,
            (SELECT COUNT(*) FROM episode e JOIN play_state p ON p.owner_type='episode' AND p.owner_id=e.id
                WHERE e.show_id=s.id AND e.file_id IS NOT NULL AND e.season_no>0 AND p.play_count>0) watched
            FROM show s WHERE $where ORDER BY $order LIMIT $limit""", a) { c -> c.lng("id")!! to snapshot(c) }
        val ids = rows.map { it.first }
        val art = MyMediaRows.art(database, MyMediaDatabase.SHOW, ids)
        val locks = locks(database, MyMediaDatabase.SHOW, ids)
        val genres = MyMediaRows.genres(database, MyMediaDatabase.SHOW, ids)
        return rows.map { (id, row) -> row.use {
            MyMediaItemFactory.show(it, art[id], it.int("leaves") ?: 0, it.int("watched") ?: 0, artwork, locks[id].orEmpty())
                .copy(genres = genres[id].orEmpty())
        } }
    }

    /** Picture facts of each movie's files (no stream URLs) for list items. */
    private fun listVersions(database: SQLiteDatabase, ids: List<Long>): Map<Long, List<MediaVersion>> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, MutableList<MediaVersion>>()
        ids.chunked(500).forEach { chunk ->
            database.list("""SELECT mf.movie_id, f.name, f.stream_json FROM movie_file mf JOIN media_file f ON f.id=mf.file_id
                WHERE mf.role<>'extra' AND mf.movie_id IN (${chunk.joinToString(",")}) ORDER BY mf.movie_id, mf.part""") { c ->
                Triple(c.getLong(0), c.getString(1), c.str("stream_json"))
            }.forEach { (id, name, json) ->
                val facts = scanner.decodeFacts(json).streams ?: return@forEach
                out.getOrPut(id) { mutableListOf() } += MediaVersion(streamUrl = null, resolution = resolutionLabel(facts.height),
                    videoCodec = facts.videoCodec, audioCodec = facts.audioCodec, container = FilePaths.extension(name),
                    width = facts.width, height = facts.height, videoDynamicRange = facts.hdr, fileName = name)
            }
        }
        return out
    }

    private fun resolutionLabel(height: Int?): String? = height?.let { h -> when { h >= 2000 -> "4k"; h >= 1000 -> "1080"; h >= 700 -> "720"; h >= 560 -> "576"; else -> "sd" } }

    private fun episodes(database: SQLiteDatabase, where: String, a: Array<String>, order: String, limit: Int = Int.MAX_VALUE): List<MediaItem> {
        val rows = database.list("""SELECT e.*, s.title show_title, s.id sid, se.title season_title, se.id season_row,
            f.source_id, f.path, f.state file_state FROM episode e JOIN show s ON s.id=e.show_id JOIN season se ON se.id=e.season_id
            LEFT JOIN media_file f ON f.id=e.file_id WHERE $where ORDER BY $order LIMIT $limit""", a) { c -> c.lng("id")!! to snapshot(c) }
        val ids = rows.map { it.first }
        val art = MyMediaRows.art(database, MyMediaDatabase.EPISODE, ids, setOf("thumb"))
        val showIds = rows.mapNotNull { it.second.lng("sid") }.distinct()
        val showArt = MyMediaRows.art(database, MyMediaDatabase.SHOW, showIds)
        val seasonArt = MyMediaRows.art(database, MyMediaDatabase.SEASON, rows.mapNotNull { it.second.lng("season_row") }.distinct(), setOf("poster"))
        val play = MyMediaRows.play(database, MyMediaDatabase.EPISODE, ids)
        val locks = locks(database, MyMediaDatabase.EPISODE, ids)
        val showLocks = locks(database, MyMediaDatabase.SHOW, showIds)
        return rows.map { (id, c) -> c.use { episodeItem(it, art[id], showArt[it.lng("sid")], seasonArt[it.lng("season_row")], play[id], locks[id].orEmpty(), showLocks[it.lng("sid")].orEmpty()) } }
    }

    private fun episodeItem(c: Row, own: Map<String, ArtRow>?, show: Map<String, ArtRow>?, season: Map<String, ArtRow>?, play: MyMediaRows.Play?,
                            locks: Map<String, String?>, showLocks: Map<String, String?>): MediaItem {
        val id = c.lng("id")!!
        val key = MyMediaKeys.episode(id)
        c.str("source_id")?.let { source -> c.str("path")?.let { MyMediaPlaybackIndex.remember(key, source, it, missing = c.str("file_state") == "missing") } }
        val seasonNo = c.int("season_no") ?: 0
        val episodeNo = c.int("episode_no") ?: 0
        val showTitle = showLocks["title"] ?: c.str("show_title")
        return MediaItem(
            ratingKey = key, title = (locks["title"] ?: c.str("title")) ?: context.getString(R.string.my_media_episode_title, episodeNo), type = "episode",
            index = episodeNo, thumbUrl = artwork.listUrl(own?.get("thumb")), artUrl = null,
            year = MyMediaDates.year(c.str("aired")), summary = locks["summary"] ?: c.str("summary"), tagline = null,
            durationMs = c.lng("runtime_s")?.times(1000)?.takeIf { it > 0 } ?: play?.durationMs?.takeIf { it > 0 },
            viewOffsetMs = play?.positionMs?.takeIf { it > 0 }, parentTitle = c.str("season_title") ?: seasonTitle(seasonNo),
            parentIndex = seasonNo, parentRatingKey = c.lng("season_row")?.let(MyMediaKeys::season),
            grandparentTitle = showTitle, grandparentRatingKey = c.lng("sid")?.let(MyMediaKeys::show), contentRating = null,
            rating = c.dbl("rating"), studio = null, viewCount = play?.playCount ?: 0, originallyAvailableAt = c.str("aired"),
            addedAt = c.lng("added_at")?.div(1000), lastViewedAt = play?.lastPlayed?.div(1000),
            parentThumbUrl = artwork.listUrl(season?.get("poster")) ?: artwork.listUrl(show?.get("poster")),
            grandparentThumbUrl = artwork.listUrl(show?.get("poster")), parentBackdropUrl = artwork.listUrl(show?.get("backdrop")),
            logoUrl = artwork.listUrl(show?.get("logo")),
        )
    }

    private fun seasons(database: SQLiteDatabase, showId: Long): List<MediaItem> {
        val show = database.first("SELECT title FROM show WHERE id=?", args(showId)) { it.getString(0) } ?: return emptyList()
        val showTitle = database.lockedValues(MyMediaDatabase.SHOW, showId)["title"] ?: show
        val showArt = MyMediaRows.art(database, MyMediaDatabase.SHOW, listOf(showId))[showId]
        val rows = database.list("""SELECT se.*,
            (SELECT COUNT(*) FROM episode e WHERE e.season_id=se.id AND e.file_id IS NOT NULL) leaves,
            (SELECT COUNT(*) FROM episode e JOIN play_state p ON p.owner_type='episode' AND p.owner_id=e.id
                WHERE e.season_id=se.id AND e.file_id IS NOT NULL AND p.play_count>0) watched
            FROM season se WHERE se.show_id=? AND EXISTS(SELECT 1 FROM episode e WHERE e.season_id=se.id)
            ORDER BY CASE WHEN se.number=0 THEN 1 ELSE 0 END, se.number""", args(showId)) { c -> c.lng("id")!! to snapshot(c) }
        val art = MyMediaRows.art(database, MyMediaDatabase.SEASON, rows.map { it.first }, setOf("poster", "backdrop"))
        return rows.map { (id, c) ->
            val number = c.int("number") ?: 0
            MediaItem(
                ratingKey = MyMediaKeys.season(id), title = c.str("title") ?: seasonTitle(number), type = "season", index = number,
                thumbUrl = artwork.listUrl(art[id]?.get("poster")), artUrl = artwork.listUrl(showArt?.get("backdrop")),
                year = null, summary = c.str("summary"), tagline = null, durationMs = null, viewOffsetMs = null,
                parentTitle = showTitle, parentRatingKey = MyMediaKeys.show(showId), grandparentTitle = null, grandparentRatingKey = null,
                contentRating = null, rating = null, studio = null, leafCount = c.int("leaves"), viewedLeafCount = c.int("watched"),
                parentThumbUrl = artwork.listUrl(showArt?.get("poster")), parentBackdropUrl = artwork.listUrl(showArt?.get("backdrop")),
                logoUrl = artwork.listUrl(showArt?.get("logo")),
            )
        }
    }

    private fun artists(database: SQLiteDatabase, where: String, a: Array<String>): List<MediaItem> {
        val rows = database.list("""SELECT a.*, (SELECT COUNT(*) FROM album al WHERE al.artist_id=a.id) albums FROM artist a WHERE $where
            ORDER BY COALESCE(a.sort_name, a.name) COLLATE NOCASE""", a) { c -> c.lng("id")!! to snapshot(c) }
        val ids = rows.map { it.first }
        val art = MyMediaRows.art(database, MyMediaDatabase.ARTIST, ids)
        // An artist without a picture shows the cover of an album.
        val covers = database.list("""SELECT al.artist_id, a.ref_type, a.ref, a.origin FROM album al JOIN artwork a ON a.owner_type='album' AND a.owner_id=al.id AND a.kind='poster'
            WHERE al.artist_id IN (${ids.joinToString(",").ifEmpty { "0" }}) GROUP BY al.artist_id""") {
            it.getLong(0) to ArtRow(MyMediaDatabase.ALBUM, 0, "poster", it.getString(1), it.getString(2), it.str("origin"))
        }.toMap()
        return rows.map { (id, c) ->
            MediaItem(ratingKey = MyMediaKeys.artist(id), title = c.str("name").orEmpty(), type = "artist", index = null,
                thumbUrl = artwork.listUrl(art[id]?.get("poster")) ?: artwork.listUrl(covers[id]), artUrl = artwork.listUrl(art[id]?.get("backdrop")),
                year = null, summary = c.str("summary"), tagline = null, durationMs = null, viewOffsetMs = null, parentTitle = null,
                parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null, contentRating = null, rating = null,
                studio = null, leafCount = c.int("albums"))
        }
    }

    private fun albums(database: SQLiteDatabase, where: String, a: Array<String>, order: String, limit: Int = Int.MAX_VALUE): List<MediaItem> {
        val rows = database.list("""SELECT al.*, ar.name artist_name, (SELECT COUNT(*) FROM track t WHERE t.album_id=al.id) tracks
            FROM album al JOIN artist ar ON ar.id=al.artist_id WHERE $where ORDER BY $order LIMIT $limit""", a) { c -> c.lng("id")!! to snapshot(c) }
        val art = MyMediaRows.art(database, MyMediaDatabase.ALBUM, rows.map { it.first })
        return rows.map { (id, c) ->
            MediaItem(ratingKey = MyMediaKeys.album(id), title = c.str("title").orEmpty(), type = "album", index = null,
                thumbUrl = artwork.listUrl(art[id]?.get("poster")), artUrl = artwork.listUrl(art[id]?.get("backdrop")),
                year = c.int("year"), summary = null, tagline = null, durationMs = null, viewOffsetMs = null,
                parentTitle = c.str("artist_name"), parentRatingKey = c.lng("artist_id")?.let(MyMediaKeys::artist),
                grandparentTitle = null, grandparentRatingKey = null, contentRating = null, rating = null, studio = null,
                leafCount = c.int("tracks"), addedAt = c.lng("added_at")?.div(1000))
        }
    }

    private fun tracks(database: SQLiteDatabase, albumId: Long): List<MediaItem> {
        val album = database.first("""SELECT al.title, al.year, ar.name, ar.id FROM album al JOIN artist ar ON ar.id=al.artist_id WHERE al.id=?""", args(albumId)) {
            listOf(it.getString(0), it.str("year"), it.getString(2), it.getString(3))
        } ?: return emptyList()
        val cover = artwork.listUrl(MyMediaRows.art(database, MyMediaDatabase.ALBUM, listOf(albumId))[albumId]?.get("poster"))
        val rows = database.list("""SELECT t.*, f.source_id, f.path, f.state file_state FROM track t LEFT JOIN media_file f ON f.id=t.file_id
            WHERE t.album_id=? ORDER BY COALESCE(t.disc_no, 1), COALESCE(t.track_no, 9999), t.title""", args(albumId)) { snapshot(it) }
        return rows.map { c ->
            val key = MyMediaKeys.track(c.lng("id")!!)
            c.str("source_id")?.let { source -> c.str("path")?.let { MyMediaPlaybackIndex.remember(key, source, it, missing = c.str("file_state") == "missing") } }
            MediaItem(ratingKey = key, title = c.str("title").orEmpty(), type = "track", index = c.int("track_no"),
                thumbUrl = cover, artUrl = cover, year = album[1]?.toIntOrNull(), summary = null, tagline = null,
                durationMs = c.lng("duration_ms"), viewOffsetMs = null, parentTitle = album[0], parentIndex = c.int("disc_no"),
                parentRatingKey = MyMediaKeys.album(albumId), grandparentTitle = c.str("artist") ?: album[2],
                grandparentRatingKey = album[3]?.toLongOrNull()?.let(MyMediaKeys::artist), contentRating = null, rating = null, studio = null,
                parentThumbUrl = cover)
        }
    }

    private fun locks(database: SQLiteDatabase, ownerType: String, ids: List<Long>): Map<Long, Map<String, String?>> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, MutableMap<String, String?>>()
        ids.chunked(500).forEach { chunk ->
            database.list("SELECT owner_id, field, user_value FROM field_lock WHERE owner_type=? AND owner_id IN (${chunk.joinToString(",")})", args(ownerType)) {
                Triple(it.getLong(0), it.getString(1), it.str("user_value"))
            }.forEach { (id, field, value) -> out.getOrPut(id) { HashMap() }[field] = value }
        }
        return out
    }

    private inline fun indexFiles(database: SQLiteDatabase, sql: String, ids: List<Long>, key: (Long) -> String) {
        ids.chunked(500).forEach { chunk ->
            database.list("$sql (${chunk.joinToString(",")})") { Triple(it.getLong(0), it.getString(1), it.getString(2)) }
                .forEach { (id, source, path) -> if (MyMediaPlaybackIndex.target(key(id)) == null) MyMediaPlaybackIndex.remember(key(id), source, path) }
        }
    }

    private fun seasonTitle(number: Int): String =
        if (number == 0) context.getString(R.string.my_media_specials) else context.getString(R.string.my_media_season_title, number)

    // ---- On Deck ------------------------------------------------------------------------------

    override suspend fun getOnDeck(): Result<List<MediaItem>> = getOnDeckForSections(null)

    /** Apply visibility before the per-kind limits. A hidden show must not seed Next Up either. */
    internal suspend fun getOnDeckForSections(sectionKeys: List<String>?): Result<List<MediaItem>> = suspendResult {
        if (sectionKeys?.isEmpty() == true || !db.exists()) return@suspendResult emptyList()
        val ids = sectionKeys?.map(::libraryOf)?.distinct()?.joinToString(",")
        fun scope(alias: String) = if (ids == null) "" else " AND $alias.library_id IN ($ids)"
        db.read { database ->
            val visible = visibleStates()
            val movies = movies(database, """m.match_state IN $visible${scope("m")} AND EXISTS(SELECT 1 FROM play_state p
                WHERE p.owner_type='movie' AND p.owner_id=m.id AND (p.position_ms>0 OR p.part>1))""", emptyArray(),
                "(SELECT last_played FROM play_state p WHERE p.owner_type='movie' AND p.owner_id=m.id) DESC", ON_DECK)
            val inProgress = episodes(database, """s.match_state IN $visible${scope("s")} AND EXISTS(SELECT 1 FROM play_state p
                WHERE p.owner_type='episode' AND p.owner_id=e.id AND p.position_ms>0)""", emptyArray(),
                "(SELECT last_played FROM play_state p WHERE p.owner_type='episode' AND p.owner_id=e.id) DESC", ON_DECK)
            val busyShows = inProgress.mapNotNull { it.grandparentRatingKey }.toSet()
            // The next episode after the last one watched to the end, for shows watched lately.
            val recentShows = database.list("""SELECT e.show_id, MAX(p.last_played) lp FROM episode e JOIN play_state p ON p.owner_type='episode' AND p.owner_id=e.id
                JOIN show s ON s.id=e.show_id WHERE p.play_count>0 AND s.match_state IN $visible${scope("s")} AND p.last_played>?
                GROUP BY e.show_id ORDER BY lp DESC LIMIT $ON_DECK""", args(System.currentTimeMillis() - NEXT_UP_WINDOW_MS)) { it.getLong(0) to it.getLong(1) }
            val next = recentShows.filter { MyMediaKeys.show(it.first) !in busyShows }.mapNotNull { (showId, lastPlayed) ->
                val last = database.first("""SELECT e.season_no, e.episode_no FROM episode e JOIN play_state p ON p.owner_type='episode' AND p.owner_id=e.id
                    WHERE e.show_id=? AND p.play_count>0 ORDER BY p.last_played DESC LIMIT 1""", args(showId)) { it.getInt(0) to it.getInt(1) }
                    ?: return@mapNotNull null
                episodes(database, """e.show_id=? AND e.file_id IS NOT NULL AND e.season_no>0 AND (e.season_no>? OR (e.season_no=? AND e.episode_no>?))
                    AND NOT EXISTS(SELECT 1 FROM play_state p WHERE p.owner_type='episode' AND p.owner_id=e.id AND p.play_count>0)""",
                    args(showId, last.first, last.first, last.second), "e.season_no, e.episode_no", 1).firstOrNull()
                    ?.copy(lastViewedAt = lastPlayed / 1000)
            }
            (movies + inProgress + next).sortedByDescending { it.lastViewedAt ?: 0L }.take(ON_DECK)
        }
    }

    // ---- children and details -----------------------------------------------------------------

    override suspend fun getChildren(ratingKey: String): Result<List<MediaItem>> = suspendResult {
        val parsed = MyMediaKeys.parse(ratingKey) ?: return@suspendResult emptyList()
        db.read { database ->
            when (parsed.kind) {
                MyMediaKeys.Kind.SHOW -> seasons(database, parsed.id)
                MyMediaKeys.Kind.SEASON -> episodes(database, "e.season_id=?", args(parsed.id), "e.episode_no, e.id")
                MyMediaKeys.Kind.SET -> movies(database, "m.set_id=? AND m.match_state IN ${visibleStates()}", args(parsed.id), "COALESCE(m.premiered, m.year), m.title")
                MyMediaKeys.Kind.ARTIST -> albums(database, "al.artist_id=?", args(parsed.id), "al.year, al.title")
                MyMediaKeys.Kind.ALBUM -> tracks(database, parsed.id)
                MyMediaKeys.Kind.SECTION -> emptyList()
                else -> emptyList()
            }
        }
    }

    override fun cachedChildren(ratingKey: String): List<MediaItem>? = null

    override suspend fun getMetadataFast(ratingKey: String): Result<MediaItem?> = suspendResult { detail(ratingKey, streams = false) }

    override suspend fun getMetadata(ratingKey: String): Result<MediaItem?> = suspendResult { detail(ratingKey, streams = true) }

    private suspend fun detail(ratingKey: String, streams: Boolean): MediaItem? {
        val parsed = MyMediaKeys.parse(ratingKey) ?: return null
        val item = when (parsed.kind) {
            MyMediaKeys.Kind.MOVIE -> movieDetail(parsed.id, streams)
            MyMediaKeys.Kind.EPISODE -> episodeDetail(parsed.id, streams)
            MyMediaKeys.Kind.SHOW -> showDetail(parsed.id)
            MyMediaKeys.Kind.SEASON -> db.read { database ->
                val showId = database.longValue("SELECT show_id FROM season WHERE id=?", args(parsed.id)) ?: return@read null
                seasons(database, showId).firstOrNull { it.ratingKey == ratingKey }
            }
            MyMediaKeys.Kind.SET -> setDetail(parsed.id)
            MyMediaKeys.Kind.ARTIST -> db.read { database -> artists(database, "a.id=?", args(parsed.id)).firstOrNull() }
            MyMediaKeys.Kind.ALBUM -> db.read { database -> albums(database, "al.id=?", args(parsed.id), "al.id").firstOrNull() }
            MyMediaKeys.Kind.TRACK -> trackDetail(parsed.id, streams)
            else -> null
        }
        return item?.let(::remember)
    }

    /** Registered stream URL → part number of a stacked movie, for [updateProgress]. */
    private val streamParts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private data class FileRow(val id: Long, val sourceId: String, val path: String, val name: String, val state: String, val role: String, val part: Int, val facts: String?)

    private suspend fun movieDetail(id: Long, streams: Boolean): MediaItem? {
        data class Loaded(val item: MediaItem, val files: List<FileRow>, val backdrop: ArtRow?, val logo: ArtRow?, val play: MyMediaRows.Play?)
        val loaded = db.read { database ->
            val base = movies(database, "m.id=?", args(id), "m.id").firstOrNull() ?: return@read null
            val ids = MyMediaWriter.externalIds(database, MyMediaDatabase.MOVIE, id)
            val set = database.first("SELECT s.id, s.title FROM movie m JOIN movie_set s ON s.id=m.set_id WHERE m.id=?", args(id)) { it.getLong(0) to it.getString(1) }
            val files = database.list("""SELECT f.id, f.source_id, f.path, f.name, f.state, mf.role, mf.part, f.stream_json FROM movie_file mf
                JOIN media_file f ON f.id=mf.file_id WHERE mf.movie_id=? AND mf.role<>'extra'
                ORDER BY CASE mf.role WHEN 'default' THEN 0 WHEN 'part' THEN 0 ELSE 1 END, mf.part, f.id""", args(id)) {
                FileRow(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getInt(6), it.str("stream_json"))
            }
            val art = MyMediaRows.art(database, MyMediaDatabase.MOVIE, listOf(id))[id]
            val item = base.copy(
                genres = MyMediaRows.genres(database, MyMediaDatabase.MOVIE, id),
                directors = MyMediaRows.credits(database, MyMediaDatabase.MOVIE, id, "director").map { it.second },
                writers = MyMediaRows.credits(database, MyMediaDatabase.MOVIE, id, "writer").map { it.second },
                cast = MyMediaItemFactory.castMembers(MyMediaRows.credits(database, MyMediaDatabase.MOVIE, id, "actor")),
                collections = MyMediaItemFactory.setTag(set?.first, set?.second),
                guid = MyMediaRows.guids(ids).firstOrNull(), guids = MyMediaRows.guids(ids),
            )
            Loaded(item, files, art?.get("backdrop"), art?.get("logo"), MyMediaRows.play(database, MyMediaDatabase.MOVIE, listOf(id))[id])
        }?.let { it.copy(files = revive(it.files)) } ?: return null
        // Keep indices stable when progress changes between the detail and player requests.
        val ordered = loaded.files.sortedBy { if (it.role != "part" && it.state != "present") 1 else 0 }
        val current = loaded.play?.part ?: 1
        val primary = ordered.firstOrNull { it.role == "part" && it.part == current } ?: ordered.firstOrNull()
        val source = primary?.sourceId
        primary?.let { MyMediaPlaybackIndex.remember(loaded.item.ratingKey, it.sourceId, it.path, missing = it.state != "present") }
        // With several files, the initial item can point at a different NAS from the
        // selected version or next part. The player checks that file after selection.
        if (streams && ordered.size == 1) prepareMain(primary)
        return loaded.item.copy(
            artUrl = loaded.item.artUrl ?: artwork.detailUrl(loaded.backdrop, source),
            logoUrl = loaded.item.logoUrl ?: artwork.detailUrl(loaded.logo, source),
            mediaVersions = ordered.mapIndexed { index, file ->
                version(loaded.item.ratingKey, index, file, streams).copy(
                    stackPart = file.part.takeIf { file.role == "part" },
                    resumePart = file.role == "part" && file.part == current,
                )
            },
        )
    }

    private suspend fun episodeDetail(id: Long, streams: Boolean): MediaItem? {
        val loaded = db.read { database ->
            val item = episodes(database, "e.id=?", args(id), "e.id").firstOrNull() ?: return@read null
            val file = database.first("""SELECT f.id, f.source_id, f.path, f.name, f.state, f.stream_json FROM episode e JOIN media_file f ON f.id=e.file_id WHERE e.id=?""", args(id)) {
                FileRow(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), "default", 1, it.str("stream_json"))
            }
            val showId = database.longValue("SELECT show_id FROM episode WHERE id=?", args(id))
            val showIds = showId?.let { MyMediaWriter.externalIds(database, MyMediaDatabase.SHOW, it) }.orEmpty()
            val cast = MyMediaRows.credits(database, MyMediaDatabase.EPISODE, id, "actor").ifEmpty {
                showId?.let { MyMediaRows.credits(database, MyMediaDatabase.SHOW, it, "actor") }.orEmpty()
            }
            Triple(item.copy(cast = MyMediaItemFactory.castMembers(cast), guids = MyMediaRows.guids(showIds),
                directors = MyMediaRows.credits(database, MyMediaDatabase.EPISODE, id, "director").map { it.second },
                writers = MyMediaRows.credits(database, MyMediaDatabase.EPISODE, id, "writer").map { it.second }), file,
                showId?.let { MyMediaRows.art(database, MyMediaDatabase.SHOW, listOf(it))[it]?.get("backdrop") })
        } ?: return null
        val (item, stored, backdrop) = loaded
        val file = revive(listOfNotNull(stored)).firstOrNull()
        file?.let { MyMediaPlaybackIndex.remember(item.ratingKey, it.sourceId, it.path, missing = it.state != "present") }
        if (streams) prepareMain(file)
        return item.copy(
            parentBackdropUrl = item.parentBackdropUrl ?: artwork.detailUrl(backdrop, file?.sourceId),
            mediaVersions = listOfNotNull(file).mapIndexed { index, row -> version(item.ratingKey, index, row, streams) },
        )
    }

    private suspend fun showDetail(id: Long): MediaItem? {
        val loaded = db.read { database ->
            val item = shows(database, "s.id=?", args(id), "s.id").firstOrNull() ?: return@read null
            val ids = MyMediaWriter.externalIds(database, MyMediaDatabase.SHOW, id)
            val art = MyMediaRows.art(database, MyMediaDatabase.SHOW, listOf(id))[id]
            val source = database.first("SELECT source_id FROM show_folder WHERE show_id=? LIMIT 1", args(id)) { it.getString(0) }
            Triple(item.copy(
                genres = MyMediaRows.genres(database, MyMediaDatabase.SHOW, id),
                cast = MyMediaItemFactory.castMembers(MyMediaRows.credits(database, MyMediaDatabase.SHOW, id, "actor")),
                guid = MyMediaRows.guids(ids).firstOrNull(), guids = MyMediaRows.guids(ids),
            ), art, source)
        } ?: return null
        val (item, art, source) = loaded
        return item.copy(
            artUrl = item.artUrl ?: artwork.detailUrl(art?.get("backdrop"), source),
            thumbUrl = item.thumbUrl ?: artwork.detailUrl(art?.get("poster"), source),
            logoUrl = item.logoUrl ?: artwork.detailUrl(art?.get("logo"), source),
        )
    }

    private suspend fun setDetail(id: Long): MediaItem? = db.read { database ->
        val row = database.first("SELECT title, summary FROM movie_set WHERE id=?", args(id)) { it.getString(0) to it.str("summary") } ?: return@read null
        val children = movies(database, "m.set_id=? AND m.match_state IN ${visibleStates()}", args(id), "COALESCE(m.premiered, m.year)")
        val art = MyMediaRows.art(database, MyMediaDatabase.SET, listOf(id))[id]
        MediaItem(ratingKey = MyMediaKeys.set(id), title = row.first, type = "collection", index = null,
            thumbUrl = artwork.listUrl(art?.get("poster")) ?: children.firstOrNull()?.thumbUrl,
            artUrl = artwork.listUrl(art?.get("backdrop")) ?: children.firstOrNull { it.artUrl != null }?.artUrl,
            year = null, summary = row.second, tagline = null, durationMs = null, viewOffsetMs = null, parentTitle = null,
            parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null, contentRating = null, rating = null,
            studio = null, leafCount = children.size, viewedLeafCount = children.count { (it.viewCount ?: 0) > 0 })
    }

    private suspend fun trackDetail(id: Long, streams: Boolean): MediaItem? {
        val loaded = db.read { database ->
            val albumId = database.longValue("SELECT album_id FROM track WHERE id=?", args(id)) ?: return@read null
            val item = tracks(database, albumId).firstOrNull { it.ratingKey == MyMediaKeys.track(id) } ?: return@read null
            val file = database.first("SELECT f.id, f.source_id, f.path, f.name, f.state, f.stream_json FROM track t JOIN media_file f ON f.id=t.file_id WHERE t.id=?", args(id)) {
                FileRow(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), "default", 1, it.str("stream_json"))
            }
            item to file
        } ?: return null
        val file = revive(listOfNotNull(loaded.second)).firstOrNull()
        file?.let { MyMediaPlaybackIndex.remember(loaded.first.ratingKey, it.sourceId, it.path, missing = it.state != "present") }
        if (streams) prepareMain(file)
        return loaded.first.copy(mediaVersions = listOfNotNull(file).mapIndexed { index, row -> version(loaded.first.ratingKey, index, row, streams) })
    }

    /**
     * The detail page shows "source offline" for files the last scan missed. When the full details
     * load (and on "try again"), a quick look at the first file brings it back if it is there again,
     * without waiting for the next scan.
     */
    private suspend fun revive(rows: List<FileRow>): List<FileRow> {
        if (rows.isEmpty() || rows.any { it.state == "present" }) return rows
        val first = rows.first()
        val source = files.sources().firstOrNull { it.id == first.sourceId } ?: return rows
        val found = try {
            kotlinx.coroutines.withTimeoutOrNull(REVIVE_TIMEOUT_MS) {
                kotlinx.coroutines.withContext(PlaybackAccessProbe) { access.stat(source, first.path) }
            } != null
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
        if (!found) return rows
        db.write { database ->
            database.update("media_file", values("state" to "present", "missing_since" to null), "id=?", args(first.id))
        }
        return rows.map { if (it.id == first.id) it.copy(state = "present") else it }
    }

    /**
     * Before playback: the source's automatic wake and a look at the file, as Files does; an
     * unreachable source fails here so the player offers its usual "server not reachable" help.
     */
    private suspend fun prepareMain(file: FileRow?) {
        file ?: return
        val source = files.sources().firstOrNull { it.id == file.sourceId } ?: throw java.io.FileNotFoundException("Source removed")
        if (source.kind == FileKinds.LOCAL && file.state == "present") return
        access.stat(source, file.path)
    }

    override suspend fun checkPlaybackVersion(ratingKey: String, sourceId: String?): Result<Unit> = suspendResult {
        val key = MyMediaKeys.parse(ratingKey) ?: return@suspendResult
        if (key.kind != MyMediaKeys.Kind.MOVIE) return@suspendResult
        val fileId = sourceId?.takeIf { it.startsWith("mymedia-file-") }?.removePrefix("mymedia-file-")?.toLongOrNull()
            ?: throw java.io.FileNotFoundException("Invalid movie version")
        val file = db.read { database ->
            database.first("""SELECT f.id, f.source_id, f.path, f.name, f.state, mf.role, mf.part, f.stream_json
                FROM movie_file mf JOIN media_file f ON f.id=mf.file_id
                WHERE mf.movie_id=? AND f.id=? AND mf.role<>'extra'""", args(key.id, fileId)) {
                FileRow(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4),
                    it.getString(5), it.getInt(6), it.str("stream_json"))
            }
        } ?: throw java.io.FileNotFoundException("Movie version removed")
        MyMediaPlaybackIndex.remember(ratingKey, file.sourceId, file.path, missing = file.state != "present")
        prepareMain(file)
    }

    private fun version(ratingKey: String, index: Int, file: FileRow, streams: Boolean): MediaVersion {
        val facts = scanner.decodeFacts(file.facts)
        val streamFacts = facts.streams
        val source = files.sources().firstOrNull { it.id == file.sourceId }
        val url = if (streams && source != null) server.register(source.id, FilePaths.mime(file.name)) { access.open(source, file.path) } else null
        if (url != null && file.role == "part") {
            if (streamParts.size > MAX_STREAM_PARTS) streamParts.clear()
            streamParts[url] = file.part
        }
        val subtitles = if (source == null) emptyList() else {
            val entries = facts.subtitles.map { path -> FileEntry(source.id, path, path.substringAfterLast('/').substringAfterLast(':'), false) }
            entries.flatMap { entry ->
                (SidecarSubtitles.match(file.name, listOf(entry)) + SidecarSubtitles.match(file.name, listOf(entry), wholeFolder = true)).take(1)
            }.distinctBy { it.path }.map { subtitle ->
                val subtitleUrl = if (streams) server.register(source.id, SUBTITLE_MIME[subtitle.codec] ?: "text/plain", "subtitle.${subtitle.codec}") {
                    SubtitleText.convertedMedia(access.open(source, subtitle.path))
                } else null
                MediaTrack(id = null, type = MediaTrackType.SUBTITLE, codec = subtitle.codec,
                    language = subtitle.languageCode?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { null } },
                    languageCode = subtitle.languageCode, title = subtitle.name, channels = null, selected = false,
                    forced = subtitle.forced, externalUrl = subtitleUrl)
            }
        }
        val resolution = resolutionLabel(streamFacts?.height)
        return MediaVersion(streamUrl = url, resolution = resolution, videoCodec = streamFacts?.videoCodec, audioCodec = streamFacts?.audioCodec,
            container = FilePaths.extension(file.name), width = streamFacts?.width, height = streamFacts?.height,
            videoDynamicRange = streamFacts?.hdr, tracks = subtitles, sourceRatingKey = ratingKey, sourceMediaIndex = index,
            sourceId = "mymedia-file-${file.id}", fileName = file.name)
    }

    // ---- related ------------------------------------------------------------------------------

    override suspend fun getSimilar(ratingKey: String): Result<List<MediaItem>> = suspendResult {
        val parsed = MyMediaKeys.parse(ratingKey) ?: return@suspendResult emptyList()
        if (parsed.kind != MyMediaKeys.Kind.MOVIE && parsed.kind != MyMediaKeys.Kind.SHOW) return@suspendResult emptyList()
        db.read { database ->
            val owner = if (parsed.kind == MyMediaKeys.Kind.MOVIE) "movie" else "show"
            val alias = if (owner == "movie") "m" else "s"
            val where = """$alias.id<>? AND $alias.library_id=(SELECT library_id FROM $owner WHERE id=?) AND $alias.match_state IN ${visibleStates()}
                AND EXISTS(SELECT 1 FROM genre_link l WHERE l.owner_type='$owner' AND l.owner_id=$alias.id
                    AND l.genre_id IN (SELECT genre_id FROM genre_link WHERE owner_type='$owner' AND owner_id=?))"""
            val order = """(SELECT COUNT(*) FROM genre_link l WHERE l.owner_type='$owner' AND l.owner_id=$alias.id
                AND l.genre_id IN (SELECT genre_id FROM genre_link WHERE owner_type='$owner' AND owner_id=${parsed.id})) DESC, $alias.rating DESC"""
            if (owner == "movie") movies(database, where, args(parsed.id, parsed.id, parsed.id), order, SIMILAR)
            else shows(database, where, args(parsed.id, parsed.id, parsed.id), order, SIMILAR)
        }
    }

    override suspend fun getEpisodeNeighbors(ratingKey: String): Result<VideoNeighbors> = suspendResult {
        val parsed = MyMediaKeys.parse(ratingKey)?.takeIf { it.kind == MyMediaKeys.Kind.EPISODE } ?: return@suspendResult VideoNeighbors()
        db.read { database ->
            val current = database.first("SELECT show_id, season_no, episode_no, COALESCE(episode_end, episode_no) FROM episode WHERE id=?", args(parsed.id)) {
                listOf(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3))
            } ?: return@read VideoNeighbors()
            val (showId, season, first, last) = current
            // A multi-episode file is one playback target. Do not cross into specials from a regular season.
            val previous = database.longValue("""SELECT e.id FROM episode e
                WHERE e.show_id=? AND e.file_id IS NOT NULL AND e.file_id<>(SELECT COALESCE(file_id, -1) FROM episode WHERE id=?)
                AND (e.season_no<? OR (e.season_no=? AND COALESCE(e.episode_end, e.episode_no)<?))
                AND (e.season_no>0 OR ?=0) ORDER BY e.season_no DESC, e.episode_no DESC, e.id DESC LIMIT 1""",
                args(showId, parsed.id, season, season, first, season))
            val next = episodes(database, """e.show_id=? AND e.file_id IS NOT NULL AND e.file_id<>(SELECT COALESCE(file_id, -1) FROM episode WHERE id=?)
                AND (e.season_no>? OR (e.season_no=? AND e.episode_no>?)) AND (e.season_no>0 OR ?=0)""",
                args(showId, parsed.id, season, season, last, season), "CASE WHEN e.season_no=0 THEN 1 ELSE 0 END, e.season_no, e.episode_no", 1).firstOrNull()
            VideoNeighbors(previous?.let(MyMediaKeys::episode), next)
        }
    }

    override suspend fun getNextUnwatchedEpisode(ratingKey: String): Result<MediaItem?> = suspendResult {
        val parsed = MyMediaKeys.parse(ratingKey) ?: return@suspendResult null
        db.read { database ->
            val showId = when (parsed.kind) {
                MyMediaKeys.Kind.SHOW -> parsed.id
                MyMediaKeys.Kind.SEASON -> database.longValue("SELECT show_id FROM season WHERE id=?", args(parsed.id))
                MyMediaKeys.Kind.EPISODE -> database.longValue("SELECT show_id FROM episode WHERE id=?", args(parsed.id))
                else -> null
            } ?: return@read null
            val unwatched = "NOT EXISTS(SELECT 1 FROM play_state p WHERE p.owner_type='episode' AND p.owner_id=e.id AND p.play_count>0)"
            // In progress first, then the first unwatched one after the last watched, then the first unwatched at all.
            episodes(database, "e.show_id=? AND e.file_id IS NOT NULL AND EXISTS(SELECT 1 FROM play_state p WHERE p.owner_type='episode' AND p.owner_id=e.id AND p.position_ms>0)",
                args(showId), "(SELECT last_played FROM play_state p WHERE p.owner_type='episode' AND p.owner_id=e.id) DESC", 1).firstOrNull()
                ?: database.first("""SELECT e.season_no, e.episode_no FROM episode e JOIN play_state p ON p.owner_type='episode' AND p.owner_id=e.id
                    WHERE e.show_id=? AND p.play_count>0 AND e.season_no>0 ORDER BY e.season_no DESC, e.episode_no DESC LIMIT 1""", args(showId)) { it.getInt(0) to it.getInt(1) }
                    ?.let { (s, n) -> episodes(database, "e.show_id=? AND e.file_id IS NOT NULL AND e.season_no>0 AND (e.season_no>? OR (e.season_no=? AND e.episode_no>?)) AND $unwatched",
                        args(showId, s, s, n), "e.season_no, e.episode_no", 1).firstOrNull() }
                ?: episodes(database, "e.show_id=? AND e.file_id IS NOT NULL AND $unwatched", args(showId),
                    "CASE WHEN e.season_no=0 THEN 1 ELSE 0 END, e.season_no, e.episode_no", 1).firstOrNull()
        }
    }

    override suspend fun getNextTrack(ratingKey: String): Result<MediaItem?> = suspendResult {
        val parsed = MyMediaKeys.parse(ratingKey)?.takeIf { it.kind == MyMediaKeys.Kind.TRACK } ?: return@suspendResult null
        db.read { database ->
            val albumId = database.longValue("SELECT album_id FROM track WHERE id=?", args(parsed.id)) ?: return@read null
            val list = tracks(database, albumId)
            val index = list.indexOfFirst { it.ratingKey == ratingKey }
            list.getOrNull(index + 1)
        }
    }

    override suspend fun search(sectionKeys: List<String>, query: String): Result<List<MediaItem>> = suspendResult {
        val needle = FileNameParser.normalize(query)
        if (needle.length < 2 || !db.exists()) return@suspendResult emptyList()
        val libraryIds = sectionKeys.mapNotNull { MyMediaKeys.parse(it)?.takeIf { p -> p.kind == MyMediaKeys.Kind.SECTION }?.id }
        db.read { database ->
            val scope = if (libraryIds.isEmpty()) "" else " AND library_id IN (${libraryIds.joinToString(",")})"
            val like = "%" + needle.replace("%", "").replace("_", "") + "%"
            movies(database, "m.search_text LIKE ? AND m.match_state IN ${visibleStates()}${scope.replace("library_id", "m.library_id")}",
                args(like), "COALESCE(m.sort_title, m.title) COLLATE NOCASE", SEARCH) +
                shows(database, "s.search_text LIKE ? AND s.match_state IN ${visibleStates()}${scope.replace("library_id", "s.library_id")}",
                    args(like), "COALESCE(s.sort_title, s.title) COLLATE NOCASE", SEARCH) +
                albums(database, "al.search_text LIKE ?${scope.replace("library_id", "al.library_id")}", args(like), "al.title", SEARCH) +
                artists(database, "a.search_text LIKE ?${scope.replace("library_id", "a.library_id")}", args(like)).take(SEARCH)
        }
    }

    override suspend fun getItemsByActor(actorId: String): Result<List<MediaItem>> = suspendResult {
        val parsed = MyMediaKeys.parse(actorId)?.takeIf { it.kind == MyMediaKeys.Kind.PERSON } ?: return@suspendResult emptyList()
        db.read { database ->
            movies(database, "m.match_state IN ${visibleStates()} AND m.id IN (SELECT owner_id FROM credit WHERE owner_type='movie' AND person_id=?)",
                args(parsed.id), "COALESCE(m.premiered, m.year) DESC") +
                shows(database, "s.match_state IN ${visibleStates()} AND (s.id IN (SELECT owner_id FROM credit WHERE owner_type='show' AND person_id=?) OR s.id IN " +
                    "(SELECT e.show_id FROM episode e JOIN credit c ON c.owner_type='episode' AND c.owner_id=e.id WHERE c.person_id=?))",
                    args(parsed.id, parsed.id), "s.year DESC")
        }
    }

    override suspend fun getItemsByCollection(collectionId: String): Result<List<MediaItem>> = getChildren(collectionId)

    // ---- local extras: trailers and theme music, found next to the files as Plex/Jellyfin/Kodi do ----

    internal data class TitleFolder(
        val sourceId: String,
        val path: String,
        val root: Boolean = false,
        // A show owns its folder. Movies may share one, even below the library root.
        val movieFiles: Map<String, String>? = null,
    ) {
        fun dedicated(listing: FileListing): Boolean {
            val files = movieFiles ?: return true
            if (root || listing.more || listing.entries.none { it.path in files }) return false
            return listing.entries.none {
                it.path !in files && MyMediaScanner.isVideo(it) && !ExtrasFilter.excluded(it.name, ExtrasFilter.Kind.MOVIE)
            }
        }
    }

    private suspend fun titleFolders(ratingKey: String): List<TitleFolder> {
        val parsed = MyMediaKeys.parse(ratingKey) ?: return emptyList()
        return db.read { database ->
            fun showFolders(showId: Long) = database.list("SELECT source_id, path FROM show_folder WHERE show_id=?", args(showId)) {
                TitleFolder(it.getString(0), it.getString(1))
            }
            when (parsed.kind) {
                MyMediaKeys.Kind.MOVIE -> database.list("""SELECT f.source_id, f.path, r.path, f.name FROM movie_file mf JOIN media_file f ON f.id=mf.file_id
                    JOIN library_root r ON r.id=f.root_id WHERE mf.movie_id=? AND mf.role<>'extra'""", args(parsed.id)) {
                    val root = it.getString(2)
                    val path = it.getString(1)
                    val parent = MyMediaScanner.parentOf(path, root)
                    TitleFolder(it.getString(0), parent, root = parent == root) to (path to it.getString(3))
                }.groupBy({ it.first }, { it.second }).map { (folder, files) -> folder.copy(movieFiles = files.toMap()) }
                MyMediaKeys.Kind.SHOW -> showFolders(parsed.id)
                MyMediaKeys.Kind.SEASON -> database.longValue("SELECT show_id FROM season WHERE id=?", args(parsed.id))?.let(::showFolders).orEmpty()
                MyMediaKeys.Kind.EPISODE -> database.longValue("SELECT show_id FROM episode WHERE id=?", args(parsed.id))?.let(::showFolders).orEmpty()
                else -> emptyList()
            }
        }
    }

    /** Lists [folder]; an unreachable source or a slow share answers with nothing rather than holding the page. */
    private suspend fun listQuietly(sourceId: String, folder: String): FileListing? {
        val source = files.sources().firstOrNull { it.id == sourceId } ?: return null
        return try {
            kotlinx.coroutines.withTimeoutOrNull(EXTRAS_TIMEOUT_MS) {
                kotlinx.coroutines.withContext(PlaybackAccessProbe) {
                    access.list(source, folder) {
                        it.directory || MyMediaScanner.isVideo(it) || it.name.equals("theme.mp3", ignoreCase = true)
                    }
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Local trailers like Plex shows them: `Title-trailer.mkv` (and `trailer.mkv`) beside the film,
     * every video in a `Trailers` folder, and trailers Kodi listed as extras. They play as files.
     */
    override suspend fun getServerTrailers(ratingKey: String): Result<List<MediaItem>> = suspendResult {
        val parsed = MyMediaKeys.parse(ratingKey) ?: return@suspendResult emptyList()
        if (parsed.kind != MyMediaKeys.Kind.MOVIE && parsed.kind != MyMediaKeys.Kind.SHOW) return@suspendResult emptyList()
        val owner = cachedMediaItem(ratingKey)
        val found = LinkedHashMap<String, FileEntry>()
        if (parsed.kind == MyMediaKeys.Kind.MOVIE) db.read { database ->
            database.list("""SELECT f.source_id, f.path, f.name FROM movie_file mf JOIN media_file f ON f.id=mf.file_id
                WHERE mf.movie_id=? AND mf.role='extra' AND (LOWER(f.name) LIKE '%trailer%' OR LOWER(COALESCE(mf.label, '')) LIKE '%trailer%')""",
                args(parsed.id)) { FileEntry(it.getString(0), it.getString(1), it.getString(2), false) }
        }.forEach { found[it.sourceId + "\u0000" + it.path] = it }
        for (folder in titleFolders(ratingKey).take(MAX_EXTRA_FOLDERS)) {
            val listing = listQuietly(folder.sourceId, folder.path) ?: continue
            val dedicated = folder.dedicated(listing)
            val names = folder.movieFiles?.values.orEmpty()
            fun add(entry: FileEntry) { found[entry.sourceId + "\u0000" + entry.path] = entry }
            listing.entries.filter { MyMediaScanner.isVideo(it) && ExtrasFilter.trailerFor(it.name, names, dedicated) }.forEach(::add)
            val dir = listing.entries.firstOrNull { it.directory && it.name.equals("trailers", ignoreCase = true) } ?: continue
            listQuietly(folder.sourceId, dir.path)?.entries?.filter {
                MyMediaScanner.isVideo(it) && (dedicated || ExtrasFilter.trailerFor(it.name, names, false))
            }?.forEach(::add)
        }
        found.values.take(MAX_TRAILERS).map { entry ->
            MediaItem(ratingKey = com.ambient.tv.data.files.FileKeys.key(entry.sourceId, entry.path),
                title = entry.name.substringBeforeLast('.').replace(Regex("[._]+"), " ").trim(), type = "clip", index = null,
                thumbUrl = owner?.artUrl ?: owner?.thumbUrl, artUrl = owner?.artUrl, year = null, summary = null, tagline = null,
                durationMs = null, viewOffsetMs = null, parentTitle = owner?.title, parentRatingKey = ratingKey,
                grandparentTitle = null, grandparentRatingKey = null, contentRating = null, rating = null, studio = null)
        }
    }

    /**
     * Theme music like Plex, Jellyfin and Kodi: `theme.mp3` in the film's or show's folder; one id per
     * title so it keeps playing between a show, its seasons and episodes. Off unless switched on.
     */
    override suspend fun getThemeMusic(ratingKey: String): Result<ThemeMusic?> = suspendResult {
        if (!settings.themeMusic) return@suspendResult null
        for (folder in titleFolders(ratingKey).take(MAX_EXTRA_FOLDERS)) {
            if (folder.root) continue
            val sourceId = folder.sourceId
            val listing = listQuietly(sourceId, folder.path) ?: continue
            if (!folder.dedicated(listing)) continue
            val theme = listing.entries.firstOrNull { !it.directory && it.name.equals("theme.mp3", ignoreCase = true) } ?: continue
            val source = files.sources().firstOrNull { it.id == sourceId } ?: continue
            val url = server.register(source.id, "audio/mpeg") { access.open(source, theme.path) }
            return@suspendResult ThemeMusic("mymedia-theme:" + com.ambient.tv.data.files.FileKeys.key(sourceId, theme.path), url)
        }
        null
    }

    // ---- progress -----------------------------------------------------------------------------

    /**
     * Playback position from the player; watched from 94 % or at the end, as for Files. [streamUrl]
     * tells which part of a stacked movie plays, so reports after 94 % of one part only move on to
     * the next part once, and the movie counts as watched only at the end of its last part.
     */
    suspend fun updateProgress(ratingKey: String, positionMs: Long, durationMs: Long, ended: Boolean, streamUrl: String? = null,
                               countPlay: Boolean = true, playingPart: Int? = null): Result<Unit> = suspendResult {
        val parsed = MyMediaKeys.parse(ratingKey) ?: return@suspendResult
        val owner = ownerOf(parsed.kind) ?: return@suspendResult
        db.write { database ->
            val now = System.currentTimeMillis()
            val current = database.first("SELECT position_ms, duration_ms, part, play_count FROM play_state WHERE owner_type=? AND owner_id=?", args(owner, parsed.id)) {
                listOf(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3))
            }
            val duration = durationMs.takeIf { it > 0 } ?: current?.get(1) ?: 0L
            val finished = ended || (duration > 0 && positionMs >= duration * WATCHED_FRACTION)
            // Part numbers need not be contiguous after cleanup. Zero means the player
            // explicitly chose a standalone version of a movie that also has a stack.
            val part = playingPart ?: streamUrl?.let(streamParts::get) ?: current?.get(2)?.toInt() ?: 1
            val following = if (finished && owner == MyMediaDatabase.MOVIE && part > 0)
                database.longValue("SELECT MIN(part) FROM movie_file WHERE movie_id=? AND role='part' AND part>?", args(parsed.id, part))?.toInt()
            else null
            val position = if (finished) 0L else positionMs.coerceAtLeast(0)
            val nextPart = if (finished) following ?: 1 else part.coerceAtLeast(1)
            val plays = (current?.get(3)?.toInt() ?: 0) + if (finished && following == null && countPlay) 1 else 0
            database.insertWithOnConflict("play_state", null, values("owner_type" to owner, "owner_id" to parsed.id, "position_ms" to position,
                "duration_ms" to duration, "part" to nextPart, "play_count" to plays, "last_played" to now), SQLiteDatabase.CONFLICT_REPLACE)
        }
        synchronized(itemCache) { itemCache.remove(ratingKey) }
    }

    override fun preparePlayback(ratingKey: String, mediaIndex: Int) = Unit

    override suspend fun reportProgress(ratingKey: String, positionMs: Long, state: String): Result<Unit> =
        updateProgress(ratingKey, positionMs, 0L, ended = false)

    override suspend fun markWatched(ratingKey: String): Result<Unit> = setWatched(ratingKey, true)

    override suspend fun markUnwatched(ratingKey: String): Result<Unit> = setWatched(ratingKey, false)

    override suspend fun removeFromContinueWatching(ratingKey: String): Result<Unit> = suspendResult {
        val parsed = MyMediaKeys.parse(ratingKey) ?: return@suspendResult
        val owner = ownerOf(parsed.kind) ?: return@suspendResult
        db.write { it.execSQL("UPDATE play_state SET position_ms=0, part=1 WHERE owner_type=? AND owner_id=?", arrayOf<Any?>(owner, parsed.id)) }
        invalidateCaches()
    }

    private suspend fun setWatched(ratingKey: String, watched: Boolean): Result<Unit> = suspendResult {
        val parsed = MyMediaKeys.parse(ratingKey) ?: return@suspendResult
        db.write { database ->
            val targets: List<Pair<String, Long>> = when (parsed.kind) {
                MyMediaKeys.Kind.MOVIE -> listOf(MyMediaDatabase.MOVIE to parsed.id)
                MyMediaKeys.Kind.EPISODE -> listOf(MyMediaDatabase.EPISODE to parsed.id)
                MyMediaKeys.Kind.TRACK -> listOf(MyMediaDatabase.TRACK to parsed.id)
                MyMediaKeys.Kind.SEASON -> database.list("SELECT id FROM episode WHERE season_id=? AND file_id IS NOT NULL", args(parsed.id)) { MyMediaDatabase.EPISODE to it.getLong(0) }
                MyMediaKeys.Kind.SHOW -> database.list("SELECT id FROM episode WHERE show_id=? AND file_id IS NOT NULL", args(parsed.id)) { MyMediaDatabase.EPISODE to it.getLong(0) }
                MyMediaKeys.Kind.SET -> database.list("SELECT id FROM movie WHERE set_id=?", args(parsed.id)) { MyMediaDatabase.MOVIE to it.getLong(0) }
                else -> emptyList()
            }
            val now = System.currentTimeMillis()
            targets.forEach { (owner, id) ->
                if (watched) {
                    val plays = database.longValue("SELECT play_count FROM play_state WHERE owner_type=? AND owner_id=?", args(owner, id)) ?: 0
                    database.insertWithOnConflict("play_state", null, values("owner_type" to owner, "owner_id" to id, "position_ms" to 0L,
                        "part" to 1, "play_count" to maxOf(1L, plays + if (targets.size == 1) 1 else 0), "last_played" to now,
                        "duration_ms" to (database.longValue("SELECT duration_ms FROM play_state WHERE owner_type=? AND owner_id=?", args(owner, id)) ?: 0L)),
                        SQLiteDatabase.CONFLICT_REPLACE)
                } else {
                    database.delete("play_state", "owner_type=? AND owner_id=?", args(owner, id))
                }
            }
        }
        invalidateCaches()
    }

    private fun ownerOf(kind: MyMediaKeys.Kind): String? = when (kind) {
        MyMediaKeys.Kind.MOVIE -> MyMediaDatabase.MOVIE
        MyMediaKeys.Kind.EPISODE -> MyMediaDatabase.EPISODE
        MyMediaKeys.Kind.TRACK -> MyMediaDatabase.TRACK
        else -> null
    }

    // ---- editing (plan section 12), see MyMediaEditing ------------------------------------------

    override fun metadataEditSupport(item: MediaItem): MetadataEditSupport = when (item.type) {
        "movie", "show" -> MetadataEditSupport(match = true, artwork = setOf(ArtworkKind.POSTER, ArtworkKind.BACKDROP), fields = true)
        "season", "collection" -> MetadataEditSupport(artwork = setOf(ArtworkKind.POSTER, ArtworkKind.BACKDROP), fields = item.type == "season")
        "episode" -> MetadataEditSupport(fields = true)
        else -> MetadataEditSupport.NONE
    }

    override suspend fun searchMatches(ratingKey: String, title: String?, year: Int?): Result<List<MetadataMatch>> = editing.get().searchMatches(ratingKey, title, year)
    override suspend fun applyMatch(ratingKey: String, match: MetadataMatch): Result<Unit> = editing.get().applyMatch(ratingKey, match).also { invalidateCaches() }
    override suspend fun artworkChoices(ratingKey: String, kind: ArtworkKind): Result<List<ArtworkChoice>> = editing.get().artworkChoices(ratingKey, kind)
    override suspend fun setArtwork(ratingKey: String, kind: ArtworkKind, choice: ArtworkChoice): Result<Unit> = editing.get().setArtwork(ratingKey, kind, choice).also { invalidateCaches() }
    override suspend fun metadataFields(ratingKey: String): Result<MetadataFields> = editing.get().metadataFields(ratingKey)
    override suspend fun updateMetadataFields(ratingKey: String, current: MetadataFields, edited: MetadataFields): Result<Unit> =
        editing.get().updateMetadataFields(ratingKey, current, edited).also { invalidateCaches() }

    override suspend fun getAudioCompatibleStreamUrl(ratingKey: String, mediaIndex: Int, startPositionMs: Long, audioCodec: String, audioStreamId: Long?, audioChannels: Int) =
        Result.failure<String>(UnsupportedOperationException("My Media has no server transcoder"))
    override suspend fun getVideoCompatibleStreamUrl(ratingKey: String, mediaIndex: Int, startPositionMs: Long, audioChannels: Int) =
        Result.failure<String>(UnsupportedOperationException("My Media has no server transcoder"))

    /** Copies the current cursor row so it outlives the cursor. */
    private fun snapshot(c: Cursor): Row = Row(Array(c.columnCount) { c.getColumnName(it) }, Array(c.columnCount) { index ->
        when (c.getType(index)) {
            Cursor.FIELD_TYPE_NULL -> null
            Cursor.FIELD_TYPE_INTEGER -> c.getLong(index)
            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(index)
            else -> c.getString(index)
        }
    })

    companion object {
        private const val PAGE = 200
        private const val REVIVE_TIMEOUT_MS = 8_000L
        private const val MAX_STREAM_PARTS = 500
        private const val EXTRAS_TIMEOUT_MS = 6_000L
        private const val MAX_EXTRA_FOLDERS = 4
        private const val MAX_TRAILERS = 12
        private const val ON_DECK = 40
        private const val SIMILAR = 20
        private const val SEARCH = 60
        private const val NEXT_UP_WINDOW_MS = 60L * 24 * 60 * 60 * 1000
        const val WATCHED_FRACTION = .94
        private val SUBTITLE_MIME = mapOf("srt" to "application/x-subrip", "ass" to "text/x-ssa", "ssa" to "text/x-ssa", "vtt" to "text/vtt")
        val EDITABLE_FIELDS = mapOf(MetadataField.TITLE to "title", MetadataField.SORT_TITLE to "sort_title",
            MetadataField.ORIGINAL_TITLE to "original_title", MetadataField.YEAR to "year", MetadataField.SUMMARY to "summary")
    }
}

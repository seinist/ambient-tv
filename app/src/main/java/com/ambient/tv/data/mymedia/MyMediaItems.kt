package com.ambient.tv.data.mymedia

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.files.FilePaths
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.files.MediaFileServer
import com.ambient.tv.data.mymedia.artwork.ArtworkStore
import com.ambient.tv.domain.model.CastMember
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.model.MediaTag
import javax.inject.Inject
import javax.inject.Singleton

/** One picture row: where it is and where it came from. */
internal data class ArtRow(val ownerType: String, val ownerId: Long, val kind: String, val refType: String, val ref: String, val origin: String?)

/**
 * Turns picture rows into URLs (plan section 7, ArtworkResolver): imported file → picture next to
 * the video (served by the loopback bridge, detail pages only) → original URL.
 */
@Singleton
class MyMediaArtwork @Inject constructor(
    private val store: ArtworkStore,
    private val server: MediaFileServer,
    private val files: FileStore,
    private val access: com.ambient.tv.data.files.FileAccess,
) {
    internal fun listUrl(row: ArtRow?): String? = row?.let {
        when (it.refType) {
            "stored" -> store.url(it.ref) ?: it.origin?.takeIf(::isRemote)
            "remote" -> it.ref.takeIf(::isRemote)
            else -> null
        }
    }

    /** As [listUrl], plus a picture next to the video served from [sourceId] (detail pages and the player only). */
    internal fun detailUrl(row: ArtRow?, sourceId: String?): String? {
        listUrl(row)?.let { return it }
        if (row == null || row.refType != "sidecar" || sourceId == null) return null
        val source = files.sources().firstOrNull { it.id == sourceId } ?: return null
        return server.register(source.id, FilePaths.mime(row.ref)) { access.open(source, row.ref) }
    }

    internal fun isRemote(url: String) = url.startsWith("https://") || url.startsWith("http://")
}

/** Batch reads that every list needs: pictures, play state, files' presence. */
internal object MyMediaRows {
    /** Genre names of many entries in one query, for the library filters (as the servers' list items carry them). */
    fun genres(db: SQLiteDatabase, ownerType: String, ids: Collection<Long>): Map<Long, List<String>> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, MutableList<String>>()
        ids.chunked(500).forEach { chunk ->
            db.list("""SELECT l.owner_id, g.name FROM genre_link l JOIN genre g ON g.id=l.genre_id
                WHERE l.owner_type=? AND l.owner_id IN (${chunk.joinToString(",")}) ORDER BY g.name""", args(ownerType)) {
                it.getLong(0) to it.getString(1)
            }.forEach { (id, name) -> out.getOrPut(id) { mutableListOf() } += name }
        }
        return out
    }

    fun art(db: SQLiteDatabase, ownerType: String, ids: Collection<Long>, kinds: Set<String> = setOf("poster", "backdrop", "logo", "thumb")): Map<Long, Map<String, ArtRow>> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, MutableMap<String, ArtRow>>()
        ids.chunked(500).forEach { chunk ->
            db.list("SELECT owner_id, kind, ref_type, ref, origin FROM artwork WHERE owner_type=? AND owner_id IN (${chunk.joinToString(",")})",
                args(ownerType)) { ArtRow(ownerType, it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.str("origin")) }
                .filter { it.kind in kinds }
                .forEach { out.getOrPut(it.ownerId) { HashMap() }[it.kind] = it }
        }
        return out
    }

    data class Play(val positionMs: Long, val durationMs: Long, val part: Int, val playCount: Int, val lastPlayed: Long?)

    fun play(db: SQLiteDatabase, ownerType: String, ids: Collection<Long>): Map<Long, Play> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<Long, Play>()
        ids.chunked(500).forEach { chunk ->
            db.list("SELECT owner_id, position_ms, duration_ms, part, play_count, last_played FROM play_state WHERE owner_type=? AND owner_id IN (${chunk.joinToString(",")})",
                args(ownerType)) { it.getLong(0) to Play(it.getLong(1), it.getLong(2), it.getInt(3), it.getInt(4), it.lng("last_played")) }
                .forEach { out[it.first] = it.second }
        }
        return out
    }

    fun genres(db: SQLiteDatabase, ownerType: String, id: Long): List<String> =
        db.list("SELECT g.name FROM genre_link l JOIN genre g ON g.id=l.genre_id WHERE l.owner_type=? AND l.owner_id=? ORDER BY g.name",
            args(ownerType, id)) { it.getString(0) }

    fun credits(db: SQLiteDatabase, ownerType: String, id: Long, role: String): List<Triple<Long, String, Pair<String?, String?>>> =
        db.list("""SELECT p.id, p.name, c.character, p.image_url FROM credit c JOIN person p ON p.id=c.person_id
            WHERE c.owner_type=? AND c.owner_id=? AND c.role=? ORDER BY c.sort""", args(ownerType, id, role)) {
            Triple(it.getLong(0), it.getString(1), it.str("character") to it.str("image_url"))
        }

    fun guids(ids: Map<String, String>): List<String> = buildList {
        ids["imdb"]?.let { add("imdb://$it") }
        ids["tmdb"]?.let { add("tmdb://$it") }
        ids["tvdb"]?.let { add("tvdb://$it") }
    }
}

/** The user's own text for a field wins over imported or scraped text (plan section 4). */
internal fun SQLiteDatabase.lockedValues(ownerType: String, ownerId: Long): Map<String, String?> =
    list("SELECT field, user_value FROM field_lock WHERE owner_type=? AND owner_id=?", args(ownerType, ownerId)) {
        it.getString(0) to it.str("user_value")
    }.toMap()

/** A copied result row that outlives its cursor. */
internal class Row(private val names: Array<String>, private val values: Array<Any?>) {
    private fun value(column: String): Any? = names.indexOf(column).takeIf { it >= 0 }?.let { values[it] }
    fun str(column: String): String? = value(column)?.let { if (it is Double && it == Math.floor(it)) it.toLong().toString() else it.toString() }
    fun lng(column: String): Long? = when (val v = value(column)) { is Long -> v; is Double -> v.toLong(); is String -> v.toLongOrNull(); else -> null }
    fun int(column: String): Int? = lng(column)?.toInt()
    fun dbl(column: String): Double? = when (val v = value(column)) { is Double -> v; is Long -> v.toDouble(); is String -> v.toDoubleOrNull(); else -> null }
    inline fun <T> use(block: (Row) -> T): T = block(this)
    fun locked(column: String, locks: Map<String, String?>): String? = if (locks.containsKey(column)) locks[column] else str(column)
}

/** Common construction of [MediaItem]s; the repository adds files and context. */
internal object MyMediaItemFactory {
    fun movie(c: Row, art: Map<String, ArtRow>?, play: MyMediaRows.Play?, resolver: MyMediaArtwork, locks: Map<String, String?> = emptyMap()): MediaItem {
        val id = c.lng("id")!!
        return MediaItem(
            ratingKey = MyMediaKeys.movie(id), title = c.locked("title", locks).orEmpty(), type = "movie", index = null,
            thumbUrl = resolver.listUrl(art?.get("poster")), artUrl = resolver.listUrl(art?.get("backdrop")),
            year = c.locked("year", locks)?.toIntOrNull(), summary = c.locked("summary", locks), tagline = c.str("tagline"),
            durationMs = c.lng("runtime_s")?.times(1000)?.takeIf { it > 0 } ?: play?.durationMs?.takeIf { it > 0 },
            viewOffsetMs = play?.positionMs?.takeIf { it > 0 }, parentTitle = null, parentRatingKey = null,
            grandparentTitle = null, grandparentRatingKey = null, contentRating = c.str("content_rating"),
            rating = c.dbl("rating"), studio = c.str("studio"), viewCount = play?.playCount ?: 0,
            originallyAvailableAt = c.str("premiered"), addedAt = c.lng("added_at")?.div(1000), lastViewedAt = play?.lastPlayed?.div(1000),
            logoUrl = resolver.listUrl(art?.get("logo")), collections = setTag(c.lng("set_id"), c.str("set_title")),
        )
    }

    fun show(c: Row, art: Map<String, ArtRow>?, leaves: Int, watchedLeaves: Int, resolver: MyMediaArtwork, locks: Map<String, String?> = emptyMap()): MediaItem {
        val id = c.lng("id")!!
        return MediaItem(
            ratingKey = MyMediaKeys.show(id), title = c.locked("title", locks).orEmpty(), type = "show", index = null,
            thumbUrl = resolver.listUrl(art?.get("poster")), artUrl = resolver.listUrl(art?.get("backdrop")),
            year = c.locked("year", locks)?.toIntOrNull(), summary = c.locked("summary", locks), tagline = null, durationMs = null,
            viewOffsetMs = null, parentTitle = null, parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null,
            contentRating = c.str("content_rating"), rating = c.dbl("rating"), studio = c.str("studio"),
            leafCount = leaves, viewedLeafCount = watchedLeaves, originallyAvailableAt = c.str("premiered"),
            addedAt = c.lng("added_at")?.div(1000), logoUrl = resolver.listUrl(art?.get("logo")),
        )
    }

    fun castMembers(rows: List<Triple<Long, String, Pair<String?, String?>>>): List<CastMember> =
        rows.map { (id, name, extra) -> CastMember(MyMediaKeys.person(id), name, extra.first, extra.second) }

    fun setTag(id: Long?, title: String?): List<MediaTag> = if (id != null && title != null) listOf(MediaTag(MyMediaKeys.set(id), title)) else emptyList()
}

package com.ambient.tv.data.mymedia

import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.mymedia.scan.FileNameParser

/**
 * Metadata of one entry from any origin (NFO, TMDB, Kodi, the user). Null leaves a field as it is;
 * a list that is not null replaces the old list.
 */
data class EntryMetadata(
    val title: String? = null,
    val sortTitle: String? = null,
    val originalTitle: String? = null,
    val year: Int? = null,
    val premiered: String? = null,
    val summary: String? = null,
    val tagline: String? = null,
    val contentRating: String? = null,
    val studio: String? = null,
    val country: String? = null,
    val runtimeSeconds: Int? = null,
    val rating: Double? = null,
    val votes: Int? = null,
    val userRating: Int? = null,
    val trailer: String? = null,
    val status: String? = null,
    val aired: String? = null,
    val genres: List<String>? = null,
    val tags: List<String>? = null,
    val credits: List<CreditInfo>? = null,
    val ids: Map<String, String> = emptyMap(),
    val setName: String? = null,
    val setSummary: String? = null,
    val setTmdbId: String? = null,
    val art: List<ArtRef> = emptyList(),
    val artChoices: List<ArtChoiceInfo> = emptyList(),
)

data class CreditInfo(val name: String, val role: String, val character: String? = null, val order: Int = 0,
                      val thumb: String? = null, val tmdbId: String? = null)

/** [refType]: "stored" (file name in the ArtworkStore), "sidecar" (path on the entry's source), "remote" (URL). */
data class ArtRef(val kind: String, val refType: String, val ref: String, val origin: String? = null,
                  val provider: String? = null, val width: Int? = null, val height: Int? = null)

data class ArtChoiceInfo(val kind: String, val url: String, val preview: String? = null, val provider: String? = null,
                         val language: String? = null, val width: Int? = null, val height: Int? = null, val rating: Double? = null)

/** Fields the user can edit and lock (plan section 12); their names are the column names. */
enum class LockableField(val column: String) { TITLE("title"), SORT_TITLE("sort_title"), ORIGINAL_TITLE("original_title"), YEAR("year"), SUMMARY("summary") }

/** Writes metadata to the tables of one owner, keeping every field the user locked. */
internal object MyMediaWriter {
    private val COLUMNS = mapOf(
        MyMediaDatabase.MOVIE to setOf("title", "sort_title", "original_title", "year", "premiered", "summary", "tagline",
            "content_rating", "studio", "country", "runtime_s", "rating", "votes", "user_rating", "trailer"),
        MyMediaDatabase.SHOW to setOf("title", "sort_title", "original_title", "year", "premiered", "summary",
            "content_rating", "studio", "status", "rating", "votes", "user_rating"),
        MyMediaDatabase.EPISODE to setOf("title", "summary", "aired", "runtime_s", "rating", "votes", "user_rating"),
        MyMediaDatabase.SEASON to setOf("title", "summary"),
    )

    fun manual(db: SQLiteDatabase, owner: String, id: Long): Boolean =
        db.longValue("SELECT id FROM $owner WHERE id=? AND match_source='manual'", args(id)) != null

    /** Run only inside the same transaction that writes the replacement metadata. */
    fun prepareMatch(db: SQLiteDatabase, owner: String, id: Long, tmdb: String, replace: Boolean, manual: Boolean): Boolean {
        val state = db.first("SELECT match_state, match_source FROM $owner WHERE id=?", args(id)) {
            it.getString(0) to it.getString(1)
        } ?: return false
        if (!replace) {
            if (state.first == MatchState.IGNORED.key) return false
            // A lookup started before the user intervened must never revert their decision.
            if (manual || state.second == MatchSource.MANUAL.key)
                return manual && state.second == MatchSource.MANUAL.key && externalIds(db, owner, id)["tmdb"] == tmdb
            return true
        }
        check(manual)
        val where = "owner_type=? AND owner_id=?"
        db.delete("external_id", where, args(owner, id))
        db.delete("artwork", "$where AND user_chosen=0 AND ref_type<>'sidecar'", args(owner, id))
        db.delete("artwork_choice", where, args(owner, id))
        if (owner == MyMediaDatabase.MOVIE) db.update("movie", values("set_id" to null), "id=?", args(id))
        return true
    }

    fun lockedFields(db: SQLiteDatabase, ownerType: String, ownerId: Long): Set<String> =
        db.list("SELECT field FROM field_lock WHERE owner_type=? AND owner_id=?", args(ownerType, ownerId)) { it.getString(0) }.toSet()

    /**
     * Applies [meta] to an owner. [overwrite] false only fills empty fields (a scan after the
     * scraper); true replaces them (a scraper or importer run). Locked fields are never written.
     */
    fun apply(db: SQLiteDatabase, ownerType: String, ownerId: Long, meta: EntryMetadata, overwrite: Boolean, now: Long = System.currentTimeMillis()) {
        val table = ownerType
        val columns = COLUMNS[ownerType] ?: emptySet()
        val locked = lockedFields(db, ownerType, ownerId)
        val current = db.first("SELECT * FROM $table WHERE id=?", args(ownerId)) { cursor ->
            columns.associateWith { column -> cursor.getColumnIndex(column).takeIf { it >= 0 && !cursor.isNull(it) }?.let { cursor.getString(it) } }
        } ?: return
        val updates = android.content.ContentValues()
        fun put(column: String, value: Any?) {
            if (column !in columns || column in locked || value == null) return
            if (value is String && value.isBlank()) return
            if (!overwrite && current[column] != null) return
            when (value) {
                is String -> updates.put(column, value.take(MAX_TEXT))
                is Int -> updates.put(column, value)
                is Long -> updates.put(column, value)
                is Double -> updates.put(column, value)
                else -> updates.put(column, value.toString())
            }
        }
        put("title", meta.title); put("sort_title", meta.sortTitle); put("original_title", meta.originalTitle)
        put("year", meta.year); put("premiered", meta.premiered); put("summary", meta.summary); put("tagline", meta.tagline)
        put("content_rating", meta.contentRating); put("studio", meta.studio); put("country", meta.country)
        put("runtime_s", meta.runtimeSeconds); put("rating", meta.rating); put("votes", meta.votes)
        put("user_rating", meta.userRating); put("trailer", meta.trailer); put("status", meta.status); put("aired", meta.aired)
        if (updates.size() > 0) {
            if (ownerType != MyMediaDatabase.SEASON) updates.put("updated_at", now)
            db.update(table, updates, "id=?", args(ownerId))
        }
        meta.ids.forEach { (provider, value) -> setExternalId(db, ownerType, ownerId, provider, value, overwrite) }
        meta.genres?.let { replaceNames(db, "genre", "genre_link", "genre_id", ownerType, ownerId, it, overwrite) }
        meta.tags?.let { replaceNames(db, "tag", "tag_link", "tag_id", ownerType, ownerId, it, overwrite) }
        meta.credits?.let { replaceCredits(db, ownerType, ownerId, it, overwrite) }
        if (ownerType == MyMediaDatabase.MOVIE && meta.setName != null && "set" !in locked) {
            val hasSet = db.longValue("SELECT set_id FROM movie WHERE id=?", args(ownerId)) != null
            if (overwrite || !hasSet) {
                val setId = setId(db, meta.setName, meta.setSummary, meta.setTmdbId)
                db.update("movie", values("set_id" to setId), "id=?", args(ownerId))
            }
        }
        meta.art.forEach { setArtwork(db, ownerType, ownerId, it, overwrite) }
        meta.artChoices.forEach { choice ->
            db.insertWithOnConflict("artwork_choice", null, values("owner_type" to ownerType, "owner_id" to ownerId, "kind" to choice.kind,
                "url" to choice.url, "preview" to choice.preview, "provider" to choice.provider, "language" to choice.language,
                "width" to choice.width, "height" to choice.height, "rating" to choice.rating), SQLiteDatabase.CONFLICT_REPLACE)
        }
        refreshSearchText(db, ownerType, ownerId)
    }

    fun setExternalId(db: SQLiteDatabase, ownerType: String, ownerId: Long, provider: String, value: String, overwrite: Boolean = true) {
        val clean = value.trim().takeIf { it.isNotEmpty() && it.length <= 64 } ?: return
        db.insertWithOnConflict("external_id", null, values("owner_type" to ownerType, "owner_id" to ownerId,
            "provider" to provider, "value" to clean), if (overwrite) SQLiteDatabase.CONFLICT_REPLACE else SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun externalIds(db: SQLiteDatabase, ownerType: String, ownerId: Long): Map<String, String> =
        db.list("SELECT provider, value FROM external_id WHERE owner_type=? AND owner_id=?", args(ownerType, ownerId)) {
            it.getString(0) to it.getString(1)
        }.toMap()

    /** Owner of the same type in [libraryId] that carries one of [ids]; null when none does. */
    fun findByExternalId(db: SQLiteDatabase, ownerType: String, libraryId: Long, ids: Map<String, String>): Long? {
        for (provider in listOf("tmdb", "imdb", "tvdb")) {
            val value = ids[provider] ?: continue
            val found = db.longValue("""SELECT e.owner_id FROM external_id e JOIN $ownerType o ON o.id=e.owner_id
                WHERE e.owner_type=? AND e.provider=? AND e.value=? AND o.library_id=? LIMIT 1""",
                args(ownerType, provider, value, libraryId))
            if (found != null) return found
        }
        return null
    }

    /**
     * Two entries of one library recognized as the same movie (two files of one film without NFO, both
     * matched to one TMDB id): the newer single-file entry becomes a further version of the older one
     * (plan section 4), its watch state moves along when the older has none. Stacks and entries the
     * user matched by hand stay apart. Returns the id that remains.
     */
    fun mergeDuplicateMovie(db: SQLiteDatabase, movieId: Long): Long {
        val tmdb = externalIds(db, MyMediaDatabase.MOVIE, movieId)["tmdb"] ?: return movieId
        val libraryId = db.longValue("SELECT library_id FROM movie WHERE id=?", args(movieId)) ?: return movieId
        val other = db.longValue("""SELECT e.owner_id FROM external_id e JOIN movie o ON o.id=e.owner_id
            WHERE e.owner_type='movie' AND e.provider='tmdb' AND e.value=? AND o.library_id=? AND o.id<>? ORDER BY o.id LIMIT 1""",
            args(tmdb, libraryId, movieId)) ?: return movieId
        val keep = minOf(movieId, other)
        val drop = maxOf(movieId, other)
        val manual = db.longValue("SELECT COUNT(*) FROM movie WHERE id IN (?, ?) AND match_source='manual'", args(keep, drop)) ?: 0L
        val dropFiles = db.longValue("SELECT COUNT(*) FROM movie_file WHERE movie_id=? AND role<>'extra'", args(drop)) ?: 0L
        if (manual > 0 || dropFiles != 1L) return movieId
        db.execSQL("""UPDATE OR IGNORE movie_file SET movie_id=?, role=CASE WHEN role='extra' THEN 'extra' ELSE 'version' END,
            label=COALESCE(label, (SELECT name FROM media_file f WHERE f.id=movie_file.file_id)) WHERE movie_id=?""", arrayOf<Any?>(keep, drop))
        db.execSQL("UPDATE OR IGNORE play_state SET owner_id=? WHERE owner_type='movie' AND owner_id=?", arrayOf<Any?>(keep, drop))
        db.deleteOwnerData(MyMediaDatabase.MOVIE, drop)
        db.delete("movie", "id=?", args(drop))
        return keep
    }

    private fun replaceNames(db: SQLiteDatabase, table: String, link: String, column: String, ownerType: String, ownerId: Long,
                             names: List<String>, overwrite: Boolean) {
        val existing = db.longValue("SELECT COUNT(*) FROM $link WHERE owner_type=? AND owner_id=?", args(ownerType, ownerId)) ?: 0
        if (!overwrite && existing > 0) return
        val clean = names.map { it.trim().take(80) }.filter(String::isNotEmpty).distinctBy { it.lowercase() }.take(30)
        if (clean.isEmpty() && !overwrite) return
        db.delete(link, "owner_type=? AND owner_id=?", args(ownerType, ownerId))
        clean.forEach { name ->
            db.insertWithOnConflict(table, null, values("name" to name), SQLiteDatabase.CONFLICT_IGNORE)
            val id = db.longValue("SELECT id FROM $table WHERE name=?", args(name)) ?: return@forEach
            db.insertWithOnConflict(link, null, values("owner_type" to ownerType, "owner_id" to ownerId, column to id), SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    private fun replaceCredits(db: SQLiteDatabase, ownerType: String, ownerId: Long, credits: List<CreditInfo>, overwrite: Boolean) {
        val existing = db.longValue("SELECT COUNT(*) FROM credit WHERE owner_type=? AND owner_id=?", args(ownerType, ownerId)) ?: 0
        if (!overwrite && existing > 0) return
        if (credits.isEmpty() && !overwrite) return
        db.delete("credit", "owner_type=? AND owner_id=?", args(ownerType, ownerId))
        credits.filter { it.name.isNotBlank() }.take(80).forEachIndexed { index, credit ->
            val personId = personId(db, credit.name.trim().take(120), credit.tmdbId, credit.thumb)
            db.insert("credit", null, values("owner_type" to ownerType, "owner_id" to ownerId, "person_id" to personId,
                "role" to credit.role, "character" to credit.character?.take(200), "sort" to (credit.order.takeIf { it > 0 } ?: index)))
        }
    }

    fun personId(db: SQLiteDatabase, name: String, tmdbId: String?, thumb: String?): Long {
        val byTmdb = tmdbId?.let { db.longValue("SELECT id FROM person WHERE tmdb_id=? LIMIT 1", args(it)) }
        val id = byTmdb ?: db.longValue("SELECT id FROM person WHERE name=? AND (tmdb_id IS NULL OR ?='') LIMIT 1", args(name, tmdbId.orEmpty()))
            ?: return db.insert("person", null, values("name" to name, "tmdb_id" to tmdbId, "image_url" to thumb))
        if (thumb != null || tmdbId != null) {
            db.execSQL("UPDATE person SET image_url=COALESCE(?, image_url), tmdb_id=COALESCE(tmdb_id, ?) WHERE id=?",
                arrayOf<Any?>(thumb, tmdbId, id))
        }
        return id
    }

    fun setId(db: SQLiteDatabase, title: String, summary: String?, tmdbId: String?): Long {
        val clean = title.trim().take(200)
        val existing = db.longValue("SELECT id FROM movie_set WHERE title=?", args(clean))
        if (existing != null) {
            db.execSQL("UPDATE movie_set SET summary=COALESCE(summary, ?), tmdb_id=COALESCE(tmdb_id, ?) WHERE id=?", arrayOf<Any?>(summary, tmdbId, existing))
            return existing
        }
        return db.insert("movie_set", null, values("title" to clean, "summary" to summary, "tmdb_id" to tmdbId))
    }

    /** A picture the user chose is never replaced by a scan, a scraper or an import. */
    fun setArtwork(db: SQLiteDatabase, ownerType: String, ownerId: Long, art: ArtRef, overwrite: Boolean, userChosen: Boolean = false) {
        val current = db.first("SELECT ref_type, user_chosen FROM artwork WHERE owner_type=? AND owner_id=? AND kind=?",
            args(ownerType, ownerId, art.kind)) { it.getString(0) to (it.getInt(1) == 1) }
        if (current != null && current.second && !userChosen) return
        if (current != null && !overwrite && !userChosen) return
        db.insertWithOnConflict("artwork", null, values("owner_type" to ownerType, "owner_id" to ownerId, "kind" to art.kind,
            "ref_type" to art.refType, "ref" to art.ref, "origin" to (art.origin ?: art.ref), "width" to art.width,
            "height" to art.height, "provider" to art.provider, "user_chosen" to userChosen), SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Normalized words a search matches: titles, original titles and the first cast names. */
    fun refreshSearchText(db: SQLiteDatabase, ownerType: String, ownerId: Long) {
        if (ownerType != MyMediaDatabase.MOVIE && ownerType != MyMediaDatabase.SHOW) return
        val titles = db.first("SELECT title, original_title, sort_title FROM $ownerType WHERE id=?", args(ownerId)) {
            listOfNotNull(it.getString(0), it.getString(1), it.getString(2))
        } ?: return
        val locked = db.list("SELECT user_value FROM field_lock WHERE owner_type=? AND owner_id=? AND user_value IS NOT NULL",
            args(ownerType, ownerId)) { it.getString(0) }
        val cast = db.list("""SELECT p.name FROM credit c JOIN person p ON p.id=c.person_id
            WHERE c.owner_type=? AND c.owner_id=? AND c.role='actor' ORDER BY c.sort LIMIT 8""", args(ownerType, ownerId)) { it.getString(0) }
        val text = (titles + locked + cast).joinToString(" | ") { FileNameParser.normalize(it) }
        db.update(ownerType, values("search_text" to " $text "), "id=?", args(ownerId))
    }

    private const val MAX_TEXT = 20_000
}

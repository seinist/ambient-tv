package com.ambient.tv.data.mymedia

import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.mymedia.artwork.ArtworkStore
import com.ambient.tv.data.mymedia.scrape.MatchScoring
import com.ambient.tv.data.mymedia.scrape.MyMediaScraper
import com.ambient.tv.data.mymedia.scrape.TmdbClient
import com.ambient.tv.domain.model.ArtworkChoice
import com.ambient.tv.domain.model.ArtworkKind
import com.ambient.tv.domain.model.MetadataField
import com.ambient.tv.domain.model.MetadataFields
import com.ambient.tv.domain.model.MetadataMatch
import com.ambient.tv.util.suspendResult
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The edit mode of "My Media" (plan section 12) behind the existing edit dialogs: text fields
 * with locks, pictures to choose, and "Fix match" against TMDB. Every change the user makes is
 * locked and survives rescans, metadata checks and a repeated Kodi import.
 */
@Singleton
class MyMediaEditing @Inject constructor(
    private val db: MyMediaDatabase,
    private val tmdb: TmdbClient,
    private val scraper: MyMediaScraper,
    private val store: ArtworkStore,
) {
    private fun owner(key: String): Pair<String, Long> {
        val parsed = MyMediaKeys.parse(key) ?: throw IllegalArgumentException("Not a My Media id")
        val type = when (parsed.kind) {
            MyMediaKeys.Kind.MOVIE -> MyMediaDatabase.MOVIE
            MyMediaKeys.Kind.SHOW -> MyMediaDatabase.SHOW
            MyMediaKeys.Kind.SEASON -> MyMediaDatabase.SEASON
            MyMediaKeys.Kind.EPISODE -> MyMediaDatabase.EPISODE
            MyMediaKeys.Kind.SET -> MyMediaDatabase.SET
            else -> throw UnsupportedOperationException("Not editable")
        }
        return type to parsed.id
    }

    private fun columnsOf(type: String): Map<MetadataField, String> = when (type) {
        MyMediaDatabase.MOVIE, MyMediaDatabase.SHOW -> MyMediaRepository.EDITABLE_FIELDS
        MyMediaDatabase.EPISODE, MyMediaDatabase.SEASON -> mapOf(MetadataField.TITLE to "title", MetadataField.SUMMARY to "summary")
        else -> emptyMap()
    }

    suspend fun metadataFields(key: String): Result<MetadataFields> = suspendResult {
        val (type, id) = owner(key)
        val columns = columnsOf(type)
        db.read { database ->
            val locks = database.lockedValues(type, id)
            val row = database.first("SELECT * FROM $type WHERE id=?", args(id)) { c ->
                columns.mapValues { (_, column) -> c.str(column).orEmpty() }
            } ?: throw java.io.FileNotFoundException("Entry removed")
            MetadataFields(
                values = columns.mapValues { (field, column) -> if (locks.containsKey(column)) locks[column].orEmpty() else row[field].orEmpty() },
                locked = columns.filter { (_, column) -> locks.containsKey(column) }.keys,
                lockable = columns.keys,
            )
        }
    }

    /**
     * Writes the changed fields as the user's own (locked) values; a field whose lock was taken
     * off goes back to the imported or scraped value.
     */
    suspend fun updateMetadataFields(key: String, current: MetadataFields, edited: MetadataFields): Result<Unit> = suspendResult {
        val (type, id) = owner(key)
        val columns = columnsOf(type)
        db.write { database ->
            for ((field, column) in columns) {
                val changed = edited[field] != current[field]
                val lockNow = field in edited.locked || changed
                val wasLocked = field in current.locked
                when {
                    lockNow && (changed || !wasLocked) -> database.insertWithOnConflict("field_lock", null, values("owner_type" to type,
                        "owner_id" to id, "field" to column, "user_value" to edited[field].trim().take(20_000).ifEmpty { null }),
                        SQLiteDatabase.CONFLICT_REPLACE)
                    !lockNow && wasLocked -> database.delete("field_lock", "owner_type=? AND owner_id=? AND field=?", args(type, id, column))
                }
            }
            MyMediaWriter.refreshSearchText(database, type, id)
        }
    }

    suspend fun searchMatches(key: String, title: String?, year: Int?): Result<List<MetadataMatch>> = suspendResult {
        val (type, id) = owner(key)
        require(type == MyMediaDatabase.MOVIE || type == MyMediaDatabase.SHOW)
        val (currentTitle, currentYear, language) = db.read { database ->
            database.first("SELECT o.title, o.year, l.language FROM $type o JOIN library l ON l.id=o.library_id WHERE o.id=?", args(id)) {
                Triple(it.getString(0), it.str("year")?.toIntOrNull(), it.str("language"))
            }
        } ?: throw java.io.FileNotFoundException("Entry removed")
        val query = title?.takeIf(String::isNotBlank) ?: currentTitle
        val wantedYear = year ?: currentYear
        val lang = MyMediaScraper.language(language)
        val hits = if (type == MyMediaDatabase.SHOW) tmdb.searchShows(query, wantedYear, lang) else tmdb.searchMovies(query, wantedYear, lang)
        val more = if (hits.size < 3 && wantedYear != null) (if (type == MyMediaDatabase.SHOW) tmdb.searchShows(query, null, lang) else tmdb.searchMovies(query, null, lang)) else emptyList()
        (hits + more).distinctBy { it.id }.map { hit ->
            MetadataMatch(title = hit.title, year = hit.year, thumbUrl = TmdbClient.image(hit.posterPath, "w185"), source = "TMDB",
                score = MatchScoring.score(query, wantedYear, MatchScoring.Candidate(hit.id, listOfNotNull(hit.title, hit.originalTitle), hit.year, hit.popularity)),
                overview = hit.overview, handle = "tmdb:${hit.id}")
        }.sortedByDescending { it.score ?: 0 }.take(20)
    }

    /** "Fix match": the chosen TMDB title becomes the entry's, kept by later checks (plan section 6.4). */
    suspend fun applyMatch(key: String, match: MetadataMatch): Result<Unit> = suspendResult {
        val (type, id) = owner(key)
        val tmdbId = match.handle.removePrefix("tmdb:").takeIf { it.all(Char::isDigit) && it.isNotEmpty() } ?: throw IllegalArgumentException("Unknown match")
        val language = db.read { database ->
            database.first("SELECT l.language FROM $type o JOIN library l ON l.id=o.library_id WHERE o.id=?", args(id)) { it.str("language") }
        }
        // The new title's ids replace the old ones; artwork from the old match goes unless the user chose it.
        // Kept aside, so a failed TMDB request (offline) leaves the entry as it was.
        val where = "owner_type=? AND owner_id=?"
        val saved = db.write { database ->
            val rows = listOf("external_id", "artwork", "artwork_choice").associateWith { table ->
                database.list("SELECT * FROM $table WHERE $where" + if (table == "artwork") " AND user_chosen=0 AND ref_type<>'sidecar'" else "",
                    args(type, id)) { c -> android.content.ContentValues().also { android.database.DatabaseUtils.cursorRowToContentValues(c, it) } }
            }
            database.delete("external_id", where, args(type, id))
            database.delete("artwork", "$where AND user_chosen=0 AND ref_type<>'sidecar'", args(type, id))
            database.delete("artwork_choice", where, args(type, id))
            rows
        }
        try {
            scraper.fetch(type, id, tmdbId, MyMediaScraper.language(language), keepLocal = false, manual = true, score = match.score)
        } catch (error: Exception) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                db.write { database ->
                    saved.forEach { (table, rows) -> rows.forEach { database.insertWithOnConflict(table, null, it, SQLiteDatabase.CONFLICT_IGNORE) } }
                }
            }
            throw error
        }
    }

    /** "Ignore": the entry leaves the library and the "Not recognized" list; its files stay known. */
    suspend fun ignore(key: String): Result<Unit> = suspendResult {
        val (type, id) = owner(key)
        db.write { it.update(type, values("match_state" to MatchState.IGNORED.key, "match_source" to MatchSource.MANUAL.key), "id=?", args(id)) }
    }

    /** "Search again": back to waiting; the next scraper run looks it up. */
    suspend fun searchAgain(key: String): Result<Unit> = suspendResult {
        val (type, id) = owner(key)
        db.write {
            it.update(type, values("match_state" to MatchState.PENDING.key, "match_source" to MatchSource.FILENAME.key, "scraped_at" to null,
                "next_scrape_at" to null, "scrape_attempts" to 0), "id=?", args(id))
        }
    }

    /** "Refresh metadata": TMDB again for a recognized entry, keeping locked fields and chosen pictures. */
    suspend fun refreshMetadata(key: String): Result<Unit> = suspendResult {
        val (type, id) = owner(key)
        require(type == MyMediaDatabase.MOVIE || type == MyMediaDatabase.SHOW)
        val (tmdbId, language, source) = db.read { database ->
            val ids = MyMediaWriter.externalIds(database, type, id)
            val row = database.first("SELECT l.language, o.match_source FROM $type o JOIN library l ON l.id=o.library_id WHERE o.id=?", args(id)) {
                it.str("language") to MatchSource.of(it.getString(1))
            }
            Triple(ids["tmdb"], row?.first, row?.second)
        }
        if (tmdbId == null) {
            searchAgain(key).getOrThrow()
            return@suspendResult
        }
        scraper.fetch(type, id, tmdbId, MyMediaScraper.language(language), keepLocal = source == MatchSource.NFO || source == MatchSource.KODI,
            manual = source == MatchSource.MANUAL)
    }

    suspend fun artworkChoices(key: String, kind: ArtworkKind): Result<List<ArtworkChoice>> = suspendResult {
        val (type, id) = owner(key)
        val artKind = if (kind == ArtworkKind.POSTER) "poster" else "backdrop"
        val (stored, tmdbId, language) = db.read { database ->
            val choices = database.list("SELECT url, preview, provider, language, width, height, rating FROM artwork_choice WHERE owner_type=? AND owner_id=? AND kind=?",
                args(type, id, artKind)) { c ->
                ArtworkChoice(previewUrl = c.str("preview") ?: c.getString(0), handle = "url:" + c.getString(0), provider = c.str("provider"),
                    language = c.str("language"), width = c.int("width"), height = c.int("height"), rating = c.dbl("rating"))
            }
            val ids = if (type == MyMediaDatabase.MOVIE || type == MyMediaDatabase.SHOW) MyMediaWriter.externalIds(database, type, id) else emptyMap()
            val lang = if (type == MyMediaDatabase.MOVIE || type == MyMediaDatabase.SHOW)
                database.first("SELECT l.language FROM $type o JOIN library l ON l.id=o.library_id WHERE o.id=?", args(id)) { it.str("language") } else null
            Triple(choices, ids["tmdb"], lang)
        }
        val current = db.read { database ->
            database.first("SELECT origin, ref FROM artwork WHERE owner_type=? AND owner_id=? AND kind=?", args(type, id, artKind)) { it.str("origin") ?: it.getString(1) }
        }
        val fresh = if (stored.isEmpty() && tmdbId != null) {
            val path = if (type == MyMediaDatabase.SHOW) "tv/$tmdbId" else "movie/$tmdbId"
            val images = tmdb.alternativeImages(path, MyMediaScraper.language(language))
            val choices = scraper.choices(images).filter { it.kind == artKind }
            db.write { database -> MyMediaWriter.apply(database, type, id, EntryMetadata(artChoices = choices), overwrite = false) }
            choices.map { ArtworkChoice(it.preview ?: it.url, "url:" + it.url, provider = it.provider, language = it.language,
                width = it.width, height = it.height, rating = it.rating) }
        } else stored
        fresh.map { it.copy(selected = it.handle.removePrefix("url:") == current) }
    }

    /** The chosen picture is always stored, whatever the picture settings (plan section 7). */
    suspend fun setArtwork(key: String, kind: ArtworkKind, choice: ArtworkChoice): Result<Unit> = suspendResult {
        val (type, id) = owner(key)
        val url = choice.handle.removePrefix("url:").takeIf { it.startsWith("http") } ?: throw IllegalArgumentException("Unknown picture")
        val artKind = if (kind == ArtworkKind.POSTER) "poster" else "backdrop"
        val name = store.importRemote(url, if (kind == ArtworkKind.POSTER) ArtworkStore.Size.POSTER else ArtworkStore.Size.BACKDROP)
        db.write { database ->
            MyMediaWriter.setArtwork(database, type, id, ArtRef(artKind, "stored", name, origin = url, provider = choice.provider), overwrite = true, userChosen = true)
        }
    }
}

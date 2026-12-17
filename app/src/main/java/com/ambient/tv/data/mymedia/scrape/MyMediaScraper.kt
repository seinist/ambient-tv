package com.ambient.tv.data.mymedia.scrape

import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.mymedia.ArtChoiceInfo
import com.ambient.tv.data.mymedia.ArtRef
import com.ambient.tv.data.mymedia.CreditInfo
import com.ambient.tv.data.mymedia.EntryMetadata
import com.ambient.tv.data.mymedia.LibraryType
import com.ambient.tv.data.mymedia.MatchSource
import com.ambient.tv.data.mymedia.MatchState
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaWatchedMemory
import com.ambient.tv.data.mymedia.MyMediaWriter
import com.ambient.tv.data.mymedia.args
import com.ambient.tv.data.mymedia.first
import com.ambient.tv.data.mymedia.list
import com.ambient.tv.data.mymedia.longValue
import com.ambient.tv.data.mymedia.values
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import timber.log.Timber

/**
 * TMDB for movies and shows (plan section 6): entries waiting for data are looked up by an id
 * they carry (NFO, Kodi, file name) or searched by title and year and rated ([MatchScoring]).
 * A hit from [MatchScoring.ACCEPT] is taken, a weaker one becomes "uncertain", none "unmatched";
 * both wait in the "Not recognized" list. Without internet nothing changes ("pending" stays
 * visible) and the entry is tried again later with a growing pause.
 *
 * Fields the user locked are never written. Entries described by an NFO keep its text; TMDB only
 * fills what the NFO left empty. Entries matched by hand are never searched again.
 */
@Singleton
class MyMediaScraper @Inject constructor(
    private val db: MyMediaDatabase,
    private val tmdb: TmdbClient,
) {
    data class Progress(val done: Int, val total: Int)

    data class Outcome(val matched: Int = 0, val uncertain: Int = 0, val unmatched: Int = 0, val failed: Int = 0, val stoppedForCredentials: Boolean = false)

    private data class Job(val owner: String, val id: Long, val libraryId: Long, val title: String, val year: Int?, val state: MatchState,
                           val source: MatchSource, val language: String, val ids: Map<String, String>)

    val available: Boolean get() = tmdb.configured

    /**
     * Works through what waits for data: pending entries, recognized ones never filled from TMDB,
     * and failed ones whose pause is over. [libraryId] limits the run to one library.
     */
    suspend fun run(libraryId: Long? = null, onProgress: (Progress) -> Unit = {}): Outcome {
        if (!tmdb.configured) return Outcome(stoppedForCredentials = true)
        val now = System.currentTimeMillis()
        val jobs = db.read { database -> jobs(database, libraryId, now) }
        var outcome = Outcome()
        jobs.forEachIndexed { index, job ->
            currentCoroutineContext().ensureActive()
            onProgress(Progress(index, jobs.size))
            try {
                val state = scrape(job)
                outcome = when (state) {
                    MatchState.MATCHED -> outcome.copy(matched = outcome.matched + 1)
                    MatchState.UNCERTAIN -> outcome.copy(uncertain = outcome.uncertain + 1)
                    MatchState.UNMATCHED -> outcome.copy(unmatched = outcome.unmatched + 1)
                    else -> outcome
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: TmdbFailure.Credentials) {
                return outcome.copy(stoppedForCredentials = true)
            } catch (error: Exception) {
                Timber.tag("mymedia").i(error, "Scrape of %s %d failed", job.owner, job.id)
                failed(job, error)
                outcome = outcome.copy(failed = outcome.failed + 1)
            }
        }
        onProgress(Progress(jobs.size, jobs.size))
        return outcome
    }

    private fun jobs(database: SQLiteDatabase, libraryId: Long?, now: Long): List<Job> {
        val scope = libraryId?.let { " AND o.library_id=$it" }.orEmpty()
        val due = "(o.next_scrape_at IS NULL OR o.next_scrape_at<=$now)"
        val wanted = "(o.match_state='pending' OR (o.match_state='matched' AND o.scraped_at IS NULL AND o.match_source<>'manual'))"
        return listOf(MyMediaDatabase.MOVIE, MyMediaDatabase.SHOW).flatMap { owner ->
            selectJobs(database, owner, "$wanted AND $due$scope")
        }
    }

    private fun selectJobs(database: SQLiteDatabase, owner: String, condition: String): List<Job> =
        database.list("""SELECT o.id, o.library_id, o.title, o.year, o.match_state, o.match_source, l.language FROM $owner o
            JOIN library l ON l.id=o.library_id WHERE $condition ORDER BY o.added_at DESC LIMIT 2000""") { c ->
            val id = c.getLong(0)
            Job(owner, id, c.getLong(1), c.getString(2), c.lngOrNull(3)?.toInt(), MatchState.of(c.getString(4)), MatchSource.of(c.getString(5)),
                language(c.getString(6)), MyMediaWriter.externalIds(database, owner, id))
        }

    /** Keep the entry visible for correction until a retry actually succeeds. */
    suspend fun retry(owner: String, id: Long) {
        require(owner == MyMediaDatabase.MOVIE || owner == MyMediaDatabase.SHOW)
        if (!available) throw TmdbFailure.Credentials()
        val job = db.read { selectJobs(it, owner, "o.id=$id AND o.match_source<>'manual' AND o.match_state<>'ignored'").firstOrNull() }
            ?: return
        scrape(job)
    }

    private fun android.database.Cursor.lngOrNull(index: Int): Long? = if (isNull(index)) null else getLong(index)

    private suspend fun scrape(job: Job): MatchState {
        val tv = job.owner == MyMediaDatabase.SHOW
        val tmdbId = job.ids["tmdb"]
            ?: job.ids["imdb"]?.let { tmdb.find(it, "imdb_id", tv) }
            ?: job.ids["tvdb"]?.let { tmdb.find(it, "tvdb_id", tv) }
        if (tmdbId != null) {
            try {
                fetch(job.owner, job.id, tmdbId, job.language, keepLocal = job.source == MatchSource.NFO || job.source == MatchSource.KODI, manual = false)
                return MatchState.MATCHED
            } catch (_: TmdbFailure.NotFound) {
                // An id TMDB no longer knows (merged, deleted, mistyped in an NFO): search by title instead.
            }
        }
        val hits = (if (tv) tmdb.searchShows(job.title, job.year, job.language) else tmdb.searchMovies(job.title, job.year, job.language))
            .ifEmpty { if (job.year != null) (if (tv) tmdb.searchShows(job.title, null, job.language) else tmdb.searchMovies(job.title, null, job.language)) else emptyList() }
        val best = MatchScoring.best(job.title, job.year, hits.map { MatchScoring.Candidate(it.id, listOfNotNull(it.title, it.originalTitle), it.year, it.popularity) })
        return when {
            best == null -> { setState(job, MatchState.UNMATCHED, null); MatchState.UNMATCHED }
            best.second >= MatchScoring.ACCEPT -> {
                fetch(job.owner, job.id, best.first.id, job.language, keepLocal = false, manual = false, score = best.second)
                MatchState.MATCHED
            }
            else -> { setState(job, MatchState.UNCERTAIN, best.second); MatchState.UNCERTAIN }
        }
    }

    private suspend fun setState(job: Job, state: MatchState, score: Int?) = db.write { database ->
        if (MyMediaWriter.manual(database, job.owner, job.id)) return@write
        database.update(job.owner, values("match_state" to state.key, "match_score" to score, "scraped_at" to System.currentTimeMillis(),
            "next_scrape_at" to null, "last_error" to null), "id=? AND match_source<>'manual'", args(job.id))
        if (job.owner == MyMediaDatabase.SHOW) database.update("episode", values("match_state" to state.key), "show_id=? AND match_source<>'nfo'", args(job.id))
    }

    private suspend fun failed(job: Job, error: Exception) = db.write<Unit> { database ->
        if (MyMediaWriter.manual(database, job.owner, job.id)) return@write
        val attempts = (database.longValue("SELECT scrape_attempts FROM ${job.owner} WHERE id=?", args(job.id)) ?: 0L) + 1
        // 15 min, 1 h, 4 h, 16 h, then daily: a temporary failure never hides the entry.
        val pause = minOf(24L * 60, 15L * (1L shl (2 * (attempts - 1).toInt().coerceAtMost(4)))) * 60_000
        database.update(job.owner, values("scrape_attempts" to attempts, "next_scrape_at" to System.currentTimeMillis() + pause,
            "last_error" to (error.message ?: error.javaClass.simpleName).take(200)), "id=?", args(job.id))
    }

    /**
     * Loads TMDB's data for [tmdbId] and applies it. [keepLocal] (NFO, Kodi) only fills gaps;
     * [manual] marks a match the user chose, which later scans and checks keep.
     */
    suspend fun fetch(owner: String, id: Long, tmdbId: String, language: String, keepLocal: Boolean, manual: Boolean, score: Int? = null, replaceMatch: Boolean = false) {
        if (owner == MyMediaDatabase.MOVIE) {
            val body = tmdb.movie(tmdbId, language)
            val meta = movieMetadata(body, language)
            db.write { database ->
                // Merged into another entry or removed meanwhile: nothing to write.
                if (!MyMediaWriter.prepareMatch(database, owner, id, tmdbId, replaceMatch, manual)) return@write
                MyMediaWriter.apply(database, owner, id, meta, overwrite = !keepLocal)
                markMatched(database, owner, id, manual, score)
                MyMediaWatchedMemory.restoreMatched(database, owner, id)
                // A second file of a film already in the library: one entry with two versions.
                if (!manual) MyMediaWriter.mergeDuplicateMovie(database, id)
            }
        } else {
            val body = tmdb.show(tmdbId, language)
            val meta = showMetadata(body, language)
            val exists = db.write { database ->
                if (!MyMediaWriter.prepareMatch(database, owner, id, tmdbId, replaceMatch, manual)) return@write false
                MyMediaWriter.apply(database, owner, id, meta, overwrite = !keepLocal)
                markMatched(database, owner, id, manual, score)
                database.update("episode", values("match_state" to MatchState.MATCHED.key), "show_id=?", args(id))
                MyMediaWatchedMemory.restoreMatched(database, owner, id)
                true
            }
            if (exists) try {
                refreshSeasons(id, tmdbId, language, keepLocal)
            } catch (error: CancellationException) {
                throw error
            } catch (error: java.io.IOException) {
                // The show is already committed. A flaky season endpoint is not a failed match.
                db.write { database ->
                    if (MyMediaWriter.externalIds(database, owner, id)["tmdb"] == tmdbId)
                        database.update("show", values("checked_at" to null), "id=?", args(id))
                }
            }
        }
    }

    private fun markMatched(database: SQLiteDatabase, owner: String, id: Long, manual: Boolean, score: Int?) {
        val source = if (manual) MatchSource.MANUAL else database.first("SELECT match_source FROM $owner WHERE id=?", args(id)) { MatchSource.of(it.getString(0)) }
            ?.takeIf { it == MatchSource.NFO || it == MatchSource.KODI || it == MatchSource.MANUAL } ?: MatchSource.TMDB
        database.update(owner, values("match_state" to MatchState.MATCHED.key, "match_source" to source.key, "match_score" to score,
            "scraped_at" to System.currentTimeMillis(), "scrape_attempts" to 0, "next_scrape_at" to null, "last_error" to null,
            "checked_at" to if (owner == MyMediaDatabase.SHOW) System.currentTimeMillis() else null).also {
            if (owner != MyMediaDatabase.SHOW) it.remove("checked_at")
        }, "id=?", args(id))
    }

    /** Episode titles, plots, dates and stills of the seasons on disk; also seasons' names and posters. */
    suspend fun refreshSeasons(showId: Long, tmdbId: String, language: String, keepLocal: Boolean) {
        val seasons = db.read { database -> database.list("SELECT DISTINCT season_no FROM episode WHERE show_id=?", args(showId)) { it.getInt(0) } }
        for (number in seasons) {
            currentCoroutineContext().ensureActive()
            val body = try { tmdb.season(tmdbId, number, language) } catch (_: TmdbFailure.NotFound) { continue }
            db.write { database ->
                if (MyMediaWriter.externalIds(database, MyMediaDatabase.SHOW, showId)["tmdb"] != tmdbId) return@write
                val seasonId = database.longValue("SELECT id FROM season WHERE show_id=? AND number=?", args(showId, number))
                if (seasonId != null) {
                    MyMediaWriter.apply(database, MyMediaDatabase.SEASON, seasonId, EntryMetadata(
                        title = body.string("name"), summary = body.string("overview"),
                        art = listOfNotNull(TmdbClient.image(body.string("poster_path"), "w500")?.let { ArtRef("poster", "remote", it, provider = "tmdb") }),
                    ), overwrite = !keepLocal)
                }
                body.objects("episodes").forEach { episode ->
                    val number2 = episode.int("episode_number") ?: return@forEach
                    database.list("SELECT id, match_source FROM episode WHERE show_id=? AND season_no=? AND episode_no=?", args(showId, number, number2)) {
                        it.getLong(0) to MatchSource.of(it.getString(1))
                    }.forEach { (episodeId, source) ->
                        val still = TmdbClient.image(episode.string("still_path"), "w300")
                        MyMediaWriter.apply(database, MyMediaDatabase.EPISODE, episodeId, EntryMetadata(
                            title = episode.string("name"), summary = episode.string("overview"), aired = episode.string("air_date"),
                            runtimeSeconds = episode.int("runtime")?.times(60), rating = episode.double("vote_average")?.takeIf { it > 0 },
                            votes = episode.int("vote_count"),
                            credits = (episode.objects("guest_stars").take(10).mapIndexed { i, p -> credit(p, "actor", i) } +
                                episode.objects("crew").filter { it.string("job") == "Director" }.map { credit(it, "director", 0) } +
                                episode.objects("crew").filter { it.string("department") == "Writing" }.take(4).map { credit(it, "writer", 0) })
                                .takeIf { it.isNotEmpty() },
                            ids = listOfNotNull(episode.string("id")?.let { "tmdb" to it }).toMap(),
                            art = listOfNotNull(still?.let { ArtRef("thumb", "remote", it, provider = "tmdb") }),
                        ), overwrite = !keepLocal && source != MatchSource.NFO)
                    }
                }
            }
        }
    }

    // ---- TMDB JSON → EntryMetadata -------------------------------------------------------------

    private fun region(language: String): String = language.substringAfter('-', "").ifEmpty {
        Locale.getDefault().country.ifEmpty { if (language.startsWith("de")) "DE" else "US" }
    }

    fun movieMetadata(body: JsonObject, language: String): EntryMetadata {
        val region = region(language)
        val certification = body.child("release_dates")?.objects("results")?.let { results ->
            (results.firstOrNull { it.string("iso_3166_1") == region } ?: results.firstOrNull { it.string("iso_3166_1") == "US" })
                ?.objects("release_dates")?.mapNotNull { it.string("certification") }?.firstOrNull()
        }
        val credits = body.child("credits")
        val external = body.child("external_ids")
        val collection = body.child("belongs_to_collection")
        val trailer = body.child("videos")?.objects("results")?.firstOrNull { it.string("site") == "YouTube" && it.string("type") == "Trailer" }
            ?.string("key")?.let { "https://www.youtube.com/watch?v=$it" }
        return EntryMetadata(
            title = body.string("title"), originalTitle = body.string("original_title"),
            year = body.string("release_date")?.take(4)?.toIntOrNull(), premiered = body.string("release_date"),
            summary = body.string("overview"), tagline = body.string("tagline"), contentRating = certification,
            studio = body.objects("production_companies").firstOrNull()?.string("name"),
            country = body.objects("production_countries").firstOrNull()?.string("name"),
            runtimeSeconds = body.int("runtime")?.takeIf { it > 0 }?.times(60),
            rating = body.double("vote_average")?.takeIf { it > 0 }, votes = body.int("vote_count"), trailer = trailer,
            genres = body.objects("genres").mapNotNull { it.string("name") },
            credits = credits(credits),
            ids = listOfNotNull(body.string("id")?.let { "tmdb" to it }, (external?.string("imdb_id") ?: body.string("imdb_id"))?.let { "imdb" to it }).toMap(),
            setName = collection?.string("name"), setTmdbId = collection?.string("id"),
            art = artwork(body, language), artChoices = choices(body.child("images")),
        )
    }

    fun showMetadata(body: JsonObject, language: String): EntryMetadata {
        val region = region(language)
        val rating = body.child("content_ratings")?.objects("results")?.let { results ->
            (results.firstOrNull { it.string("iso_3166_1") == region } ?: results.firstOrNull { it.string("iso_3166_1") == "US" })?.string("rating")
        }
        val external = body.child("external_ids")
        return EntryMetadata(
            title = body.string("name"), originalTitle = body.string("original_name"),
            year = body.string("first_air_date")?.take(4)?.toIntOrNull(), premiered = body.string("first_air_date"),
            summary = body.string("overview"), contentRating = rating,
            studio = (body.objects("networks").firstOrNull() ?: body.objects("production_companies").firstOrNull())?.string("name"),
            status = body.string("status"), rating = body.double("vote_average")?.takeIf { it > 0 }, votes = body.int("vote_count"),
            genres = body.objects("genres").mapNotNull { it.string("name") },
            credits = credits(body.child("credits")),
            ids = listOfNotNull(body.string("id")?.let { "tmdb" to it }, external?.string("imdb_id")?.let { "imdb" to it },
                external?.string("tvdb_id")?.let { "tvdb" to it }).toMap(),
            art = artwork(body, language), artChoices = choices(body.child("images")),
        )
    }

    private fun credits(credits: JsonObject?): List<CreditInfo>? {
        credits ?: return null
        val cast = credits.objects("cast").take(20).mapIndexed { index, person -> credit(person, "actor", person.int("order") ?: index) }
        val crew = credits.objects("crew")
        val directors = crew.filter { it.string("job") == "Director" }.map { credit(it, "director", 0) }
        val writers = crew.filter { it.string("department") == "Writing" }.distinctBy { it.string("id") }.take(6).map { credit(it, "writer", 0) }
        return (cast + directors + writers).takeIf { it.isNotEmpty() }
    }

    private fun credit(person: JsonObject, role: String, order: Int) = CreditInfo(
        name = person.string("name").orEmpty(), role = role, character = person.string("character"), order = order,
        thumb = TmdbClient.image(person.string("profile_path"), "w185"), tmdbId = person.string("id"),
    )

    private fun artwork(body: JsonObject, language: String): List<ArtRef> {
        val images = body.child("images")
        val lang = language.substringBefore('-')
        fun pick(list: List<JsonObject>, preferText: Boolean): JsonObject? = list.sortedWith(compareByDescending<JsonObject> {
            val l = it.string("iso_639_1")
            when { l == lang -> 3; l == "en" -> 2; l == null && !preferText -> 2; l == null -> 1; else -> 0 }
        }.thenByDescending { it.double("vote_average") ?: 0.0 }).firstOrNull()
        val poster = pick(images?.objects("posters").orEmpty(), true)?.string("file_path") ?: body.string("poster_path")
        val backdrop = images?.objects("backdrops").orEmpty().sortedWith(compareByDescending<JsonObject> { it.string("iso_639_1") == null }
            .thenByDescending { it.double("vote_average") ?: 0.0 }).firstOrNull()?.string("file_path") ?: body.string("backdrop_path")
        val logo = pick(images?.objects("logos").orEmpty().filter { it.string("iso_639_1") != null }, true)?.string("file_path")
        return listOfNotNull(
            TmdbClient.image(poster, "w500")?.let { ArtRef("poster", "remote", it, provider = "tmdb") },
            TmdbClient.image(backdrop, "w1280")?.let { ArtRef("backdrop", "remote", it, provider = "tmdb") },
            TmdbClient.image(logo, "w500")?.let { ArtRef("logo", "remote", it, provider = "tmdb") },
        )
    }

    /** Alternatives for the edit dialog (plan section 12): posters and backdrops TMDB knows. */
    fun choices(images: JsonObject?): List<ArtChoiceInfo> {
        images ?: return emptyList()
        fun list(key: String, kind: String, size: String) = images.objects(key).take(30).mapNotNull { image ->
            val path = image.string("file_path") ?: return@mapNotNull null
            ArtChoiceInfo(kind, TmdbClient.image(path, size)!!, TmdbClient.image(path, "w342"), "tmdb", image.string("iso_639_1"),
                image.int("width"), image.int("height"), image.double("vote_average"))
        }
        return list("posters", "poster", "w500") + list("backdrops", "backdrop", "w1280") + list("logos", "logo", "w500")
    }

    companion object {
        /** TMDB language of a library: its own, else the app's language. */
        fun language(libraryLanguage: String?): String {
            libraryLanguage?.takeIf { it.isNotBlank() }?.let { return it }
            val locale = Locale.getDefault()
            return if (locale.country.isNotEmpty()) "${locale.language}-${locale.country}" else locale.language.ifEmpty { "en" }
        }

        fun libraryTypeOf(owner: String): LibraryType = if (owner == MyMediaDatabase.SHOW) LibraryType.SHOWS else LibraryType.MOVIES
    }
}

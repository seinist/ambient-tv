package com.ambient.tv.data.mymedia.maintenance

import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileListing
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.mymedia.LibraryRoot
import com.ambient.tv.data.mymedia.MatchSource
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaLibraries
import com.ambient.tv.data.mymedia.MyMediaRemoval
import com.ambient.tv.data.mymedia.MyMediaSettings
import com.ambient.tv.data.mymedia.MyMediaWriter
import com.ambient.tv.data.mymedia.args
import com.ambient.tv.data.mymedia.artwork.MyMediaArtworkImporter
import com.ambient.tv.data.mymedia.list
import com.ambient.tv.data.mymedia.longValue
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import com.ambient.tv.data.mymedia.scrape.MyMediaScraper
import com.ambient.tv.data.mymedia.scrape.TmdbFailure
import com.ambient.tv.data.mymedia.values
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

/**
 * The metadata check (plan section 9): running shows are looked at again from time to time (new
 * episodes, dates, titles), recognized entries without a poster or text are asked for again with
 * a growing pause. Locked fields and chosen pictures stay as they are.
 */
@Singleton
class MetadataChecker @Inject constructor(
    private val db: MyMediaDatabase,
    private val scraper: MyMediaScraper,
) {
    suspend fun run(runningShows: Boolean, missing: Boolean): Int {
        val now = System.currentTimeMillis()
        data class Target(val owner: String, val id: Long, val tmdb: String, val language: String?, val source: MatchSource,
                          val attempts: Long = 0, val gapFill: Boolean = false)
        val targets = db.read { database ->
            val out = mutableListOf<Target>()
            if (runningShows) out += database.list("""SELECT s.id, e.value, l.language, s.match_source FROM show s JOIN library l ON l.id=s.library_id
                JOIN external_id e ON e.owner_type='show' AND e.owner_id=s.id AND e.provider='tmdb'
                WHERE s.match_state='matched' AND (s.status IS NULL OR s.status IN ('Returning Series','In Production','Planned','Pilot'))
                AND (s.checked_at IS NULL OR s.checked_at<?) LIMIT 200""", args(now - RUNNING_INTERVAL_MS)) {
                Target(MyMediaDatabase.SHOW, it.getLong(0), it.getString(1), it.getString(2), MatchSource.of(it.getString(3)))
            }
            if (missing) listOf(MyMediaDatabase.MOVIE, MyMediaDatabase.SHOW).forEach { owner ->
                out += database.list("""SELECT o.id, e.value, l.language, o.match_source, o.scrape_attempts FROM $owner o JOIN library l ON l.id=o.library_id
                    JOIN external_id e ON e.owner_type='$owner' AND e.owner_id=o.id AND e.provider='tmdb'
                    WHERE o.match_state='matched' AND o.scrape_attempts<$MAX_ATTEMPTS AND (o.next_scrape_at IS NULL OR o.next_scrape_at<=?)
                    AND (o.summary IS NULL OR NOT EXISTS(SELECT 1 FROM artwork a WHERE a.owner_type='$owner' AND a.owner_id=o.id AND a.kind='poster'))
                    AND (o.scraped_at IS NULL OR o.scraped_at<?) LIMIT 200""", args(now, now - MISSING_INTERVAL_MS)) {
                    Target(owner, it.getLong(0), it.getString(1), it.getString(2), MatchSource.of(it.getString(3)), it.getLong(4), gapFill = true)
                }
            }
            out.distinctBy { it.owner to it.id }
        }
        var done = 0
        for (target in targets) {
            currentCoroutineContext().ensureActive()
            try {
                scraper.fetch(target.owner, target.id, target.tmdb, MyMediaScraper.language(target.language),
                    keepLocal = target.source != MatchSource.TMDB, manual = target.source == MatchSource.MANUAL)
                // TMDB answered but may simply have no poster or text: count the try, so it stops after a few.
                if (target.gapFill) db.write { database ->
                    database.update(target.owner, values("scrape_attempts" to target.attempts + 1,
                        "next_scrape_at" to System.currentTimeMillis() + (target.attempts + 1) * MISSING_INTERVAL_MS), "id=?", args(target.id))
                }
                done++
            } catch (error: CancellationException) {
                throw error
            } catch (error: TmdbFailure.Credentials) {
                return done
            } catch (error: Exception) {
                Timber.tag("mymedia").i(error, "Metadata check failed")
                db.write { database ->
                    val attempts = (database.longValue("SELECT scrape_attempts FROM ${target.owner} WHERE id=?", args(target.id)) ?: 0L) + 1
                    database.update(target.owner, values("scrape_attempts" to attempts,
                        "next_scrape_at" to System.currentTimeMillis() + attempts * attempts * 3_600_000L), "id=?", args(target.id))
                    if (target.owner == MyMediaDatabase.SHOW) database.update("show", values("checked_at" to System.currentTimeMillis()), "id=?", args(target.id))
                }
            }
        }
        return done
    }

    private companion object {
        const val RUNNING_INTERVAL_MS = 3L * 24 * 3_600_000
        const val MISSING_INTERVAL_MS = 24L * 3_600_000
        const val MAX_ATTEMPTS = 6
    }
}

/**
 * The cleanup (plan section 10), only by hand and only after a preview: files the scans marked
 * missing are looked up once more; what is really gone is removed with everything that hangs on
 * it. Folders whose source is offline or implausible are skipped and named in the preview.
 */
@Singleton
class LibraryCleaner @Inject constructor(
    private val db: MyMediaDatabase,
    private val libraries: MyMediaLibraries,
    private val files: FileStore,
    private val access: FileAccess,
    private val artwork: MyMediaArtworkImporter,
    private val store: com.ambient.tv.data.mymedia.artwork.ArtworkStore,
    private val settings: MyMediaSettings,
) {
    data class Preview(
        val movies: List<String>,
        val episodes: List<String>,
        val tracks: List<String>,
        val skippedRoots: List<String>,
        val returned: Int,
        internal val fileIds: Map<Long, List<Long>>,
        val freedArtworkBytes: Long,
    ) {
        val empty: Boolean get() = movies.isEmpty() && episodes.isEmpty() && tracks.isEmpty()
    }

    suspend fun preview(): Preview = inspect(null)

    private suspend fun inspect(allowed: Set<Long>?): Preview {
        val gone = HashMap<Long, MutableList<Long>>()
        val skipped = mutableListOf<String>()
        var returned = 0
        for (library in libraries.libraries()) {
            for (root in library.roots) {
                currentCoroutineContext().ensureActive()
                val label = "${library.name} · ${root.path.ifEmpty { "/" }}"
                val source = files.sources().firstOrNull { it.id == root.sourceId }
                if (source == null) { skipped += label; continue }
                val missing = db.read { database ->
                    database.list("SELECT id, path FROM media_file WHERE root_id=? AND state='missing'", args(root.id)) { it.getLong(0) to it.getString(1) }
                }
                val candidates = if (allowed == null) missing else missing.filter { it.first in allowed }
                if (candidates.isEmpty()) continue
                val rootListing = try { access.prepare(source); access.list(source, root.path, limit = 50) { true } } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
                if (rootListing == null || rootListing.entries.isEmpty()) { skipped += label; continue }
                val confirmed = mutableListOf<Long>()
                val listings = HashMap<String, Set<String>?>()
                for ((id, path) in candidates) {
                    currentCoroutineContext().ensureActive()
                    when (stillThere(source, root, path, listings)) {
                        true -> { db.write { it.update("media_file", values("state" to "present", "missing_since" to null), "id=?", args(id)) }; returned++ }
                        false -> confirmed += id
                        null -> if (label !in skipped) skipped += label
                    }
                }
                if (confirmed.isNotEmpty()) gone.getOrPut(library.id) { mutableListOf() } += confirmed
            }
        }
        val all = gone.values.flatten()
        val (movies, episodes, tracks, bytes) = db.read { database -> describe(database, all) }
        return Preview(movies, episodes, tracks, skipped, returned, gone, bytes)
    }

    /** True: there; false: really gone (its folder lists without it); null: could not tell. */
    private suspend fun stillThere(source: FileSource, root: LibraryRoot, path: String, cache: HashMap<String, Set<String>?>): Boolean? {
        val parent = MyMediaScanner.parentOf(path, root.path)
        val names = cache.getOrPut(parent) { listNames(source, parent) }
        if (names != null) return path in names
        // The folder itself may be gone: its parent then lists without it.
        if (parent == root.path) return null
        val grandparent = MyMediaScanner.parentOf(parent, root.path)
        val above = cache.getOrPut(grandparent) { listNames(source, grandparent) } ?: return null
        return if (parent in above) null else false
    }

    private suspend fun listNames(source: FileSource, folder: String): Set<String>? = try {
        completePaths(access.list(source, folder, limit = 20_000) { true })
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    internal companion object {
        // A truncated directory cannot establish absence. Compare source paths, including SAF
        // document ids, rather than display names (which need not be unique).
        fun completePaths(listing: FileListing): Set<String>? =
            if (listing.more) null else listing.entries.mapTo(hashSetOf()) { it.path }
    }

    private data class Description(val movies: List<String>, val episodes: List<String>, val tracks: List<String>, val bytes: Long)

    private fun describe(database: android.database.sqlite.SQLiteDatabase, fileIds: List<Long>): Description {
        if (fileIds.isEmpty()) return Description(emptyList(), emptyList(), emptyList(), 0)
        val movies = mutableListOf<String>(); val episodes = mutableListOf<String>(); val tracks = mutableListOf<String>()
        var bytes = 0L
        // A stack can straddle two chunks. Count its remaining files across the whole
        // selection, and show individual filenames when only a version or part is going.
        data class MovieFile(val id: Long, val name: String, val extra: Boolean)
        val selected = fileIds.toHashSet()
        val affected = linkedSetOf<Long>()
        fileIds.chunked(400).forEach { chunk ->
            affected += database.list("SELECT DISTINCT movie_id FROM movie_file WHERE file_id IN (${chunk.joinToString(",")})") { it.getLong(0) }
        }
        affected.chunked(400).forEach { chunk ->
            database.list("""SELECT m.id, m.title, m.year, f.id, f.name, mf.role FROM movie m
                JOIN movie_file mf ON mf.movie_id=m.id JOIN media_file f ON f.id=mf.file_id
                WHERE m.id IN (${chunk.joinToString(",")})""") {
                val title = if (it.isNull(2)) it.getString(1) else "${it.getString(1)} (${it.getInt(2)})"
                Triple(it.getLong(0), title, MovieFile(it.getLong(3), it.getString(4), it.getString(5) == "extra"))
            }.groupBy { it.first }.forEach { (id, rows) ->
                val title = rows.first().second
                if (rows.all { it.third.extra || it.third.id in selected }) {
                    movies += title
                    bytes += storedBytes(database, MyMediaDatabase.MOVIE, id)
                } else {
                    rows.filter { it.third.id in selected }.forEach { movies += "$title · ${it.third.name}" }
                }
            }
        }
        fileIds.chunked(400).forEach { chunk ->
            val inList = chunk.joinToString(",")
            database.list("""SELECT e.id, s.title, e.season_no, e.episode_no, e.title FROM episode e JOIN show s ON s.id=e.show_id WHERE e.file_id IN ($inList)
                ORDER BY s.title, e.season_no, e.episode_no""") {
                listOf(it.getString(1), it.getInt(2).toString(), it.getInt(3).toString(), it.getString(4)) to it.getLong(0)
            }.forEach { (row, id) ->
                episodes += "${row[0]} · S${row[1].padStart(2, '0')}E${row[2].padStart(2, '0')}" + (row[3]?.let { " · $it" } ?: "")
                bytes += storedBytes(database, MyMediaDatabase.EPISODE, id)
            }
            database.list("SELECT t.title FROM track t WHERE t.file_id IN ($inList)") { it.getString(0) }.forEach { tracks += it }
        }
        return Description(movies, episodes, tracks, bytes)
    }

    private fun storedBytes(database: android.database.sqlite.SQLiteDatabase, owner: String, id: Long): Long =
        database.list("SELECT ref FROM artwork WHERE owner_type=? AND owner_id=? AND ref_type='stored'", args(owner, id)) { it.getString(0) }
            .sumOf { name -> store.file(name).length() }

    /** Deletes what the preview listed (plan section 10 step 4) and shrinks the database. */
    suspend fun clean(preview: Preview): Int {
        // The NAS can go offline or a file can return while the dialog is open, even
        // without an intervening scan. Never expand the user's confirmed selection.
        val confirmed = inspect(preview.fileIds.values.flatten().toSet())
        if (confirmed.fileIds.isEmpty()) return 0
        var removed = 0
        db.write { database ->
            confirmed.fileIds.forEach { (libraryId, listed) ->
                // A file a scan found again since the preview stays.
                val ids = listed.chunked(400).flatMap { chunk ->
                    database.list("SELECT id FROM media_file WHERE state='missing' AND id IN (${chunk.joinToString(",")})") { it.getLong(0) }
                }
                MyMediaRemoval.removeFiles(database, libraryId, ids, rememberWatched = settings.rememberWatched)
                removed += ids.size
            }
            MyMediaRemoval.removeEmptyContainers(database)
        }
        artwork.prune()
        db.vacuum()
        return removed
    }
}

/** Refreshes [MyMediaWriter.refreshSearchText] for every entry, e.g. after a big import. */
internal suspend fun MyMediaDatabase.refreshAllSearchText() = write { database ->
    listOf(MyMediaDatabase.MOVIE, MyMediaDatabase.SHOW).forEach { owner ->
        database.list("SELECT id FROM $owner") { it.getLong(0) }.forEach { MyMediaWriter.refreshSearchText(database, owner, it) }
    }
}

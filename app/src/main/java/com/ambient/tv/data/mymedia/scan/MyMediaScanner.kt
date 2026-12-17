package com.ambient.tv.data.mymedia.scan

import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileKinds
import com.ambient.tv.data.files.FilePaths
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.files.GameScanFileSession
import com.ambient.tv.data.files.SidecarSubtitles
import com.ambient.tv.data.mymedia.ArtRef
import com.ambient.tv.data.mymedia.CreditInfo
import com.ambient.tv.data.mymedia.EntryMetadata
import com.ambient.tv.data.mymedia.Library
import com.ambient.tv.data.mymedia.LibraryRoot
import com.ambient.tv.data.mymedia.LibraryType
import com.ambient.tv.data.mymedia.MatchSource
import com.ambient.tv.data.mymedia.MatchState
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaDates
import com.ambient.tv.data.mymedia.MyMediaWatchedMemory
import com.ambient.tv.data.mymedia.MyMediaWriter
import com.ambient.tv.data.mymedia.RootScanResult
import com.ambient.tv.data.mymedia.ScanSummary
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber

/**
 * Reads library folders into `my_media.db` (plan section 5). A scan compares the listing with
 * what is known by `(source, path)`: new files become entries, changed ones are re-read, moved or
 * renamed ones keep everything, and missing ones are only marked — a scan never deletes.
 *
 * A folder whose source cannot be reached, that lists nothing although files are known, or where
 * too many known files are gone at once ([SourcePresenceRules]) is skipped without any change.
 */
@Singleton
class MyMediaScanner @Inject constructor(
    private val db: MyMediaDatabase,
    private val store: FileStore,
    private val access: FileAccess,
) {
    data class Progress(val libraryName: String, val folder: String, val listedFolders: Int, val foundFiles: Int, val processed: Int, val total: Int)

    /** Extra information about a file kept with it: subtitles next to it, stream facts from Kodi. */
    @Serializable
    data class FileFacts(val subtitles: List<String> = emptyList(), val streams: StreamFacts? = null)

    @Serializable
    data class StreamFacts(
        val videoCodec: String? = null, val width: Int? = null, val height: Int? = null, val aspect: Double? = null,
        val audioCodec: String? = null, val audioChannels: Int? = null, val audioLanguages: List<String> = emptyList(),
        val subtitleLanguages: List<String> = emptyList(), val durationSeconds: Int? = null, val hdr: String? = null,
    )

    private class Walk(
        val folders: Map<String, List<FileEntry>>,
        val failed: Set<String>,
        val rootListed: Boolean,
    )

    private data class KnownFile(val id: Long, val path: String, val name: String, val size: Long, val mtime: Long, val present: Boolean)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun encodeFacts(facts: FileFacts): String? = if (facts.subtitles.isEmpty() && facts.streams == null) null else json.encodeToString(facts)
    fun decodeFacts(text: String?): FileFacts = text?.let { runCatching { json.decodeFromString<FileFacts>(it) }.getOrNull() } ?: FileFacts()

    /**
     * Scans one folder of [library]. [manual] may wake a sleeping NAS; automatic triggers only
     * scan what answers. Returns the folder's result and what changed.
     */
    suspend fun scanRoot(library: Library, root: LibraryRoot, manual: Boolean, onProgress: (Progress) -> Unit = {}): Pair<RootScanResult, ScanSummary> {
        val source = store.sources().firstOrNull { it.id == root.sourceId }
            ?: return finish(root, RootScanResult.SOURCE_REMOVED, ScanSummary(skippedRoots = 1))
        val kind = when (library.type) {
            LibraryType.MOVIES -> ExtrasFilter.Kind.MOVIE
            LibraryType.SHOWS -> ExtrasFilter.Kind.SHOW
            LibraryType.MUSIC -> ExtrasFilter.Kind.MUSIC
        }
        val nested = otherRoots(root)
        val walk = try {
            if (!manual) kotlinx.coroutines.withContext(com.ambient.tv.data.browse.PlaybackAccessProbe) { access.prepare(source) }
            else access.prepare(source)
            walk(library, root, source, kind, nested, onProgress)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.tag("mymedia").i(error, "Library folder %s not reachable", root.id)
            return finish(root, RootScanResult.OFFLINE, ScanSummary(skippedRoots = 1))
        }
        if (!walk.rootListed) return finish(root, RootScanResult.OFFLINE, ScanSummary(skippedRoots = 1))

        val media: (FileEntry) -> Boolean = if (library.type == LibraryType.MUSIC) ::isAudio else ::isVideo
        val found = linkedMapOf<String, FileEntry>()
        walk.folders.forEach { (_, entries) ->
            entries.filter { !it.directory && media(it) }.forEach { entry ->
                val relative = relative(root.path, entry.path)
                if (!ExtrasFilter.excluded(relative, kind)) found[entry.path] = entry
            }
        }
        // Kodi can link extras even in folders excluded from the walk. They are neither
        // missing movies nor candidates for matching a moved or renamed main feature.
        val known = db.read { database ->
            val extras: Set<String> = if (library.type != LibraryType.MOVIES) emptySet() else database.list("""
                SELECT f.path FROM media_file f JOIN movie_file mf ON mf.file_id=f.id
                WHERE f.root_id=? AND mf.role='extra' AND NOT EXISTS
                  (SELECT 1 FROM movie_file other WHERE other.file_id=f.id AND other.role<>'extra')
            """, args(root.id)) { it.getString(0) }.toHashSet()
            extras.forEach { found.remove(it) }
            database.list("SELECT id, path, name, size, mtime, state FROM media_file WHERE root_id=?", args(root.id)) {
                KnownFile(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), it.getString(5) == "present")
            }.filterNot { it.path in extras }
        }.associateBy { it.path }
        val failedPrefixes = walk.failed
        fun underFailed(path: String) = failedPrefixes.any { prefix -> path == prefix || isBelow(prefix, path) }

        val newEntries = found.values.filter { it.path !in known }.toMutableList()
        val gone = known.values.filter { it.present && it.path !in found && !underFailed(it.path) }.toMutableList()
        val returned = known.values.filter { !it.present && it.path in found }
        // Files known without size (a Kodi import) take the listing's size and date without being "changed".
        val adopted = known.values.filter { it.present && it.size == 0L && found[it.path] != null }
        val changed = known.values.filter { it.present && it.size > 0L && found[it.path]?.let { f -> f.size != it.size || (f.modified != 0L && f.modified != it.mtime) } == true }

        // Moved or renamed: same name and size, or same size alone when that is unambiguous.
        val moves = mutableListOf<Pair<KnownFile, FileEntry>>()
        for (old in gone.toList()) {
            if (old.size == 0L) continue
            val byName = newEntries.filter { it.name == old.name && it.size == old.size }
            val candidate = byName.singleOrNull()?.takeIf { gone.count { it.name == old.name && it.size == old.size } == 1 }
                ?: newEntries.filter { it.size == old.size && it.size > MIN_SIZE_FOR_SIZE_MATCH }.singleOrNull()
                    ?.takeIf { candidate -> gone.count { it.size == candidate.size } == 1 }
            if (candidate != null) {
                moves += old to candidate
                gone.remove(old)
                newEntries.remove(candidate)
            }
        }

        val presentKnown = known.values.count { it.present }
        val verdict = SourcePresenceRules.verdict(presentKnown, gone.size, found.isNotEmpty() || walk.folders.size > 1)
        val markMissing = verdict == SourcePresenceRules.Verdict.PRESENT
        val result = when (verdict) {
            SourcePresenceRules.Verdict.PRESENT -> RootScanResult.OK
            SourcePresenceRules.Verdict.EMPTY -> RootScanResult.EMPTY
            SourcePresenceRules.Verdict.TOO_MANY_MISSING -> RootScanResult.TOO_MANY_MISSING
        }
        val now = System.currentTimeMillis()
        val subtitlesOf = subtitleIndex(walk.folders)
        val changedIds = changed.mapTo(hashSetOf()) { it.id }

        // Bookkeeping of existing files in one transaction.
        db.write { database ->
            moves.forEach { (old, entry) ->
                database.update("media_file", values("path" to entry.path, "name" to entry.name, "size" to entry.size,
                    "mtime" to entry.modified, "state" to "present", "missing_since" to null,
                    "stream_json" to encodeFacts(FileFacts(subtitles = subtitlesOf(entry)))), "id=?", args(old.id))
            }
            returned.forEach { old ->
                val entry = found.getValue(old.path)
                database.update("media_file", values("state" to "present", "missing_since" to null, "size" to entry.size,
                    "mtime" to entry.modified), "id=?", args(old.id))
            }
            adopted.forEach { old ->
                val entry = found.getValue(old.path)
                database.update("media_file", values("size" to entry.size, "mtime" to entry.modified), "id=?", args(old.id))
            }
            changed.forEach { old ->
                val entry = found.getValue(old.path)
                val facts = decodeFacts(database.first("SELECT stream_json FROM media_file WHERE id=?", args(old.id)) { it.getString(0) })
                database.update("media_file", values("size" to entry.size, "mtime" to entry.modified,
                    "stream_json" to encodeFacts(facts.copy(streams = null, subtitles = subtitlesOf(entry)))), "id=?", args(old.id))
            }
            if (markMissing) gone.forEach { old ->
                database.update("media_file", values("state" to "missing", "missing_since" to now), "id=? AND state='present'", args(old.id))
            }
            // Subtitles that appeared or went next to unchanged files.
            found.values.forEach { entry ->
                val id = known[entry.path]?.id ?: return@forEach
                if (id in changedIds) return@forEach
                val current = database.first("SELECT stream_json FROM media_file WHERE id=?", args(id)) { it.getString(0) }
                val facts = decodeFacts(current)
                val subs = subtitlesOf(entry)
                if (facts.subtitles != subs) database.update("media_file", values("stream_json" to encodeFacts(facts.copy(subtitles = subs))), "id=?", args(id))
            }
        }

        var added = 0
        val total = newEntries.size
        var processed = 0
        val report = { onProgress(Progress(library.name, displayFolder(source, root.path), walk.folders.size, found.size, processed, total)) }
        report()
        when (library.type) {
            LibraryType.MOVIES -> {
                val groups = movieGroups(root, newEntries, walk.folders, kind)
                for (group in groups) {
                    currentCoroutineContext().ensureActive()
                    added += addMovie(library, root, source, group, subtitlesOf, now)
                    processed += group.files.size
                    report()
                }
            }
            LibraryType.SHOWS -> {
                for (entry in newEntries.sortedBy { it.path }) {
                    currentCoroutineContext().ensureActive()
                    added += addEpisodeFile(library, root, source, entry, walk.folders, subtitlesOf, now)
                    processed++
                    if (processed % 10 == 0 || processed == total) report()
                }
            }
            LibraryType.MUSIC -> {
                added += MyMediaMusicScanner.addTracks(db, access, library, root, source, newEntries, walk.folders, now) { done ->
                    processed = done; report()
                }
            }
        }
        val summary = ScanSummary(added = added, changed = changed.size, moved = moves.size,
            missing = if (markMissing) gone.size else 0, returned = returned.size, skippedRoots = if (result == RootScanResult.OK) 0 else 1)
        return finish(root, result, summary)
    }

    private suspend fun finish(root: LibraryRoot, result: RootScanResult, summary: ScanSummary): Pair<RootScanResult, ScanSummary> {
        db.write { it.update("library_root", values("last_scan_at" to System.currentTimeMillis(), "last_scan_result" to result.key), "id=?", args(root.id)) }
        return result to summary
    }

    /** Folders of other libraries below this one: they belong to their own library. */
    private suspend fun otherRoots(root: LibraryRoot): Set<String> = db.read { database ->
        database.list("SELECT path FROM library_root WHERE source_id=? AND id<>?", args(root.sourceId, root.id)) { it.getString(0) }
            .filter { it != root.path && isBelow(root.path, it) }.toSet()
    }

    private suspend fun walk(library: Library, root: LibraryRoot, source: FileSource, kind: ExtrasFilter.Kind,
                             nested: Set<String>, onProgress: (Progress) -> Unit): Walk {
        val folders = linkedMapOf<String, List<FileEntry>>()
        val failed = mutableSetOf<String>()
        val excluded = root.excluded.map { it.trim('/') }.filter(String::isNotEmpty)
        val accept: (FileEntry) -> Boolean = { entry -> isVideo(entry) || isAudio(entry) || isSidecar(entry) }
        var rootListed = false
        val session: GameScanFileSession = access.gameScanSession(source)
        session.use { scan ->
            val queue = ArrayDeque<Pair<String, Int>>()
            queue += root.path to 0
            while (queue.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val (path, depth) = queue.removeFirst()
                val listing = try {
                    scan.list(path, limit = FOLDER_LIMIT, accept = accept)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (path == root.path) throw error
                    Timber.tag("mymedia").i(error, "Folder not listed")
                    failed += path
                    continue
                }
                if (path == root.path) rootListed = true
                if (listing.more) failed += path // Only part of the folder: nothing below it is marked missing.
                folders[path] = listing.entries
                if (depth >= MAX_DEPTH) {
                    failed += listing.entries.filter { it.directory }.map { it.path }
                    continue
                }
                listing.entries.filter { it.directory }.forEach { dir ->
                    val relative = relative(root.path, dir.path)
                    if (ExtrasFilter.skipFolder(dir.name, kind)) return@forEach
                    if (dir.path in nested) return@forEach
                    if (excluded.any { relative == it || relative.startsWith("$it/") }) return@forEach
                    queue += dir.path to depth + 1
                }
                if (folders.size % 25 == 0) onProgress(Progress(library.name, displayFolder(source, path), folders.size, 0, 0, 0))
                if (folders.size >= MAX_FOLDERS) { failed += queue.map { it.first }; break }
            }
        }
        return Walk(folders, failed, rootListed)
    }

    // ---- movies -------------------------------------------------------------------------------

    private class MovieGroup(val folder: String, val folderName: String, val files: List<FileEntry>, val stack: FileNameParser.StackPart?, val siblings: List<FileEntry>, val singleMovieFolder: Boolean)

    private fun movieGroups(root: LibraryRoot, entries: List<FileEntry>, folders: Map<String, List<FileEntry>>, kind: ExtrasFilter.Kind): List<MovieGroup> {
        val byFolder = entries.groupBy { parentOf(it.path, root.path) }
        val out = mutableListOf<MovieGroup>()
        for ((folder, files) in byFolder) {
            val siblings = folders[folder].orEmpty()
            val videosInFolder = siblings.filter { !it.directory && isVideo(it) && !ExtrasFilter.excluded(relative(root.path, it.path), kind) }
            val stacks = files.mapNotNull { file -> FileNameParser.stack(file.name)?.let { file to it } }
                .groupBy { it.second.key }.filterValues { group -> group.size >= 2 }
            val stacked = stacks.values.flatten().map { it.first }.toSet()
            val movieCount = stacks.size + videosInFolder.count { it !in stacked }
            val folderName = if (folder == root.path) lastSegment(root.path) else lastSegment(folder)
            stacks.values.forEach { group ->
                val sorted = group.sortedBy { it.second.part }
                out += MovieGroup(folder, folderName, sorted.map { it.first }, sorted.first().second, siblings, movieCount <= 1 && folder != root.path)
            }
            files.filter { it !in stacked }.forEach { file ->
                out += MovieGroup(folder, folderName, listOf(file), null, siblings, movieCount <= 1 && folder != root.path)
            }
        }
        return out
    }

    private suspend fun addMovie(library: Library, root: LibraryRoot, source: FileSource, group: MovieGroup,
                                 subtitlesOf: (FileEntry) -> List<String>, now: Long): Int {
        val main = group.files.first()
        val base = FileNameParser.removeExtension(main.name)
        val stackBase = group.stack?.title?.trimEnd(' ', '.', '_', '-')
        val nfoEntry = sibling(group.siblings, "$base.nfo") ?: stackBase?.let { sibling(group.siblings, "$it.nfo") }
            ?: if (group.singleMovieFolder) sibling(group.siblings, "movie.nfo") else null
        val nfo = nfoEntry?.let { readNfo(source, it) }
        val guess = FileNameParser.movie(main.name, group.folderName.takeIf { group.singleMovieFolder || FileNameParser.removeExtension(main.name).lowercase(Locale.ROOT) in setOf("movie", "video_ts", "index") }, group.stack)
        val movieNfo = nfo?.first?.takeIf { it.kind == NfoReader.Kind.MOVIE }
        val ids = guess.ids + (nfo?.ids ?: emptyMap())
        val useNfo = library.preferLocal && movieNfo?.identifies == true
        val art = sidecarArt(group.siblings, listOfNotNull(base, stackBase), group.singleMovieFolder, MOVIE_ART) +
            (if (library.preferLocal) nfoArt(movieNfo) else emptyList())
        val meta = if (useNfo) metadataOf(movieNfo!!) else EntryMetadata(title = guess.title, year = guess.year)
        val state = when {
            useNfo -> MatchState.MATCHED
            ids.isNotEmpty() -> MatchState.MATCHED
            else -> MatchState.PENDING
        }
        val sourceKey = when {
            useNfo -> MatchSource.NFO
            else -> MatchSource.FILENAME
        }
        return db.write { database ->
            val fileIds = group.files.map { insertFile(database, root, it, subtitlesOf(it), now) }
            if (fileIds.any { it == null }) return@write 0
            // Another file of a known title: a further version (plan section 4).
            val existing = MyMediaWriter.findByExternalId(database, MyMediaDatabase.MOVIE, library.id, ids)
            if (existing != null && group.files.size == 1) {
                database.insertWithOnConflict("movie_file", null, values("movie_id" to existing, "file_id" to fileIds.first(),
                    "role" to "version", "part" to 1, "label" to FileNameParser.removeExtension(main.name)), SQLiteDatabase.CONFLICT_IGNORE)
                return@write 0
            }
            val movieId = database.insert("movie", null, values("library_id" to library.id, "title" to (meta.title ?: guess.title),
                "year" to (meta.year ?: guess.year), "match_state" to state.key, "match_source" to sourceKey.key,
                "added_at" to (main.modified.takeIf { it in 1..now } ?: now), "updated_at" to now))
            group.files.forEachIndexed { index, _ ->
                database.insert("movie_file", null, values("movie_id" to movieId, "file_id" to fileIds[index],
                    "role" to if (group.files.size > 1) "part" else "default", "part" to (index + 1)))
            }
            MyMediaWriter.apply(database, MyMediaDatabase.MOVIE, movieId, meta.copy(ids = ids, art = art), overwrite = true, now = now)
            if (useNfo) applyNfoPlayState(database, MyMediaDatabase.MOVIE, movieId, movieNfo!!)
            MyMediaWatchedMemory.restore(database, MyMediaDatabase.MOVIE, movieId, ids)
            1
        }
    }

    // ---- shows --------------------------------------------------------------------------------

    private suspend fun addEpisodeFile(library: Library, root: LibraryRoot, source: FileSource, entry: FileEntry,
                                       folders: Map<String, List<FileEntry>>, subtitlesOf: (FileEntry) -> List<String>, now: Long): Int {
        val relative = relative(root.path, entry.path)
        val segments = relative.split('/')
        val showFolder: String = if (root.singleShow) root.path else {
            if (segments.size < 2) return 0 // A file directly in a folder of shows belongs to no show.
            child(root.path, segments.first(), folders)
        }
        val showFolderName = if (root.singleShow) lastSegment(root.path) else segments.first()
        val withinShow = if (root.singleShow) segments else segments.drop(1)
        val guess = FileNameParser.episode(relative)
        val folderSeason = withinShow.dropLast(1).asReversed().firstNotNullOfOrNull { FileNameParser.seasonOfFolder(it) }
        val folder = parentOf(entry.path, root.path)
        val siblings = folders[folder].orEmpty()
        val base = FileNameParser.removeExtension(entry.name)
        val episodeNfo = sibling(siblings, "$base.nfo")?.let { readNfo(source, it) }
            ?.entries?.filter { it.kind == NfoReader.Kind.EPISODE }.orEmpty()
        if (guess == null && episodeNfo.isEmpty()) return 0
        val showSiblings = folders[showFolder].orEmpty()

        val existingShowId = db.read { database ->
            database.longValue("SELECT show_id FROM show_folder WHERE source_id=? AND path=?", args(root.sourceId, showFolder))
        }
        val showNfo = if (existingShowId == null) sibling(showSiblings, "tvshow.nfo")?.let { readNfo(source, it) } else null
        val showGuess = FileNameParser.show(showFolderName)
        val tvshow = showNfo?.first?.takeIf { it.kind == NfoReader.Kind.SHOW }
        val showIds = showGuess.ids + (showNfo?.ids ?: emptyMap())
        val useShowNfo = library.preferLocal && tvshow?.identifies == true
        val showArt = if (existingShowId == null) sidecarArt(showSiblings, emptyList(), true, SHOW_ART) +
            seasonFolderArt(showSiblings) + (if (library.preferLocal) nfoArt(tvshow) else emptyList()) else emptyList()
        val thumb = sidecarArt(siblings, listOf(base), false, EPISODE_ART)
        val seasonArt = if (folder != showFolder) sidecarArt(siblings, emptyList(), true, SEASON_FOLDER_ART) else emptyList()

        return db.write { database ->
            val fileId = insertFile(database, root, entry, subtitlesOf(entry), now) ?: return@write 0
            val showId = existingShowId ?: run {
                val byId = MyMediaWriter.findByExternalId(database, MyMediaDatabase.SHOW, library.id, showIds)
                val id = byId ?: database.insert("show", null, values("library_id" to library.id,
                    "title" to ((if (useShowNfo) tvshow?.title else null) ?: showGuess.title), "year" to showGuess.year,
                    "match_state" to (if (useShowNfo || showIds.isNotEmpty()) MatchState.MATCHED else MatchState.PENDING).key,
                    "match_source" to (if (useShowNfo) MatchSource.NFO else MatchSource.FILENAME).key, "added_at" to now, "updated_at" to now))
                database.insertWithOnConflict("show_folder", null, values("show_id" to id, "root_id" to root.id,
                    "source_id" to root.sourceId, "path" to showFolder), SQLiteDatabase.CONFLICT_IGNORE)
                if (byId == null) {
                    val meta = if (useShowNfo) metadataOf(tvshow!!) else EntryMetadata()
                    MyMediaWriter.apply(database, MyMediaDatabase.SHOW, id, meta.copy(ids = showIds, art = showArt), overwrite = true, now = now)
                    tvshow?.namedSeasons?.forEach { (number, title) -> seasonId(database, id, number, title) }
                }
                id
            }
            val showMatched = database.first("SELECT match_state FROM show WHERE id=?", args(showId)) { MatchState.of(it.getString(0)) } == MatchState.MATCHED
            // The NFO's numbers also count when its text is not preferred and the name says nothing.
            val episodes: List<Triple<Int, Int, NfoReader.Nfo?>> = if (episodeNfo.isNotEmpty() && (library.preferLocal || guess == null)) {
                episodeNfo.mapNotNull { nfo ->
                    val s = nfo.season ?: guess?.season ?: folderSeason ?: 1
                    val e = nfo.episode ?: return@mapNotNull null
                    Triple(s, e, nfo)
                }.ifEmpty { listOfNotNull(guess?.let { Triple(it.season ?: folderSeason ?: 1, it.episode, null) }) }
            } else {
                val g = guess ?: return@write 0
                val season = when {
                    g.special -> 0
                    g.aired != null -> g.season ?: folderSeason ?: g.aired.take(4).toInt()
                    else -> g.season ?: folderSeason ?: 1
                }
                val first = if (g.aired != null && g.episode == 0) g.aired.substring(5).replace("-", "").toInt() else g.episode
                (first..(g.episodeEnd ?: first)).map { Triple(season, it, null) }
            }
            var count = 0
            for ((seasonNo, episodeNo, nfo) in episodes.distinctBy { it.first to it.second }) {
                val seasonId = seasonId(database, showId, seasonNo, null)
                // The same episode in another file (a further version or a duplicate): keep the first.
                val duplicate = database.longValue("SELECT id FROM episode WHERE show_id=? AND season_no=? AND episode_no=? AND file_id IS NOT NULL LIMIT 1",
                    args(showId, seasonNo, episodeNo))
                if (duplicate != null) continue
                val orphan = database.longValue("SELECT id FROM episode WHERE show_id=? AND season_no=? AND episode_no=? AND file_id IS NULL LIMIT 1",
                    args(showId, seasonNo, episodeNo))
                val useEpisodeNfo = nfo != null && library.preferLocal
                val episodeId = orphan?.also { database.update("episode", values("file_id" to fileId, "updated_at" to now), "id=?", args(it)) }
                    ?: database.insert("episode", null, values("show_id" to showId, "season_id" to seasonId, "file_id" to fileId,
                        "season_no" to seasonNo, "episode_no" to episodeNo, "episode_end" to null,
                        "title" to ((if (useEpisodeNfo) nfo?.title else null) ?: guess?.specialTitle),
                        "aired" to guess?.aired, "match_state" to (if (showMatched || useEpisodeNfo) MatchState.MATCHED else MatchState.PENDING).key,
                        "match_source" to (if (useEpisodeNfo) MatchSource.NFO else MatchSource.FILENAME).key,
                        "added_at" to (entry.modified.takeIf { it in 1..now } ?: now), "updated_at" to now))
                val meta = if (useEpisodeNfo) metadataOf(nfo!!).copy(art = thumb) else EntryMetadata(art = thumb)
                MyMediaWriter.apply(database, MyMediaDatabase.EPISODE, episodeId, meta, overwrite = useEpisodeNfo, now = now)
                if (useEpisodeNfo) applyNfoPlayState(database, MyMediaDatabase.EPISODE, episodeId, nfo!!)
                val showTmdb = MyMediaWriter.externalIds(database, MyMediaDatabase.SHOW, showId)["tmdb"]
                if (showTmdb != null) MyMediaWatchedMemory.restore(database, MyMediaDatabase.EPISODE, episodeId,
                    mapOf("tmdb" to MyMediaWatchedMemory.episodeKey(showTmdb, seasonNo, episodeNo)))
                count++
            }
            if (seasonArt.isNotEmpty()) {
                val seasonNo = episodes.firstOrNull()?.first
                if (seasonNo != null) seasonArt.forEach { art ->
                    val seasonId = seasonId(database, showId, seasonNo, null)
                    MyMediaWriter.setArtwork(database, MyMediaDatabase.SEASON, seasonId, art.copy(kind = "poster"), overwrite = false)
                }
            }
            // Season posters stored in the show folder (season01-poster.jpg) for seasons that now exist.
            database.list("SELECT kind, ref_type, ref FROM artwork WHERE owner_type='show' AND owner_id=? AND kind LIKE 'season%'", args(showId)) {
                Triple(it.getString(0), it.getString(1), it.getString(2))
            }.forEach { (kind, refType, ref) ->
                val number = kind.removePrefix("season").toIntOrNull() ?: return@forEach
                val season = database.longValue("SELECT id FROM season WHERE show_id=? AND number=?", args(showId, number)) ?: return@forEach
                MyMediaWriter.setArtwork(database, MyMediaDatabase.SEASON, season, ArtRef("poster", refType, ref), overwrite = false)
            }
            count
        }
    }

    private fun seasonId(database: SQLiteDatabase, showId: Long, number: Int, title: String?): Long {
        database.insertWithOnConflict("season", null, values("show_id" to showId, "number" to number, "title" to title), SQLiteDatabase.CONFLICT_IGNORE)
        if (title != null) database.execSQL("UPDATE season SET title=COALESCE(title, ?) WHERE show_id=? AND number=?", arrayOf<Any?>(title, showId, number))
        return database.longValue("SELECT id FROM season WHERE show_id=? AND number=?", args(showId, number))!!
    }

    // ---- shared -------------------------------------------------------------------------------

    /** The file's row; null when another library already owns the same file. */
    private fun insertFile(database: SQLiteDatabase, root: LibraryRoot, entry: FileEntry, subtitles: List<String>, now: Long): Long? {
        val existing = database.first("SELECT id, root_id FROM media_file WHERE source_id=? AND path=?", args(root.sourceId, entry.path)) {
            it.getLong(0) to it.getLong(1)
        }
        if (existing != null) return existing.first.takeIf { existing.second == root.id }
        return database.insert("media_file", null, values("root_id" to root.id, "source_id" to root.sourceId, "path" to entry.path,
            "name" to entry.name, "size" to entry.size, "mtime" to entry.modified, "state" to "present", "first_seen_at" to now,
            "stream_json" to encodeFacts(FileFacts(subtitles = subtitles))))
    }

    private suspend fun readNfo(source: FileSource, entry: FileEntry): NfoReader.Result? = try {
        NfoReader.parse(NfoReader.decode(access.readBytes(source, entry.path, NfoReader.MAX_BYTES)))
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Timber.tag("mymedia").i(error, "NFO not read")
        null
    }

    private fun applyNfoPlayState(database: SQLiteDatabase, ownerType: String, ownerId: Long, nfo: NfoReader.Nfo) {
        val plays = nfo.playCount ?: 0
        val resume = nfo.resumeSeconds?.takeIf { it > 0 }
        if (plays <= 0 && resume == null) return
        database.insertWithOnConflict("play_state", null, values("owner_type" to ownerType, "owner_id" to ownerId,
            "position_ms" to ((resume ?: 0.0) * 1000).toLong(), "duration_ms" to ((nfo.totalSeconds ?: 0.0) * 1000).toLong(),
            "play_count" to plays, "last_played" to MyMediaDates.parseLocal(nfo.lastPlayed)), SQLiteDatabase.CONFLICT_IGNORE)
    }

    private fun metadataOf(nfo: NfoReader.Nfo): EntryMetadata = EntryMetadata(
        title = nfo.title, sortTitle = nfo.sortTitle, originalTitle = nfo.originalTitle, year = nfo.year, premiered = nfo.premiered,
        summary = nfo.plot ?: nfo.outline, tagline = nfo.tagline, contentRating = nfo.contentRating,
        studio = nfo.studios.firstOrNull(), country = nfo.countries.firstOrNull(), runtimeSeconds = nfo.runtimeMinutes?.times(60),
        rating = nfo.rating, votes = nfo.votes, userRating = nfo.userRating, trailer = nfo.trailer, status = nfo.status, aired = nfo.aired,
        genres = nfo.genres.takeIf { it.isNotEmpty() }, tags = nfo.tags.takeIf { it.isNotEmpty() },
        credits = (nfo.actors.mapIndexed { index, actor -> CreditInfo(actor.name, "actor", actor.role, actor.order ?: index, actor.thumb) } +
            nfo.directors.map { CreditInfo(it, "director") } + nfo.writers.map { CreditInfo(it, "writer") }).takeIf { it.isNotEmpty() },
        ids = nfo.ids, setName = nfo.setName, setSummary = nfo.setOverview,
    )

    private fun nfoArt(nfo: NfoReader.Nfo?): List<ArtRef> = nfo?.art.orEmpty().mapNotNull { art ->
        val kind = when (art.kind) {
            "poster" -> "poster"; "fanart" -> "backdrop"; "clearlogo", "logo" -> "logo"; "thumb", "landscape" -> "thumb"
            "banner" -> "banner"; "clearart" -> "clearart"
            else -> return@mapNotNull null
        }
        ArtRef(kind, "remote", art.url, provider = "nfo")
    }.distinctBy { it.kind }

    private class ArtRule(val kind: String, val names: List<String>)

    /** Pictures next to the entry, after Kodi's and Jellyfin's naming; [own] are base names of the entry's files. */
    private fun sidecarArt(siblings: List<FileEntry>, own: List<String>, wholeFolder: Boolean, rules: List<ArtRule>): List<ArtRef> {
        val images = siblings.filter { !it.directory && it.image }
        val byName = images.associateBy { FileNameParser.removeExtension(it.name).lowercase(Locale.ROOT) }
        val out = mutableListOf<ArtRef>()
        for (rule in rules) {
            val candidates = own.flatMap { base -> rule.names.filter { it.startsWith("-") }.map { (base + it).lowercase(Locale.ROOT) } } +
                (if (wholeFolder) rule.names.filter { !it.startsWith("-") } else emptyList()) +
                (if (rule.kind == "thumb" || rule.kind == "poster") own.map { it.lowercase(Locale.ROOT) } else emptyList())
            val hit = candidates.firstNotNullOfOrNull { byName[it] } ?: continue
            out += ArtRef(rule.kind, "sidecar", hit.path, provider = "local:${hit.size}:${hit.modified}")
        }
        return out.distinctBy { it.kind }
    }

    /** season01-poster.jpg, season-specials-poster.jpg in a show folder: kept on the show until the season exists. */
    private fun seasonFolderArt(siblings: List<FileEntry>): List<ArtRef> = siblings.filter { !it.directory && it.image }.mapNotNull { image ->
        val base = FileNameParser.removeExtension(image.name).lowercase(Locale.ROOT)
        val number = when {
            base == "season-specials-poster" -> 0
            base.startsWith("season") && base.endsWith("-poster") -> base.removePrefix("season").removeSuffix("-poster").toIntOrNull()
            else -> null
        } ?: return@mapNotNull null
        ArtRef("season$number", "sidecar", image.path, provider = "local:${image.size}:${image.modified}")
    }

    /** Subtitle files next to a video, by the video's name; for playback without a listing. */
    private fun subtitleIndex(folders: Map<String, List<FileEntry>>): (FileEntry) -> List<String> {
        val folderOf = HashMap<String, String>()
        folders.forEach { (folder, entries) -> entries.forEach { if (!it.directory) folderOf[it.path] = folder } }
        return { video ->
            val here = folderOf[video.path]?.let { folders[it] }.orEmpty().filter(SidecarSubtitles::isSubtitle)
            val subsFolder = folderOf[video.path]?.let { folders[it] }.orEmpty()
                .firstOrNull { it.directory && it.name.lowercase(Locale.ROOT) in SidecarSubtitles.folderNames }
            val subs = subsFolder?.let { folders[it.path] }.orEmpty().filter(SidecarSubtitles::isSubtitle)
            (SidecarSubtitles.match(video.name, here) + SidecarSubtitles.match(video.name, subs))
                .map { it.path }.distinct().take(SidecarSubtitles.MAX_TRACKS)
        }
    }

    companion object {
        private const val FOLDER_LIMIT = 20_000
        private const val MAX_DEPTH = 12
        private const val MAX_FOLDERS = 50_000
        private const val MIN_SIZE_FOR_SIZE_MATCH = 50L * 1024 * 1024

        private val MOVIE_ART = listOf(
            ArtRule("poster", listOf("-poster", "poster", "folder", "cover", "movie")),
            ArtRule("backdrop", listOf("-fanart", "fanart", "backdrop", "background", "-backdrop")),
            ArtRule("logo", listOf("-clearlogo", "clearlogo", "logo", "-logo")),
            ArtRule("thumb", listOf("-landscape", "landscape", "-thumb", "thumb")),
        )
        private val SHOW_ART = listOf(
            ArtRule("poster", listOf("poster", "folder", "cover", "show")),
            ArtRule("backdrop", listOf("fanart", "backdrop", "background")),
            ArtRule("logo", listOf("clearlogo", "logo")),
            ArtRule("banner", listOf("banner")),
        )
        private val SEASON_FOLDER_ART = listOf(ArtRule("poster", listOf("poster", "folder", "cover")))
        private val EPISODE_ART = listOf(ArtRule("thumb", listOf("-thumb")))

        fun isVideo(entry: FileEntry): Boolean = !entry.directory &&
            (FilePaths.extension(entry.name) in FilePaths.videoExtensions || (entry.mime.startsWith("video/") && FilePaths.extension(entry.name) !in FilePaths.audioExtensions))

        fun isAudio(entry: FileEntry): Boolean = !entry.directory &&
            (FilePaths.extension(entry.name) in FilePaths.audioExtensions || entry.mime.startsWith("audio/"))

        private fun isSidecar(entry: FileEntry): Boolean {
            val ext = FilePaths.extension(entry.name)
            return ext == "nfo" || ext == "tbn" || entry.image || SidecarSubtitles.isSubtitle(entry)
        }

        private fun sibling(siblings: List<FileEntry>, name: String): FileEntry? =
            siblings.firstOrNull { !it.directory && it.name.equals(name, ignoreCase = true) }

        /** [path] relative to [root], '/' separated; also for SAF document ids ("primary:Movies/A"). */
        fun relative(root: String, path: String): String = when {
            root.isEmpty() -> path.trimStart('/')
            path == root -> ""
            path.startsWith("$root/") -> path.substring(root.length + 1)
            root.endsWith(":") && path.startsWith(root) -> path.substring(root.length)
            root.endsWith("/") && path.startsWith(root) -> path.substring(root.length)
            else -> path.substringAfterLast(':').trimStart('/')
        }

        fun isBelow(root: String, path: String): Boolean = root.isEmpty() || path.startsWith("$root/") ||
            (root.endsWith(":") && path.startsWith(root) && path != root)

        /** Parent folder path of [path] in the source's own form; [root] for a file at the top. */
        fun parentOf(path: String, root: String): String {
            val relative = relative(root, path)
            if ('/' !in relative) return root
            val parentRelative = relative.substringBeforeLast('/')
            return join(root, parentRelative)
        }

        fun join(root: String, relative: String): String = when {
            relative.isEmpty() -> root
            root.isEmpty() -> relative
            root.endsWith(":") || root.endsWith("/") -> root + relative
            else -> "$root/$relative"
        }

        /** The source path of the child folder [name] of [root]; the listing's own path when known. */
        private fun child(root: String, name: String, folders: Map<String, List<FileEntry>>): String =
            folders[root]?.firstOrNull { it.directory && it.name == name }?.path ?: join(root, name)

        fun lastSegment(path: String): String = path.trimEnd('/').substringAfterLast('/').substringAfterLast(':').ifEmpty { path }

        fun displayFolder(source: FileSource, path: String): String {
            val shown = if (source.kind == FileKinds.LOCAL) path.substringAfter(':', path) else path
            return listOf(source.name, shown.trim('/')).filter(String::isNotEmpty).joinToString(" / ")
        }
    }
}

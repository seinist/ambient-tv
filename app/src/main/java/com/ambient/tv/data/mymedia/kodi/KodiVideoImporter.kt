package com.ambient.tv.data.mymedia.kodi

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.mymedia.ArtChoiceInfo
import com.ambient.tv.data.mymedia.ArtRef
import com.ambient.tv.data.mymedia.CreditInfo
import com.ambient.tv.data.mymedia.EntryMetadata
import com.ambient.tv.data.mymedia.LibraryType
import com.ambient.tv.data.mymedia.MatchSource
import com.ambient.tv.data.mymedia.MatchState
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaDates
import com.ambient.tv.data.mymedia.MyMediaRemoval
import com.ambient.tv.data.mymedia.MyMediaSettings
import com.ambient.tv.data.mymedia.MyMediaWriter
import com.ambient.tv.data.mymedia.args
import com.ambient.tv.data.mymedia.artwork.ArtworkStore
import com.ambient.tv.data.mymedia.longValue
import com.ambient.tv.data.mymedia.scan.FileNameParser
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import com.ambient.tv.data.mymedia.values
import java.io.StringReader
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import timber.log.Timber

/**
 * Takes a Kodi video library over (plan sections 11.2 steps 3–6 and 11.3): libraries from the
 * folders Kodi has content set on, movies with versions, extras and stacks, shows with all their
 * folders, seasons and (multi-)episodes, watched state and resume points, sets, tags, cast,
 * ratings, ids, stream facts and pictures.
 *
 * Phase 1 writes all metadata in one transaction (nothing changes when it fails). Phase 2 stores
 * the pictures from Kodi's thumbnail cache, falling back to the original URL or the picture on the
 * source, so nothing ever points into the backup. Repeated imports merge by file and external id;
 * fields the user locked stay as they are.
 */
@Singleton
class KodiVideoImporter @Inject constructor(
    private val db: MyMediaDatabase,
    /** Only phase 2 needs it (and only when pictures are wanted). */
    private val store: dagger.Lazy<ArtworkStore>,
    private val settings: MyMediaSettings,
) {
    data class Root(val kodiPath: String, val content: String, val name: String, val items: Int, val singleShow: Boolean,
                    val noUpdate: Boolean, val unsupported: KodiPathMapper.Unsupported?)

    data class Options(
        val movies: Boolean = true,
        val shows: Boolean = true,
        val watched: Boolean = true,
        val setsAndTags: Boolean = true,
        val images: Boolean = true,
        /** Remove what "My Media" holds in the target libraries first. */
        val replace: Boolean = false,
    )

    enum class Skip { OUTSIDE_LIBRARY, UNMAPPED, UNSUPPORTED, MUSIC_VIDEO, DISC }

    data class Summary(val movies: Int = 0, val shows: Int = 0, val episodes: Int = 0, val watched: Int = 0, val images: Int = 0,
                       val skipped: Map<Skip, Int> = emptyMap(), val libraryIds: Set<Long> = emptySet())

    data class Progress(val phase: Int, val done: Int, val total: Int)

    private data class PendingArt(val ownerType: String, val ownerId: Long, val kind: String, val url: String, val sourceRoot: Pair<String, KodiPathMapper.Target>?)

    /** Content roots of the library with names from sources.xml and their item counts. */
    fun roots(analysis: KodiBackupAnalyzer.Analysis, mapper: KodiPathMapper): List<Root> {
        val file = analysis.videoDb ?: return emptyList()
        return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { k ->
            val sources = analysis.sources.filter { it.section == "video" }.flatMap { source -> source.paths.flatMap(KodiPaths::multipathMembers).map { it to source.name } }
            val all = k.rawQuery("SELECT strPath, strContent, useFolderNames, noUpdate, exclude FROM path WHERE strContent IN ('movies','tvshows','musicvideos')", null).use { c ->
                val out = mutableListOf<Root>()
                while (c.moveToNext()) {
                    if (c.int(4) == 1) continue
                    val path = c.getString(0)
                    val name = sources.firstOrNull { (source, _) -> path.startsWith(source.trimEnd('/', '\\')) }?.second ?: MyMediaScanner.lastSegment(path.trimEnd('/', '\\'))
                    out += Root(path, c.getString(1), name, 0, c.int(2) == 1, c.int(3) == 1, mapper.unsupported(path))
                }
                out
            }
            // Nested content roots of the same type belong to their outer root.
            val roots = all.filter { root -> all.none { other -> other !== root && other.content == root.content && root.kodiPath.startsWith(other.kodiPath) && other.kodiPath != root.kodiPath } }
            roots.map { root ->
                val count = when (root.content) {
                    "movies" -> k.count("SELECT COUNT(*) FROM movie m JOIN files f ON f.idFile=m.idFile JOIN path p ON p.idPath=f.idPath WHERE p.strPath LIKE ? || '%' OR f.strFilename LIKE 'stack://' || ? || '%'",
                        root.kodiPath, root.kodiPath)
                    "tvshows" -> k.count("SELECT COUNT(DISTINCT l.idShow) FROM tvshowlinkpath l JOIN path p ON p.idPath=l.idPath WHERE p.strPath LIKE ? || '%'", root.kodiPath)
                    else -> k.count("SELECT COUNT(*) FROM musicvideo mv JOIN files f ON f.idFile=mv.idFile JOIN path p ON p.idPath=f.idPath WHERE p.strPath LIKE ? || '%'", root.kodiPath)
                }
                root.copy(items = count)
            }
        }
    }

    suspend fun import(
        analysis: KodiBackupAnalyzer.Analysis,
        roots: List<Root>,
        decisions: Map<String, KodiPathMapper.Target?>,
        mapper: KodiPathMapper,
        options: Options,
        onProgress: (Progress) -> Unit = {},
    ): Summary {
        val videoDb = analysis.videoDb ?: throw IllegalStateException("No video database")
        val pending = mutableListOf<PendingArt>()
        val skipped = HashMap<Skip, Int>()
        fun skip(reason: Skip) { skipped[reason] = (skipped[reason] ?: 0) + 1 }
        val now = System.currentTimeMillis()
        val version = analysis.videoVersion ?: 0

        // ---- phase 1: metadata, one transaction ------------------------------------------------
        val summary = SQLiteDatabase.openDatabase(videoDb.path, null, SQLiteDatabase.OPEN_READWRITE).use { k ->
            db.write { database ->
                val run = database.insert("import_run", null, values("kind" to "kodi_video", "started_at" to now,
                    "fingerprint" to "${analysis.backup.label}|${analysis.profile.id}|$version"))
                val usable = roots.filter { it.unsupported == null && decisions[it.kodiPath] != null && it.content != "musicvideos" }
                skipped[Skip.MUSIC_VIDEO] = roots.filter { it.content == "musicvideos" }.sumOf { it.items }
                val replaced = mutableSetOf<Long>()
                val libraryFor = HashMap<String, Long>()
                val rootIdFor = HashMap<String, Long>()
                for (type in listOf(LibraryType.MOVIES, LibraryType.SHOWS)) {
                    val content = if (type == LibraryType.MOVIES) "movies" else "tvshows"
                    val typed = usable.filter { it.content == content }
                    if (typed.isEmpty() || (type == LibraryType.MOVIES && !options.movies) || (type == LibraryType.SHOWS && !options.shows)) continue
                    val existing = database.longValue("SELECT id FROM library WHERE type=? ORDER BY sort, id LIMIT 1", args(type.key))
                    val libraryId = existing ?: database.insert("library", null, values("name" to defaultName(type, typed),
                        "type" to type.key, "prefer_local" to true, "auto_update" to typed.none { it.noUpdate },
                        "sort" to ((database.longValue("SELECT MAX(sort) FROM library") ?: 0L) + 1), "created_at" to now))
                    val excluded = k.strings("SELECT strPath FROM path WHERE exclude=1")
                    typed.forEach { root ->
                        val target = decisions.getValue(root.kodiPath)!!
                        val rootExcluded = excluded.filter { it.startsWith(root.kodiPath) && it != root.kodiPath }
                            .mapNotNull { mapper.mapBelow(root.kodiPath, target, it)?.path?.let { p -> MyMediaScanner.relative(target.path, p) } }
                        database.insertWithOnConflict("library_root", null, values("library_id" to libraryId, "source_id" to target.sourceId,
                            "path" to target.path, "single_show" to (root.singleShow && type == LibraryType.SHOWS),
                            "excluded" to rootExcluded.joinToString("\n")), SQLiteDatabase.CONFLICT_IGNORE)
                        rootIdFor[root.kodiPath] = database.longValue("SELECT id FROM library_root WHERE library_id=? AND source_id=? AND path=?",
                            args(libraryId, target.sourceId, target.path))!!
                        libraryFor[root.kodiPath] = libraryId
                        if (options.replace) {
                            val rootId = rootIdFor.getValue(root.kodiPath)
                            if (database.replaceKodiRoot(libraryId, rootId, settings.rememberWatched)) replaced += rootId
                        }
                    }
                }
                var result = Summary(libraryIds = libraryFor.values.toSet())
                if (options.movies) result = importMovies(k, database, usable.filter { it.content == "movies" }, decisions, mapper, rootIdFor,
                    libraryFor, options, version, now, pending, ::skip, onProgress, result)
                if (options.shows) result = importShows(k, database, usable.filter { it.content == "tvshows" }, decisions, mapper, rootIdFor,
                    libraryFor, options, now, pending, ::skip, onProgress, result)
                database.checkReplacement(replaced)
                database.update("import_run", values("finished_at" to System.currentTimeMillis(), "summary_json" to
                    "{\"movies\":${result.movies},\"shows\":${result.shows},\"episodes\":${result.episodes}}"), "id=?", args(run))
                result
            }
        }

        // ---- phase 2: pictures, resumable (a picture already stored is reused) --------------------
        var images = 0
        if (options.images) {
            KodiTextureResolver(analysis.texturesDb).use { textures ->
                pending.forEachIndexed { index, art ->
                    currentCoroutineContext().ensureActive()
                    if (index % 20 == 0) onProgress(Progress(2, index, pending.size))
                    try {
                        if (storePicture(analysis, textures, mapper, art)) images++
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Timber.tag("mymedia").i(error, "Kodi picture not stored")
                    }
                }
            }
        }
        onProgress(Progress(2, pending.size, pending.size))
        return summary.copy(images = images, skipped = skipped.filterValues { it > 0 })
    }

    private fun defaultName(type: LibraryType, roots: List<Root>): String =
        roots.map { it.name }.distinct().singleOrNull() ?: if (type == LibraryType.MOVIES) "Movies" else "TV shows"

    // ---- movies -------------------------------------------------------------------------------------

    private fun importMovies(
        k: SQLiteDatabase, database: SQLiteDatabase, roots: List<Root>, decisions: Map<String, KodiPathMapper.Target?>,
        mapper: KodiPathMapper, rootIdFor: Map<String, Long>, libraryFor: Map<String, Long>, options: Options, version: Int, now: Long,
        pending: MutableList<PendingArt>, skip: (Skip) -> Unit, onProgress: (Progress) -> Unit, start: Summary,
    ): Summary {
        var summary = start
        val columns = k.columns("movie")
        val named = listOf("idSet", "userrating", "premiered").filter { it in columns }
        val cnn = (0..23).map { "c%02d".format(Locale.ROOT, it) }.filter { it in columns }
        val hasVersions = k.columns("videoversion").isNotEmpty()
        val versionType = if (hasVersions) k.columns("videoversion").let { if ("media_type" in it) "media_type" else "mediaType" } else null
        val total = k.count("SELECT COUNT(*) FROM movie")
        var done = 0
        k.rawQuery("""SELECT m.idMovie, m.idFile, ${(cnn + named).joinToString { "m.$it" }}, f.strFilename, f.playCount, f.lastPlayed, f.dateAdded, p.strPath
            FROM movie m JOIN files f ON f.idFile=m.idFile JOIN path p ON p.idPath=f.idPath""", null).use { c ->
            while (c.moveToNext()) {
                if (++done % 50 == 0) onProgress(Progress(1, done, total))
                val idMovie = c.getLong(0)
                val full = KodiPaths.construct(c.str("strPath").orEmpty(), c.str("strFilename").orEmpty())
                val parts = KodiPaths.stackParts(full)
                if (parts.isEmpty() || parts.any { mapper.unsupported(it) != null && KodiPaths.androidVolume(it) == null }) { skip(Skip.UNSUPPORTED); continue }
                if (parts.any { isDisc(it) }) { skip(Skip.DISC); continue }
                val root = roots.filter { underRoot(it.kodiPath, parts.first()) }.maxByOrNull { it.kodiPath.length }
                    ?: run { skip(Skip.OUTSIDE_LIBRARY); continue }
                val rootTarget = decisions[root.kodiPath] ?: run { skip(Skip.UNMAPPED); continue }
                val targets = parts.map { mapper.mapBelow(root.kodiPath, rootTarget, it) }
                if (targets.any { it == null }) { skip(Skip.UNMAPPED); continue }
                val rootId = rootIdFor.getValue(root.kodiPath)
                val libraryId = libraryFor.getValue(root.kodiPath)
                val streams = streamFacts(k, c.getLong(1))
                val fileIds = targets.mapIndexed { index, target -> fileRow(database, rootId, target!!, parts[index], if (index == 0) streams else null, now) }
                val ids = uniqueIds(k, idMovie, "movie")
                var movieId = database.longValue("SELECT movie_id FROM movie_file WHERE file_id=? LIMIT 1", args(fileIds.first()))
                    ?: MyMediaWriter.findByExternalId(database, MyMediaDatabase.MOVIE, libraryId, ids)
                val premiered = c.str("premiered")
                if (movieId == null) {
                    movieId = database.insert("movie", null, values("library_id" to libraryId, "title" to (c.str("c00") ?: FileNameParser.removeExtension(parts.first().substringAfterLast('/'))),
                        "match_state" to MatchState.MATCHED.key, "match_source" to MatchSource.KODI.key,
                        "added_at" to (MyMediaDates.parseLocal(c.str("dateAdded")) ?: now), "updated_at" to now))
                }
                // Files of this movie: the parts of a stack, else the default version.
                fileIds.forEachIndexed { index, fileId ->
                    database.insertWithOnConflict("movie_file", null, values("movie_id" to movieId, "file_id" to fileId,
                        "role" to if (fileIds.size > 1) "part" else "default", "part" to index + 1), SQLiteDatabase.CONFLICT_REPLACE)
                }
                // Further versions and extras (Kodi 21+); itemType: 0/1 up to schema 133, then 1/2 (reference §2.3).
                if (versionType != null) k.rawQuery("""SELECT vv.idFile, vv.itemType, f.strFilename, p.strPath, t.name FROM videoversion vv
                    JOIN files f ON f.idFile=vv.idFile JOIN path p ON p.idPath=f.idPath LEFT JOIN videoversiontype t ON t.id=vv.idType
                    WHERE vv.idMedia=? AND vv.$versionType='movie' AND vv.idFile<>?""", args(idMovie, c.getLong(1))).use { v ->
                    while (v.moveToNext()) {
                        val itemType = v.getInt(1)
                        val extra = if (version <= 133) itemType == 1 else itemType == 2
                        val path = KodiPaths.construct(v.str("strPath").orEmpty(), v.str("strFilename").orEmpty())
                        val target = mapper.mapBelow(root.kodiPath, rootTarget, path) ?: continue
                        val fileId = fileRow(database, rootId, target, path, streamFacts(k, v.getLong(0)), now)
                        database.insertWithOnConflict("movie_file", null, values("movie_id" to movieId, "file_id" to fileId,
                            "role" to if (extra) "extra" else "version", "part" to 1, "label" to v.str("name")), SQLiteDatabase.CONFLICT_REPLACE)
                    }
                }
                val rating = defaultRating(k, c.str("c05"))
                val set = if (options.setsAndTags) c.lngOrNull("idSet")?.let { id ->
                    k.rawQuery("SELECT strSet, strOverview FROM sets WHERE idSet=?", args(id)).use { s -> if (s.moveToFirst()) s.str("strSet") to s.str("strOverview") else null }
                } else null
                val meta = EntryMetadata(
                    title = c.str("c00"), summary = c.str("c01") ?: c.str("c02"), tagline = c.str("c03"), sortTitle = c.str("c10"),
                    runtimeSeconds = c.str("c11")?.toIntOrNull()?.takeIf { it > 0 }, contentRating = c.str("c12"),
                    originalTitle = c.str("c16"), trailer = c.str("c19")?.takeIf { it.startsWith("http") },
                    premiered = premiered?.takeIf { it.length >= 10 }, year = MyMediaDates.year(premiered),
                    rating = rating?.first, votes = rating?.second, userRating = c.lngOrNull("userrating")?.toInt()?.takeIf { it in 1..10 },
                    studio = names(k, "studio", idMovie, "movie").firstOrNull(), country = names(k, "country", idMovie, "movie").firstOrNull(),
                    genres = names(k, "genre", idMovie, "movie"), tags = if (options.setsAndTags) names(k, "tag", idMovie, "movie") else null,
                    credits = credits(k, idMovie, "movie"), ids = ids, setName = set?.first, setSummary = set?.second,
                    art = linkedArt(k, idMovie, "movie", root, rootTarget, mapper),
                    artChoices = scraperThumbs(c.str("c08")) + fanartThumbs(c.str("c20")),
                )
                if (!MyMediaWriter.manual(database, MyMediaDatabase.MOVIE, movieId)) {
                    MyMediaWriter.apply(database, MyMediaDatabase.MOVIE, movieId, meta, overwrite = true, now = now)
                    markImported(database, MyMediaDatabase.MOVIE, movieId, meta)
                    queueArt(k, idMovie, "movie", MyMediaDatabase.MOVIE, movieId, root, rootTarget, pending)
                    if (set != null) c.lngOrNull("idSet")?.let { kodiSet ->
                        database.longValue("SELECT set_id FROM movie WHERE id=?", args(movieId))?.let { setId ->
                            queueArt(k, kodiSet, "set", MyMediaDatabase.SET, setId, root, rootTarget, pending)
                        }
                    }
                }
                if (options.watched && playState(database, k, MyMediaDatabase.MOVIE, movieId, c)) summary = summary.copy(watched = summary.watched + 1)
                summary = summary.copy(movies = summary.movies + 1)
            }
        }
        return summary
    }

    // ---- shows --------------------------------------------------------------------------------------

    private fun importShows(
        k: SQLiteDatabase, database: SQLiteDatabase, roots: List<Root>, decisions: Map<String, KodiPathMapper.Target?>,
        mapper: KodiPathMapper, rootIdFor: Map<String, Long>, libraryFor: Map<String, Long>, options: Options, now: Long,
        pending: MutableList<PendingArt>, skip: (Skip) -> Unit, onProgress: (Progress) -> Unit, start: Summary,
    ): Summary {
        var summary = start
        val showColumns = k.columns("tvshow")
        val seasonPlot = "plot" in k.columns("seasons")
        val episodeColumns = k.columns("episode")
        val ecnn = (0..23).map { "c%02d".format(Locale.ROOT, it) }.filter { it in episodeColumns }
        val total = k.count("SELECT COUNT(*) FROM tvshow")
        var done = 0
        k.rawQuery("SELECT idShow, ${(0..23).map { "c%02d".format(Locale.ROOT, it) }.filter { it in showColumns }.joinToString()}${if ("userrating" in showColumns) ", userrating" else ""} FROM tvshow", null).use { c ->
            while (c.moveToNext()) {
                if (++done % 10 == 0) onProgress(Progress(1, done, total))
                val idShow = c.getLong(0)
                val folders = k.rawQuery("SELECT p.strPath FROM tvshowlinkpath l JOIN path p ON p.idPath=l.idPath WHERE l.idShow=?", args(idShow)).use { f ->
                    val out = mutableListOf<String>(); while (f.moveToNext()) f.str("strPath")?.let(out::add); out
                }
                val placed = folders.mapNotNull { folder ->
                    val root = roots.filter { underRoot(it.kodiPath, folder) }.maxByOrNull { it.kodiPath.length } ?: return@mapNotNull null
                    val target = decisions[root.kodiPath]?.let { mapper.mapBelow(root.kodiPath, it, folder) } ?: return@mapNotNull null
                    Triple(root, target, folder)
                }
                if (placed.isEmpty()) { skip(if (folders.isEmpty()) Skip.OUTSIDE_LIBRARY else Skip.UNMAPPED); continue }
                val (firstRoot, _, _) = placed.first()
                val libraryId = libraryFor.getValue(firstRoot.kodiPath)
                val ids = uniqueIds(k, idShow, "tvshow")
                var showId = placed.firstNotNullOfOrNull { (_, target, _) ->
                    database.longValue("SELECT show_id FROM show_folder WHERE source_id=? AND path=?", args(target.sourceId, target.path))
                } ?: MyMediaWriter.findByExternalId(database, MyMediaDatabase.SHOW, libraryId, ids)
                if (showId == null) {
                    showId = database.insert("show", null, values("library_id" to libraryId, "title" to (c.str("c00") ?: MyMediaScanner.lastSegment(folders.first().trimEnd('/'))),
                        "match_state" to MatchState.MATCHED.key, "match_source" to MatchSource.KODI.key, "added_at" to now, "updated_at" to now))
                }
                placed.forEach { (root, target, _) ->
                    database.insertWithOnConflict("show_folder", null, values("show_id" to showId, "root_id" to rootIdFor.getValue(root.kodiPath),
                        "source_id" to target.sourceId, "path" to target.path), SQLiteDatabase.CONFLICT_REPLACE)
                }
                val rootTarget = decisions.getValue(firstRoot.kodiPath)!!
                val rating = defaultRating(k, c.str("c04"))
                val premiered = c.str("c05")
                val meta = EntryMetadata(
                    title = c.str("c00"), summary = c.str("c01"), status = c.str("c02"), premiered = premiered, year = MyMediaDates.year(premiered),
                    originalTitle = c.str("c09"), contentRating = c.str("c13"), sortTitle = c.str("c15"),
                    rating = rating?.first, votes = rating?.second, userRating = c.lngOrNull("userrating")?.toInt()?.takeIf { it in 1..10 },
                    studio = names(k, "studio", idShow, "tvshow").firstOrNull(), genres = names(k, "genre", idShow, "tvshow"),
                    tags = if (options.setsAndTags) names(k, "tag", idShow, "tvshow") else null,
                    credits = credits(k, idShow, "tvshow"), ids = ids, art = linkedArt(k, idShow, "tvshow", firstRoot, rootTarget, mapper),
                    artChoices = scraperThumbs(c.str("c06")).filter { !it.kind.startsWith("season") } + fanartThumbs(c.str("c11")),
                )
                val manualShow = MyMediaWriter.manual(database, MyMediaDatabase.SHOW, showId)
                if (!manualShow) {
                    MyMediaWriter.apply(database, MyMediaDatabase.SHOW, showId, meta, overwrite = true, now = now)
                    markImported(database, MyMediaDatabase.SHOW, showId, meta)
                    queueArt(k, idShow, "tvshow", MyMediaDatabase.SHOW, showId, firstRoot, rootTarget, pending)
                }

                // Seasons (the -1 "all seasons" row only carries pictures and is skipped).
                val seasonIds = HashMap<Long, Long>()
                k.rawQuery("SELECT idSeason, season, name${if (seasonPlot) ", plot" else ""} FROM seasons WHERE idShow=? AND season>=0", args(idShow)).use { s ->
                    while (s.moveToNext()) {
                        val number = s.getInt(1)
                        database.insertWithOnConflict("season", null, values("show_id" to showId, "number" to number), SQLiteDatabase.CONFLICT_IGNORE)
                        val seasonId = database.longValue("SELECT id FROM season WHERE show_id=? AND number=?", args(showId, number))!!
                        seasonIds[s.getLong(0)] = seasonId
                        if (!manualShow) MyMediaWriter.apply(database, MyMediaDatabase.SEASON, seasonId, EntryMetadata(
                            title = s.str("name")?.takeIf { name -> !Regex("(?i)^(season|staffel)\\s*[0-9]+$").matches(name) },
                            summary = if (seasonPlot) s.str("plot") else null,
                            art = linkedArt(k, s.getLong(0), "season", firstRoot, rootTarget, mapper),
                        ), overwrite = true, now = now)
                        if (!manualShow) queueArt(k, s.getLong(0), "season", MyMediaDatabase.SEASON, seasonId, firstRoot, rootTarget, pending)
                    }
                }

                // Episodes; several can share one file (S01E01E02) and then share its play state.
                k.rawQuery("""SELECT e.idEpisode, e.idFile, e.idSeason, ${ecnn.joinToString { "e.$it" }}${if ("userrating" in episodeColumns) ", e.userrating" else ""},
                    f.strFilename, f.playCount, f.lastPlayed, f.dateAdded, p.strPath FROM episode e JOIN files f ON f.idFile=e.idFile JOIN path p ON p.idPath=f.idPath
                    WHERE e.idShow=?""", args(idShow)).use { e ->
                    while (e.moveToNext()) {
                        val full = KodiPaths.construct(e.str("strPath").orEmpty(), e.str("strFilename").orEmpty())
                        val parts = KodiPaths.stackParts(full)
                        if (parts.isEmpty() || isDisc(parts.first())) { skip(Skip.DISC); continue }
                        val root = roots.filter { underRoot(it.kodiPath, parts.first()) }.maxByOrNull { it.kodiPath.length } ?: run { skip(Skip.OUTSIDE_LIBRARY); continue }
                        val target = decisions[root.kodiPath]?.let { mapper.mapBelow(root.kodiPath, it, parts.first()) } ?: run { skip(Skip.UNMAPPED); continue }
                        val fileId = fileRow(database, rootIdFor.getValue(root.kodiPath), target, parts.first(), streamFacts(k, e.getLong(1)), now)
                        val seasonNo = e.str("c12")?.toIntOrNull() ?: 1
                        val episodeNo = e.str("c13")?.toIntOrNull() ?: 0
                        val seasonId = seasonIds[e.getLong(2)] ?: run {
                            database.insertWithOnConflict("season", null, values("show_id" to showId, "number" to seasonNo), SQLiteDatabase.CONFLICT_IGNORE)
                            database.longValue("SELECT id FROM season WHERE show_id=? AND number=?", args(showId, seasonNo))!!
                        }
                        val episodeId = database.longValue("SELECT id FROM episode WHERE show_id=? AND season_no=? AND episode_no=? LIMIT 1", args(showId, seasonNo, episodeNo))
                            ?.also { id -> database.update("episode", values("file_id" to fileId, "season_id" to seasonId), "id=?", args(id)) }
                            ?: database.insert("episode", null, values("show_id" to showId, "season_id" to seasonId, "file_id" to fileId,
                                "season_no" to seasonNo, "episode_no" to episodeNo, "match_state" to MatchState.MATCHED.key,
                                "match_source" to MatchSource.KODI.key, "added_at" to (MyMediaDates.parseLocal(e.str("dateAdded")) ?: now), "updated_at" to now,
                                "display_season" to e.str("c15")?.toIntOrNull()?.takeIf { it >= 0 }, "display_episode" to e.str("c16")?.toIntOrNull()?.takeIf { it >= 0 }))
                        val episodeRating = defaultRating(k, e.str("c03"))
                        val idEpisode = e.getLong(0)
                        if (!manualShow) MyMediaWriter.apply(database, MyMediaDatabase.EPISODE, episodeId, EntryMetadata(
                            title = e.str("c00"), summary = e.str("c01"), aired = e.str("c05"),
                            runtimeSeconds = e.str("c09")?.toIntOrNull()?.takeIf { it > 0 }, rating = episodeRating?.first, votes = episodeRating?.second,
                            userRating = e.lngOrNull("userrating")?.toInt()?.takeIf { it in 1..10 },
                            credits = credits(k, idEpisode, "episode"), ids = uniqueIds(k, idEpisode, "episode"),
                            art = linkedArt(k, idEpisode, "episode", root, decisions.getValue(root.kodiPath)!!, mapper),
                        ), overwrite = true, now = now)
                        if (options.watched && playState(database, k, MyMediaDatabase.EPISODE, episodeId, e)) summary = summary.copy(watched = summary.watched + 1)
                        if (!manualShow) queueArt(k, idEpisode, "episode", MyMediaDatabase.EPISODE, episodeId, root, decisions.getValue(root.kodiPath)!!, pending)
                        summary = summary.copy(episodes = summary.episodes + 1)
                    }
                }
                summary = summary.copy(shows = summary.shows + 1)
            }
        }
        return summary
    }

    // ---- shared helpers -------------------------------------------------------------------------------

    private fun underRoot(root: String, path: String): Boolean {
        val r = root.replace('\\', '/').trimEnd('/') + "/"
        return path.replace('\\', '/').startsWith(r)
    }

    private fun isDisc(path: String): Boolean {
        val name = path.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)
        return name == "video_ts.ifo" || name == "index.bdmv" || name.endsWith(".iso") || KodiPaths.scheme(path) in setOf("bluray", "udf", "iso9660")
    }

    /** The file's row, created when new; files Kodi knows are taken as present until a scan says otherwise. */
    private fun fileRow(database: SQLiteDatabase, rootId: Long, target: KodiPathMapper.Target, kodiPath: String, streams: MyMediaScanner.StreamFacts?, now: Long): Long {
        database.longValue("SELECT id FROM media_file WHERE source_id=? AND path=?", args(target.sourceId, target.path))?.let { id ->
            if (streams != null) database.update("media_file", values("stream_json" to facts(streams)), "id=? AND stream_json IS NULL", args(id))
            return id
        }
        return database.insert("media_file", null, values("root_id" to rootId, "source_id" to target.sourceId, "path" to target.path,
            "name" to kodiPath.replace('\\', '/').substringAfterLast('/'), "size" to 0L, "mtime" to 0L, "state" to "present",
            "first_seen_at" to now, "stream_json" to streams?.let(::facts)))
    }

    private val factJson = kotlinx.serialization.json.Json { encodeDefaults = false }
    private fun facts(streams: MyMediaScanner.StreamFacts): String =
        factJson.encodeToString(MyMediaScanner.FileFacts.serializer(), MyMediaScanner.FileFacts(streams = streams))

    private fun streamFacts(k: SQLiteDatabase, idFile: Long): MyMediaScanner.StreamFacts? {
        val columns = k.columns("streamdetails")
        if (columns.isEmpty()) return null
        var video: MyMediaScanner.StreamFacts? = null
        val audioLanguages = mutableListOf<String>(); val subtitles = mutableListOf<String>()
        var audioCodec: String? = null; var channels: Int? = null
        k.rawQuery("SELECT * FROM streamdetails WHERE idFile=?", args(idFile)).use { c ->
            while (c.moveToNext()) {
                when (c.int("iStreamType")) {
                    0 -> if (video == null) video = MyMediaScanner.StreamFacts(videoCodec = c.str("strVideoCodec"), width = c.int("iVideoWidth"),
                        height = c.int("iVideoHeight"), aspect = c.dbl("fVideoAspect"), durationSeconds = c.int("iVideoDuration"),
                        hdr = c.str("strHdrType")?.takeIf(String::isNotBlank))
                    1 -> { if (audioCodec == null) { audioCodec = c.str("strAudioCodec"); channels = c.int("iAudioChannels") }; c.str("strAudioLanguage")?.let(audioLanguages::add) }
                    2 -> c.str("strSubtitleLanguage")?.let(subtitles::add)
                }
            }
        }
        val base = video ?: MyMediaScanner.StreamFacts()
        if (video == null && audioCodec == null) return null
        return base.copy(audioCodec = audioCodec, audioChannels = channels, audioLanguages = audioLanguages.distinct(), subtitleLanguages = subtitles.distinct())
    }

    private fun uniqueIds(k: SQLiteDatabase, id: Long, type: String): Map<String, String> = k.rawQuery(
        "SELECT type, value FROM uniqueid WHERE media_id=? AND media_type=?", args(id, type)).use { c ->
        val out = linkedMapOf<String, String>()
        while (c.moveToNext()) {
            val provider = when (c.str("type")?.lowercase(Locale.ROOT)) {
                "imdb" -> "imdb"; "tmdb", "themoviedb" -> "tmdb"; "tvdb", "thetvdb" -> "tvdb"; else -> null
            } ?: continue
            c.str("value")?.trim()?.takeIf(String::isNotEmpty)?.let { out.putIfAbsent(provider, if (provider == "imdb") it.lowercase(Locale.ROOT) else it) }
        }
        out
    }

    private fun defaultRating(k: SQLiteDatabase, ratingId: String?): Pair<Double, Int?>? {
        val id = ratingId?.toLongOrNull() ?: return null
        return k.rawQuery("SELECT rating, votes FROM rating WHERE rating_id=?", args(id)).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getDouble(0).takeIf { it in 0.0..10.0 }?.let { it to c.int("votes") } else null
        }
    }

    private fun names(k: SQLiteDatabase, table: String, id: Long, type: String): List<String> = runCatching {
        k.rawQuery("SELECT t.name FROM ${table}_link l JOIN $table t ON t.${table}_id=l.${table}_id WHERE l.media_id=? AND l.media_type=?", args(id, type)).use { c ->
            val out = mutableListOf<String>(); while (c.moveToNext()) c.str("name")?.let(out::add); out
        }
    }.getOrDefault(emptyList())

    private fun credits(k: SQLiteDatabase, id: Long, type: String): List<CreditInfo> {
        val out = mutableListOf<CreditInfo>()
        val _ = runCatching {
            k.rawQuery("""SELECT a.name, l.role, l.cast_order, (SELECT url FROM art WHERE media_type='actor' AND media_id=a.actor_id AND type='thumb') thumb
                FROM actor_link l JOIN actor a ON a.actor_id=l.actor_id WHERE l.media_id=? AND l.media_type=? ORDER BY l.cast_order""", args(id, type)).use { c ->
                while (c.moveToNext()) out += CreditInfo(c.str("name") ?: continue, "actor", c.str("role"), c.int("cast_order") ?: out.size,
                    c.str("thumb")?.takeIf { it.startsWith("http") })
            }
        }
        listOf("director" to "director_link", "writer" to "writer_link").forEach { (role, link) ->
            val _ = runCatching {
                k.rawQuery("SELECT a.name FROM $link l JOIN actor a ON a.actor_id=l.actor_id WHERE l.media_id=? AND l.media_type=?", args(id, type)).use { c ->
                    while (c.moveToNext()) out += CreditInfo(c.str("name") ?: continue, role)
                }
            }
        }
        return out
    }

    /** Art Kodi selected that is reachable without the backup: web URLs and pictures on the source. */
    private fun linkedArt(k: SQLiteDatabase, id: Long, type: String, root: Root, rootTarget: KodiPathMapper.Target, mapper: KodiPathMapper): List<ArtRef> =
        artRows(k, id, type).mapNotNull { (kodiType, url) ->
            val kind = artKind(type, kodiType) ?: return@mapNotNull null
            when {
                url.startsWith("http://") || url.startsWith("https://") -> ArtRef(kind, "remote", url, provider = "kodi")
                url.startsWith("image://") -> null
                else -> mapper.mapBelow(root.kodiPath, rootTarget, url)?.let { ArtRef(kind, "sidecar", it.path, provider = "kodi") }
            }
        }.distinctBy { it.kind }

    private fun queueArt(k: SQLiteDatabase, id: Long, type: String, ownerType: String, ownerId: Long, root: Root, rootTarget: KodiPathMapper.Target,
                         pending: MutableList<PendingArt>) {
        artRows(k, id, type).forEach { (kodiType, url) ->
            val kind = artKind(type, kodiType) ?: return@forEach
            pending += PendingArt(ownerType, ownerId, kind, url, root.kodiPath to rootTarget)
        }
    }

    private fun artRows(k: SQLiteDatabase, id: Long, type: String): List<Pair<String, String>> =
        k.rawQuery("SELECT type, url FROM art WHERE media_id=? AND media_type=?", args(id, type)).use { c ->
            val out = mutableListOf<Pair<String, String>>()
            while (c.moveToNext()) { val t = c.str("type"); val u = c.str("url"); if (t != null && !u.isNullOrBlank()) out += t to u }
            out
        }

    private fun artKind(type: String, kodiType: String): String? = when (kodiType.lowercase(Locale.ROOT)) {
        "poster" -> "poster"
        "fanart" -> "backdrop"
        "clearlogo" -> "logo"
        "landscape" -> "thumb"
        "thumb" -> if (type == "episode") "thumb" else if (type == "season" || type == "set") "poster" else null
        "banner" -> "banner"
        "clearart" -> "clearart"
        else -> null
    }

    private fun markImported(database: SQLiteDatabase, owner: String, id: Long, meta: EntryMetadata) {
        // Complete Kodi entries need no TMDB look-up; the metadata check fills what is missing later.
        val complete = !meta.summary.isNullOrBlank() && meta.ids.isNotEmpty()
        database.execSQL("UPDATE $owner SET match_state='matched', match_source=CASE WHEN match_source='manual' THEN 'manual' ELSE 'kodi' END, " +
            "scraped_at=CASE WHEN ? THEN ? ELSE scraped_at END WHERE id=?", arrayOf<Any?>(if (complete) 1 else 0, System.currentTimeMillis(), id))
    }

    /**
     * Kodi's play state (`files.playCount` NULL = unwatched, `bookmark.type = 1` = resume) replaces
     * the library's only when it is newer. Returns true when the entry is watched.
     */
    private fun playState(database: SQLiteDatabase, k: SQLiteDatabase, ownerType: String, ownerId: Long, row: Cursor): Boolean {
        val plays = row.lngOrNull("playCount")?.toInt() ?: 0
        val lastPlayed = MyMediaDates.parseLocal(row.str("lastPlayed"))
        val idFile = row.getLong(row.getColumnIndexOrThrow("idFile"))
        val resume = k.rawQuery("SELECT timeInSeconds, totalTimeInSeconds FROM bookmark WHERE idFile=? AND type=1 ORDER BY idBookmark DESC LIMIT 1", args(idFile)).use { c ->
            if (c.moveToFirst()) c.getDouble(0) to c.getDouble(1) else null
        }
        if (plays <= 0 && resume == null) return false
        val current = database.first("SELECT last_played FROM play_state WHERE owner_type=? AND owner_id=?", args(ownerType, ownerId)) { it.lng("last_played") }
        if (current != null && (lastPlayed == null || current >= lastPlayed)) return plays > 0
        database.insertWithOnConflict("play_state", null, values("owner_type" to ownerType, "owner_id" to ownerId,
            "position_ms" to ((resume?.first ?: 0.0) * 1000).toLong(), "duration_ms" to ((resume?.second ?: 0.0) * 1000).toLong(),
            "play_count" to plays, "last_played" to (lastPlayed ?: System.currentTimeMillis())), SQLiteDatabase.CONFLICT_REPLACE)
        return plays > 0
    }

    /** Phase 2 for one picture: Kodi's cache first, then the original. Returns true when a file was stored. */
    private suspend fun storePicture(analysis: KodiBackupAnalyzer.Analysis, textures: KodiTextureResolver, mapper: KodiPathMapper, art: PendingArt): Boolean {
        val size = when (art.kind) {
            "poster", "banner" -> ArtworkStore.Size.POSTER
            "logo", "clearart" -> ArtworkStore.Size.LOGO
            "thumb" -> if (settings.storeEpisodeThumbs || art.ownerType != MyMediaDatabase.EPISODE) ArtworkStore.Size.THUMB else null
            "backdrop" -> if (settings.storeFanart) ArtworkStore.Size.BACKDROP else null
            else -> null
        }
        val isVideoFrame = art.url.startsWith("image://")
        // Without storing, a link is enough; a frame grab exists only in the cache, so it is stored anyway.
        if (size == null && !isVideoFrame) return false
        if (!settings.storeArtwork && !isVideoFrame && art.url.startsWith("http")) return false
        val target = size ?: ArtworkStore.Size.BACKDROP
        if (analysis.hasThumbnails) {
            for (candidate in textures.candidates(art.url)) {
                val bytes = analysis.backup.readOne(analysis.thumbnailsHome + candidate, MAX_PICTURE_BYTES) ?: continue
                val name = store.get().importBytes("kodi:" + KodiCrc.cacheKey(art.url), bytes, target)
                val origin = when {
                    art.url.startsWith("http") -> art.url
                    isVideoFrame -> null
                    else -> art.sourceRoot?.let { (root, rootTarget) ->
                        mapper.mapBelow(root, rootTarget, art.url)?.path
                    }
                }
                db.write { database ->
                    if (art.ownerType in setOf(MyMediaDatabase.MOVIE, MyMediaDatabase.SHOW) &&
                        MyMediaWriter.manual(database, art.ownerType, art.ownerId)) return@write
                    MyMediaWriter.setArtwork(database, art.ownerType, art.ownerId, ArtRef(art.kind, "stored", name, origin = origin ?: name, provider = "kodi"), overwrite = true)
                }
                return true
            }
        }
        return false
    }

    // ---- ScraperUrl alternatives (reference "Scraped alternatives") ---------------------------------

    fun scraperThumbs(text: String?): List<ArtChoiceInfo> {
        val value = text?.trim()?.takeIf(String::isNotEmpty) ?: return emptyList()
        if (!value.startsWith("<")) return if (value.startsWith("http")) listOf(ArtChoiceInfo("poster", value, provider = "kodi")) else emptyList()
        val out = mutableListOf<ArtChoiceInfo>()
        parse("<r>$value</r>") { parser ->
            if (parser.name.equals("thumb", true)) {
                val aspect = parser.getAttributeValue(null, "aspect")?.lowercase(Locale.ROOT)
                val preview = parser.getAttributeValue(null, "preview")
                val seasonType = parser.getAttributeValue(null, "type") == "season"
                val url = parser.nextText()?.trim()
                if (!url.isNullOrEmpty() && url.startsWith("http")) {
                    val kind = when {
                        seasonType -> "season"
                        aspect == null || aspect == "poster" -> "poster"
                        aspect == "landscape" -> "thumb"
                        aspect == "clearlogo" -> "logo"
                        aspect == "fanart" -> "backdrop"
                        else -> aspect
                    }
                    out += ArtChoiceInfo(kind, url, preview?.takeIf { it.startsWith("http") }, "kodi")
                }
            }
        }
        return out.filter { it.kind in setOf("poster", "backdrop", "logo", "thumb", "season") }
    }

    fun fanartThumbs(text: String?): List<ArtChoiceInfo> {
        val value = text?.trim()?.takeIf(String::isNotEmpty) ?: return emptyList()
        val out = mutableListOf<ArtChoiceInfo>()
        var base = ""
        parse("<r>$value</r>") { parser ->
            when (parser.name.lowercase(Locale.ROOT)) {
                "fanart" -> base = parser.getAttributeValue(null, "url").orEmpty()
                "thumb" -> {
                    val preview = parser.getAttributeValue(null, "preview")
                    val url = parser.nextText()?.trim().orEmpty()
                    val full = if (url.startsWith("http")) url else base + url
                    if (full.startsWith("http")) out += ArtChoiceInfo("backdrop", full,
                        preview?.let { if (it.startsWith("http")) it else base + it }?.takeIf { it.startsWith("http") }, "kodi")
                }
            }
        }
        return out
    }

    private fun parse(xml: String, onStart: (XmlPullParser) -> Unit) {
        val _ = runCatching {
            val parser = android.util.Xml.newPullParser()
            parser.setInput(StringReader(xml))
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) onStart(parser)
                event = parser.next()
            }
        }
    }

    private companion object {
        const val MAX_PICTURE_BYTES = 8 * 1024 * 1024
    }
}

// ---- small Kodi-database helpers ------------------------------------------------------------------

/** Replacement is confined to the actual mapped folder. An empty or unusable backup
 * must roll back instead of silently clearing a populated folder. */
internal fun SQLiteDatabase.replaceKodiRoot(libraryId: Long, rootId: Long, remember: Boolean): Boolean {
    val files = listLongs("SELECT id FROM media_file WHERE root_id=?", rootId)
    if (files.isEmpty()) return false
    MyMediaRemoval.removeFiles(this, libraryId, files, rememberWatched = remember)
    MyMediaRemoval.removeEmptyContainers(this)
    return true
}

internal fun SQLiteDatabase.checkReplacement(roots: Set<Long>) {
    for (id in roots) check(longValue("SELECT id FROM media_file WHERE root_id=? LIMIT 1", args(id)) != null) {
        "No usable replacement for Kodi folder"
    }
}

internal fun SQLiteDatabase.columns(table: String): Set<String> = runCatching {
    rawQuery("PRAGMA table_info($table)", null).use { c -> val out = mutableSetOf<String>(); while (c.moveToNext()) out += c.getString(1); out }
}.getOrDefault(emptySet())

internal fun SQLiteDatabase.count(sql: String, vararg arguments: Any): Int = runCatching {
    rawQuery(sql, arguments.map { it.toString() }.toTypedArray()).use { if (it.moveToFirst()) it.getInt(0) else 0 }
}.getOrDefault(0)

internal fun SQLiteDatabase.strings(sql: String): List<String> = runCatching {
    rawQuery(sql, null).use { c -> val out = mutableListOf<String>(); while (c.moveToNext()) if (!c.isNull(0)) out += c.getString(0); out }
}.getOrDefault(emptyList())

internal fun SQLiteDatabase.listLongs(sql: String, vararg arguments: Any): List<Long> =
    rawQuery(sql, arguments.map { it.toString() }.toTypedArray()).use { c -> val out = mutableListOf<Long>(); while (c.moveToNext()) out += c.getLong(0); out }

private fun Cursor.str(column: String): String? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString)?.takeIf(String::isNotBlank)
private fun Cursor.int(column: String): Int? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let { getString(it).toDoubleOrNull()?.toInt() }
private fun Cursor.int(index: Int): Int = if (isNull(index)) 0 else getInt(index)
private fun Cursor.dbl(column: String): Double? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let { getString(it).toDoubleOrNull() }
private fun Cursor.lngOrNull(column: String): Long? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let { getString(it).toDoubleOrNull()?.toLong() }
private fun <T> SQLiteDatabase.first(sql: String, arguments: Array<String>, map: (Cursor) -> T): T? = rawQuery(sql, arguments).use { if (it.moveToFirst()) map(it) else null }
private fun Cursor.lng(column: String): Long? = lngOrNull(column)

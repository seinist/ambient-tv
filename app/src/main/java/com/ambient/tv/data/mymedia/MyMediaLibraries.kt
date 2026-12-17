package com.ambient.tv.data.mymedia

import android.database.sqlite.SQLiteDatabase
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The library folders of "My Media": one library per type and name, any number of folders per
 * library (plan section 5.1). Removing a library or a folder is an explicit user action and the
 * only place besides the cleanup where entries are deleted.
 */
@Singleton
class MyMediaLibraries @Inject constructor(
    private val db: MyMediaDatabase,
    private val preferences: com.ambient.tv.data.local.AppPreferences,
    private val settings: MyMediaSettings,
) {

    /** The first library brings My Media's rows to Home, like signing in to a server does. */
    fun addDefaultHomeRows() {
        val system = com.ambient.tv.data.local.HomeRowDefinition.SYSTEM_MY_MEDIA
        if (settings.homeRowsOffered || preferences.homeRows.any { it.system == system }) return
        settings.homeRowsOffered = true
        // The same four rows a media server brings when it is set up.
        preferences.homeRows = preferences.homeRows + listOf("continue", "recent", "collections", "libraries").map { key ->
            com.ambient.tv.data.local.HomeRowDefinition(system = system, contentKey = key)
        }
    }

    suspend fun libraries(): List<Library> = if (!db.exists()) emptyList() else db.read { database -> loadLibraries(database) }

    fun librariesBlocking(): List<Library> = if (!db.exists()) emptyList() else db.readBlocking { database -> loadLibraries(database) }

    private fun loadLibraries(database: SQLiteDatabase): List<Library> {
        val roots = database.list("SELECT * FROM library_root ORDER BY id") { c ->
            LibraryRoot(
                id = c.lng("id")!!, libraryId = c.lng("library_id")!!, sourceId = c.str("source_id")!!, path = c.str("path")!!,
                singleShow = c.int("single_show") == 1,
                excluded = c.str("excluded").orEmpty().split('\n').filter(String::isNotBlank),
                lastScanAt = c.lng("last_scan_at"), lastScanResult = c.str("last_scan_result"),
            )
        }.groupBy { it.libraryId }
        return database.list("SELECT * FROM library ORDER BY sort, id") { c ->
            val id = c.lng("id")!!
            val type = LibraryType.of(c.str("type"))
            Library(
                id = id, name = c.str("name").orEmpty(), type = type, language = c.str("language"),
                preferLocal = c.int("prefer_local") != 0, autoUpdate = c.int("auto_update") != 0, roots = roots[id].orEmpty(),
            )
        }.map { library -> library.copy(
            itemCount = count(database, library, visibleOnly = true),
            unrecognizedCount = unrecognized(database, library),
            missingCount = database.longValue("""SELECT COUNT(*) FROM media_file f JOIN library_root r ON r.id=f.root_id
                WHERE r.library_id=? AND f.state='missing'""", args(library.id))?.toInt() ?: 0,
        ) }
    }

    private fun count(database: SQLiteDatabase, library: Library, visibleOnly: Boolean): Int {
        val states = if (visibleOnly) "AND match_state IN ('matched','pending')" else ""
        return when (library.type) {
            LibraryType.MOVIES -> database.longValue("SELECT COUNT(*) FROM movie WHERE library_id=? $states", args(library.id))
            LibraryType.SHOWS -> database.longValue("SELECT COUNT(*) FROM show WHERE library_id=? $states", args(library.id))
            LibraryType.MUSIC -> database.longValue("SELECT COUNT(*) FROM album WHERE library_id=?", args(library.id))
        }?.toInt() ?: 0
    }

    private fun unrecognized(database: SQLiteDatabase, library: Library): Int = when (library.type) {
        LibraryType.MOVIES -> database.longValue("SELECT COUNT(*) FROM movie WHERE library_id=? AND match_state IN ('uncertain','unmatched')", args(library.id))
        LibraryType.SHOWS -> database.longValue("SELECT COUNT(*) FROM show WHERE library_id=? AND match_state IN ('uncertain','unmatched')", args(library.id))
        LibraryType.MUSIC -> 0L
    }?.toInt() ?: 0

    suspend fun create(name: String, type: LibraryType, language: String?, preferLocal: Boolean): Long = db.write { database ->
        val sort = (database.longValue("SELECT MAX(sort) FROM library") ?: 0L) + 1
        database.insert("library", null, values("name" to name.trim().take(80).ifBlank { type.key }, "type" to type.key,
            "language" to language, "prefer_local" to preferLocal, "auto_update" to true, "sort" to sort,
            "created_at" to System.currentTimeMillis()))
    }

    suspend fun update(id: Long, name: String? = null, language: String? = null, preferLocal: Boolean? = null, autoUpdate: Boolean? = null) =
        db.write { database ->
            val changes = android.content.ContentValues()
            name?.trim()?.take(80)?.takeIf(String::isNotEmpty)?.let { changes.put("name", it) }
            language?.let { changes.put("language", it.ifBlank { null }) }
            preferLocal?.let { changes.put("prefer_local", if (it) 1 else 0) }
            autoUpdate?.let { changes.put("auto_update", if (it) 1 else 0) }
            if (changes.size() > 0) database.update("library", changes, "id=?", args(id))
        }

    /** Adds a folder; the same folder twice in one library is one folder. Returns its id. */
    suspend fun addRoot(libraryId: Long, sourceId: String, path: String, singleShow: Boolean = false, excluded: List<String> = emptyList()): Long =
        db.write { database ->
            database.insertWithOnConflict("library_root", null, values("library_id" to libraryId, "source_id" to sourceId,
                "path" to path, "single_show" to singleShow, "excluded" to excluded.joinToString("\n")), SQLiteDatabase.CONFLICT_IGNORE)
            database.longValue("SELECT id FROM library_root WHERE library_id=? AND source_id=? AND path=?", args(libraryId, sourceId, path))!!
        }

    /** Removes a folder and every entry of it. */
    suspend fun removeRoot(rootId: Long) = db.write { database ->
        val libraryId = database.longValue("SELECT library_id FROM library_root WHERE id=?", args(rootId)) ?: return@write
        val files = database.list("SELECT id FROM media_file WHERE root_id=?", args(rootId)) { it.getLong(0) }
        MyMediaRemoval.removeFiles(database, libraryId, files)
        database.delete("show_folder", "root_id=?", args(rootId))
        database.delete("library_root", "id=?", args(rootId))
        MyMediaRemoval.removeEmptyContainers(database)
    }

    /** Removes a library with everything in it. */
    suspend fun remove(libraryId: Long) = db.write { database ->
        listOf(MyMediaDatabase.MOVIE to "movie", MyMediaDatabase.SHOW to "show", MyMediaDatabase.ARTIST to "artist", MyMediaDatabase.ALBUM to "album")
            .forEach { (owner, table) ->
                database.list("SELECT id FROM $table WHERE library_id=?", args(libraryId)) { it.getLong(0) }
                    .forEach { database.deleteOwnerData(owner, it) }
            }
        database.list("SELECT e.id FROM episode e JOIN show s ON s.id=e.show_id WHERE s.library_id=?", args(libraryId)) { it.getLong(0) }
            .forEach { database.deleteOwnerData(MyMediaDatabase.EPISODE, it) }
        database.list("SELECT se.id FROM season se JOIN show s ON s.id=se.show_id WHERE s.library_id=?", args(libraryId)) { it.getLong(0) }
            .forEach { database.deleteOwnerData(MyMediaDatabase.SEASON, it) }
        database.list("SELECT t.id FROM track t JOIN album a ON a.id=t.album_id WHERE a.library_id=?", args(libraryId)) { it.getLong(0) }
            .forEach { database.deleteOwnerData(MyMediaDatabase.TRACK, it) }
        database.delete("library", "id=?", args(libraryId))
        MyMediaRemoval.removeEmptyContainers(database)
    }

    suspend fun library(id: Long): Library? = libraries().firstOrNull { it.id == id }
}

/** Deletion of entries, used only by explicit removal and by the manual cleanup. */
internal object MyMediaRemoval {
    /** Removes the files and the entries that have no other file left. */
    fun removeFiles(database: SQLiteDatabase, libraryId: Long, fileIds: Collection<Long>, rememberWatched: Boolean = false) {
        fileIds.chunked(400).forEach { chunk ->
            val inList = chunk.joinToString(",")
            // An extra alone cannot keep a movie playable.
            database.list("""SELECT DISTINCT movie_id FROM movie_file WHERE file_id IN ($inList)
                AND movie_id NOT IN (SELECT movie_id FROM movie_file WHERE role<>'extra' AND file_id NOT IN ($inList))""") { it.getLong(0) }
                .forEach { movieId ->
                    if (rememberWatched) remember(database, MyMediaDatabase.MOVIE, movieId, MyMediaWriter.externalIds(database, MyMediaDatabase.MOVIE, movieId))
                    // Release only unshared extra records. No source file is removed.
                    database.execSQL("""DELETE FROM media_file WHERE id IN
                        (SELECT file_id FROM movie_file WHERE movie_id=? AND role='extra')
                        AND NOT EXISTS (SELECT 1 FROM movie_file mf WHERE mf.file_id=media_file.id AND mf.movie_id<>?)
                        AND NOT EXISTS (SELECT 1 FROM episode e WHERE e.file_id=media_file.id)
                        AND NOT EXISTS (SELECT 1 FROM track t WHERE t.file_id=media_file.id)""", arrayOf(movieId, movieId))
                    database.deleteOwnerData(MyMediaDatabase.MOVIE, movieId)
                    database.delete("movie", "id=?", args(movieId))
                }
            database.list("SELECT id, show_id, season_no, episode_no FROM episode WHERE file_id IN ($inList)") {
                listOf(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3))
            }.forEach { (episodeId, showId, season, number) ->
                if (rememberWatched) {
                    MyMediaWriter.externalIds(database, MyMediaDatabase.SHOW, showId)["tmdb"]?.let { tmdb ->
                        remember(database, MyMediaDatabase.EPISODE, episodeId,
                            mapOf("tmdb" to MyMediaWatchedMemory.episodeKey(tmdb, season.toInt(), number.toInt())))
                    }
                }
                database.deleteOwnerData(MyMediaDatabase.EPISODE, episodeId)
                database.delete("episode", "id=?", args(episodeId))
            }
            database.list("SELECT id FROM track WHERE file_id IN ($inList)") { it.getLong(0) }.forEach { trackId ->
                database.deleteOwnerData(MyMediaDatabase.TRACK, trackId)
                database.delete("track", "id=?", args(trackId))
            }
            database.execSQL("DELETE FROM media_file WHERE id IN ($inList)")
        }
    }

    private fun remember(database: SQLiteDatabase, ownerType: String, ownerId: Long, ids: Map<String, String>) {
        val state = database.first("SELECT play_count, last_played FROM play_state WHERE owner_type=? AND owner_id=?", args(ownerType, ownerId)) {
            it.getInt(0) to it.lng("last_played")
        } ?: return
        MyMediaWatchedMemory.remember(database, ownerType, ids, state.first, state.second)
    }

    /** Seasons, shows, albums, artists and sets that lost their last entry; orphaned people, genres and tags. */
    fun removeEmptyContainers(database: SQLiteDatabase): Int {
        var removed = 0
        database.list("SELECT id FROM season WHERE id NOT IN (SELECT season_id FROM episode)") { it.getLong(0) }.forEach {
            database.deleteOwnerData(MyMediaDatabase.SEASON, it); database.delete("season", "id=?", args(it)); removed++
        }
        database.list("SELECT id FROM show WHERE id NOT IN (SELECT show_id FROM episode)") { it.getLong(0) }.forEach {
            database.deleteOwnerData(MyMediaDatabase.SHOW, it); database.delete("show", "id=?", args(it)); removed++
        }
        database.list("SELECT id FROM album WHERE id NOT IN (SELECT album_id FROM track)") { it.getLong(0) }.forEach {
            database.deleteOwnerData(MyMediaDatabase.ALBUM, it); database.delete("album", "id=?", args(it)); removed++
        }
        database.list("SELECT id FROM artist WHERE id NOT IN (SELECT artist_id FROM album)") { it.getLong(0) }.forEach {
            database.deleteOwnerData(MyMediaDatabase.ARTIST, it); database.delete("artist", "id=?", args(it)); removed++
        }
        database.list("SELECT id FROM movie_set WHERE id NOT IN (SELECT set_id FROM movie WHERE set_id IS NOT NULL)") { it.getLong(0) }.forEach {
            database.deleteOwnerData(MyMediaDatabase.SET, it); database.delete("movie_set", "id=?", args(it)); removed++
        }
        database.execSQL("DELETE FROM person WHERE id NOT IN (SELECT person_id FROM credit)")
        database.execSQL("DELETE FROM genre WHERE id NOT IN (SELECT genre_id FROM genre_link)")
        database.execSQL("DELETE FROM tag WHERE id NOT IN (SELECT tag_id FROM tag_link)")
        return removed
    }
}

/**
 * Which file a playable "My Media" id plays, remembered whenever an entry is shown, so that the
 * Files machinery (reachability, Wake-on-LAN, recovery) can serve "My Media" ids without opening
 * the database on the caller's thread.
 */
object MyMediaPlaybackIndex {
    /** [missing]: the last scan did not find the file (source offline or file gone). */
    data class Target(val sourceId: String, val path: String, val missing: Boolean = false)

    private val targets = ConcurrentHashMap<String, Target>()

    fun remember(key: String, sourceId: String, path: String, missing: Boolean = false) {
        if (targets.size > MAX) targets.clear()
        targets[key] = Target(sourceId, path, missing)
    }

    /** The detail page shows "source offline" for an entry whose file the last scan missed. */
    fun missing(key: String): Boolean = targets[key]?.missing == true

    fun target(key: String): Target? = targets[key]

    fun sourceOf(key: String): String? = targets[key]?.sourceId

    private const val MAX = 50_000
}

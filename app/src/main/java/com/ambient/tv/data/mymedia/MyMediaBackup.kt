package com.ambient.tv.data.mymedia

import android.database.sqlite.SQLiteDatabase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable

/**
 * My Media in the settings backup (plan section 14): the libraries with their folders, the
 * options and the watched state by external id. Pictures and the metadata stay out; they are
 * read and fetched again, so the backup stays small enough for companion sync.
 */
@Serializable
data class MyMediaBackupData(
    val libraries: List<Library> = emptyList(),
    val settings: Map<String, String> = emptyMap(),
    val watched: List<Watched> = emptyList(),
) {
    @Serializable
    data class Library(val name: String, val type: String, val language: String? = null, val preferLocal: Boolean = true,
                       val autoUpdate: Boolean = true, val roots: List<Root> = emptyList())

    @Serializable
    data class Root(val sourceId: String, val path: String, val singleShow: Boolean = false, val excluded: String = "")

    /** [value] is the external id; for episodes `<show tmdb>:<season>:<episode>` (see MyMediaWatchedMemory). */
    @Serializable
    data class Watched(val ownerType: String, val provider: String, val value: String, val playCount: Int, val lastPlayed: Long? = null)
}

@Singleton
class MyMediaBackup @Inject constructor(
    private val db: MyMediaDatabase,
    private val settings: MyMediaSettings,
    private val work: dagger.Lazy<MyMediaWork>? = null,
) {
    /** Null when My Media was never set up. Runs on the caller's (background) thread. */
    fun export(): MyMediaBackupData? {
        if (!db.exists()) return null
        return db.readBlocking { database ->
            val libraries = database.list("SELECT id, name, type, language, prefer_local, auto_update FROM library ORDER BY sort, id") { c ->
                c.getLong(0) to MyMediaBackupData.Library(c.getString(1), c.getString(2), c.str("language"), c.getInt(4) == 1, c.getInt(5) == 1)
            }.map { (id, library) ->
                library.copy(roots = database.list("SELECT source_id, path, single_show, excluded FROM library_root WHERE library_id=? ORDER BY id", args(id)) {
                    MyMediaBackupData.Root(it.getString(0), it.getString(1), it.getInt(2) == 1, it.getString(3).orEmpty())
                })
            }
            if (libraries.isEmpty()) return@readBlocking null
            MyMediaBackupData(libraries, settings.export(), watched(database))
        }
    }

    private fun watched(database: SQLiteDatabase): List<MyMediaBackupData.Watched> {
        val out = mutableListOf<MyMediaBackupData.Watched>()
        database.list("""SELECT e.provider, e.value, p.play_count, p.last_played FROM play_state p
            JOIN external_id e ON e.owner_type=p.owner_type AND e.owner_id=p.owner_id
            WHERE p.owner_type='movie' AND p.play_count>0""") {
            MyMediaBackupData.Watched(MyMediaDatabase.MOVIE, it.getString(0), it.getString(1), it.getInt(2), it.lng("last_played"))
        }.let(out::addAll)
        database.list("""SELECT x.value, ep.season_no, ep.episode_no, p.play_count, p.last_played FROM play_state p
            JOIN episode ep ON ep.id=p.owner_id JOIN external_id x ON x.owner_type='show' AND x.owner_id=ep.show_id AND x.provider='tmdb'
            WHERE p.owner_type='episode' AND p.play_count>0""") {
            MyMediaBackupData.Watched(MyMediaDatabase.EPISODE, "tmdb", MyMediaWatchedMemory.episodeKey(it.getString(0), it.getInt(1), it.getInt(2)),
                it.getInt(3), it.lng("last_played"))
        }.let(out::addAll)
        database.list("SELECT owner_type, provider, value, play_count, last_played FROM watched_memory") {
            MyMediaBackupData.Watched(it.getString(0), it.getString(1), it.getString(2), it.getInt(3), it.lng("last_played"))
        }.let(out::addAll)
        return out.distinctBy { Triple(it.ownerType, it.provider, it.value) }.take(MAX_WATCHED)
    }

    /**
     * Adds the backup's libraries and folders that are missing here and its watched state: on an
     * entry that exists now right away, otherwise when the title turns up. Writes nothing when
     * everything is already in place (companion sync imports often).
     */
    fun import(data: MyMediaBackupData, knownSources: Set<String>) {
        settings.import(data.settings)
        if (data.libraries.isEmpty()) return
        if (db.exists() && !needsImport(data, knownSources)) return
        runBlocking {
            db.write { database ->
                for (library in data.libraries) {
                    val type = LibraryType.of(library.type)
                    val libraryId = database.longValue("SELECT id FROM library WHERE type=? AND name=?", args(type.key, library.name))
                        ?: database.insert("library", null, values("name" to library.name.take(80), "type" to type.key, "language" to library.language,
                            "prefer_local" to library.preferLocal, "auto_update" to library.autoUpdate,
                            "sort" to ((database.longValue("SELECT MAX(sort) FROM library") ?: 0L) + 1), "created_at" to System.currentTimeMillis()))
                    library.roots.filter { it.sourceId in knownSources }.forEach { root ->
                        database.insertWithOnConflict("library_root", null, values("library_id" to libraryId, "source_id" to root.sourceId,
                            "path" to root.path, "single_show" to root.singleShow, "excluded" to root.excluded), SQLiteDatabase.CONFLICT_IGNORE)
                    }
                }
                for (item in data.watched) {
                    if (item.playCount <= 0) continue
                    val owner = ownerOf(database, item)
                    if (owner != null) {
                        database.insertWithOnConflict("play_state", null, values("owner_type" to item.ownerType, "owner_id" to owner,
                            "play_count" to item.playCount, "last_played" to item.lastPlayed, "position_ms" to 0L), SQLiteDatabase.CONFLICT_IGNORE)
                    } else {
                        database.insertWithOnConflict("watched_memory", null, values("owner_type" to item.ownerType, "provider" to item.provider,
                            "value" to item.value, "play_count" to item.playCount, "last_played" to item.lastPlayed), SQLiteDatabase.CONFLICT_IGNORE)
                    }
                }
            }
        }
        // A first library from a backup: the updates (start, source online, interval) begin without a restart.
        work?.get()?.start()
    }

    private fun needsImport(data: MyMediaBackupData, knownSources: Set<String>): Boolean = db.readBlocking { database ->
        data.libraries.any { library ->
            val id = database.longValue("SELECT id FROM library WHERE type=? AND name=?", args(LibraryType.of(library.type).key, library.name))
            id == null || library.roots.any { root -> root.sourceId in knownSources &&
                database.longValue("SELECT id FROM library_root WHERE library_id=? AND source_id=? AND path=?", args(id, root.sourceId, root.path)) == null }
        } || data.watched.any { item ->
            val owner = ownerOf(database, item)
            if (owner != null) database.longValue("SELECT play_count FROM play_state WHERE owner_type=? AND owner_id=?", args(item.ownerType, owner)) == null
            else database.longValue("SELECT play_count FROM watched_memory WHERE owner_type=? AND provider=? AND value=?",
                args(item.ownerType, item.provider, item.value)) == null
        }
    }

    private fun ownerOf(database: SQLiteDatabase, item: MyMediaBackupData.Watched): Long? = when (item.ownerType) {
        MyMediaDatabase.MOVIE -> database.longValue("SELECT owner_id FROM external_id WHERE owner_type='movie' AND provider=? AND value=? LIMIT 1",
            args(item.provider, item.value))
        MyMediaDatabase.EPISODE -> {
            val parts = item.value.split(':')
            if (parts.size != 3) null else database.longValue("""SELECT ep.id FROM episode ep JOIN external_id x ON x.owner_type='show'
                AND x.owner_id=ep.show_id AND x.provider='tmdb' WHERE x.value=? AND ep.season_no=? AND ep.episode_no=? LIMIT 1""",
                args(parts[0], parts[1], parts[2]))
        }
        else -> null
    }

    private companion object {
        const val MAX_WATCHED = 20_000
    }
}

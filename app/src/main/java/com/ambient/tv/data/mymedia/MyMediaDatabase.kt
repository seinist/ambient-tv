package com.ambient.tv.data.mymedia

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The "My Media" library (`my_media.db`). Kodi's databases are only an import source and are
 * never opened live; this is the library's own and only store.
 *
 * Identity: a file is `(source_id, path)`; a movie, episode or track hangs on its file, a show on
 * its folders. Row ids are technical and change when a library is rebuilt.
 *
 * Writes are serialized by one lock and run in transactions; reads run concurrently (WAL).
 * [revision] increases after every committed write, so caches and screens can refresh.
 */
@Singleton
class MyMediaDatabase @Inject constructor(@ApplicationContext private val context: Context) {
    private val helper = Helper(context)

    /**
     * Whether a library was ever set up. Readers check this first, so the database file is only
     * created by the first write and users without "My Media" never get one.
     */
    fun exists(): Boolean = context.getDatabasePath(NAME).exists()
    private val writeLock = Mutex()
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /** A read on the IO dispatcher; never inside [write]. */
    suspend fun <T> read(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) { block(helper.readableDatabase) }

    /** One transaction under the write lock; nothing is kept when [block] throws. */
    suspend fun <T> write(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        writeLock.withLock {
            val db = helper.writableDatabase
            db.beginTransaction()
            val result = try {
                block(db).also { db.setTransactionSuccessful() }
            } finally {
                db.endTransaction()
            }
            _revision.update { it + 1 }
            result
        }
    }

    /** Blocking read for callers that already run off the main thread (tests, importers). */
    fun <T> readBlocking(block: (SQLiteDatabase) -> T): T = block(helper.readableDatabase)

    /** File of the database, for the size shown in Settings › Storage and for backups. */
    fun file(): java.io.File = context.getDatabasePath(NAME)

    /** Shrinks the file after a cleanup; outside a transaction by definition. */
    suspend fun vacuum() = withContext(Dispatchers.IO) {
        writeLock.withLock { helper.writableDatabase.execSQL("VACUUM") }
    }

    private class Helper(context: Context) : SQLiteOpenHelper(context, NAME, null, VERSION) {
        init { setWriteAheadLoggingEnabled(true) }

        override fun onConfigure(db: SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            SCHEMA.forEach(db::execSQL)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Version 1 is the first schema; later versions add their steps here.
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            throw android.database.sqlite.SQLiteException("my_media.db is newer than this app ($oldVersion > $newVersion)")
        }
    }

    companion object {
        const val NAME = "my_media.db"
        const val VERSION = 1

        // Owner types of the tables that serve every kind of entry.
        const val MOVIE = "movie"
        const val SHOW = "show"
        const val SEASON = "season"
        const val EPISODE = "episode"
        const val SET = "set"
        const val PERSON = "person"
        const val ARTIST = "artist"
        const val ALBUM = "album"
        const val TRACK = "track"

        internal val SCHEMA = listOf(
            """CREATE TABLE library(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, type TEXT NOT NULL,
                language TEXT, prefer_local INTEGER NOT NULL DEFAULT 1, auto_update INTEGER NOT NULL DEFAULT 1,
                sort INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)""",
            """CREATE TABLE library_root(id INTEGER PRIMARY KEY AUTOINCREMENT,
                library_id INTEGER NOT NULL REFERENCES library(id) ON DELETE CASCADE,
                source_id TEXT NOT NULL, path TEXT NOT NULL, single_show INTEGER NOT NULL DEFAULT 0,
                excluded TEXT NOT NULL DEFAULT '', last_scan_at INTEGER, last_scan_result TEXT,
                UNIQUE(library_id, source_id, path))""",
            """CREATE TABLE media_file(id INTEGER PRIMARY KEY AUTOINCREMENT,
                root_id INTEGER NOT NULL REFERENCES library_root(id) ON DELETE CASCADE,
                source_id TEXT NOT NULL, path TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL DEFAULT 0,
                mtime INTEGER NOT NULL DEFAULT 0, state TEXT NOT NULL DEFAULT 'present', missing_since INTEGER,
                first_seen_at INTEGER NOT NULL, stream_json TEXT, UNIQUE(source_id, path))""",
            "CREATE INDEX media_file_root ON media_file(root_id, state)",
            """CREATE TABLE movie_set(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL UNIQUE COLLATE NOCASE,
                summary TEXT, tmdb_id TEXT)""",
            """CREATE TABLE movie(id INTEGER PRIMARY KEY AUTOINCREMENT,
                library_id INTEGER NOT NULL REFERENCES library(id) ON DELETE CASCADE,
                set_id INTEGER REFERENCES movie_set(id) ON DELETE SET NULL,
                title TEXT NOT NULL, sort_title TEXT, original_title TEXT, year INTEGER, premiered TEXT, summary TEXT,
                tagline TEXT, content_rating TEXT, studio TEXT, country TEXT, runtime_s INTEGER, rating REAL, votes INTEGER,
                user_rating INTEGER, trailer TEXT, match_state TEXT NOT NULL, match_source TEXT NOT NULL, match_score INTEGER,
                search_text TEXT NOT NULL DEFAULT '', added_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                scraped_at INTEGER, scrape_attempts INTEGER NOT NULL DEFAULT 0, next_scrape_at INTEGER, last_error TEXT)""",
            "CREATE INDEX movie_library ON movie(library_id, match_state)",
            """CREATE TABLE movie_file(movie_id INTEGER NOT NULL REFERENCES movie(id) ON DELETE CASCADE,
                file_id INTEGER NOT NULL REFERENCES media_file(id) ON DELETE CASCADE,
                role TEXT NOT NULL DEFAULT 'default', part INTEGER NOT NULL DEFAULT 1, label TEXT,
                PRIMARY KEY(movie_id, file_id))""",
            "CREATE INDEX movie_file_file ON movie_file(file_id)",
            """CREATE TABLE show(id INTEGER PRIMARY KEY AUTOINCREMENT,
                library_id INTEGER NOT NULL REFERENCES library(id) ON DELETE CASCADE,
                title TEXT NOT NULL, sort_title TEXT, original_title TEXT, year INTEGER, premiered TEXT, summary TEXT,
                content_rating TEXT, studio TEXT, status TEXT, rating REAL, votes INTEGER, user_rating INTEGER,
                match_state TEXT NOT NULL, match_source TEXT NOT NULL, match_score INTEGER,
                search_text TEXT NOT NULL DEFAULT '', added_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                scraped_at INTEGER, scrape_attempts INTEGER NOT NULL DEFAULT 0, next_scrape_at INTEGER, last_error TEXT,
                checked_at INTEGER)""",
            "CREATE INDEX show_library ON show(library_id, match_state)",
            """CREATE TABLE show_folder(show_id INTEGER NOT NULL REFERENCES show(id) ON DELETE CASCADE,
                root_id INTEGER NOT NULL REFERENCES library_root(id) ON DELETE CASCADE,
                source_id TEXT NOT NULL, path TEXT NOT NULL, PRIMARY KEY(source_id, path))""",
            "CREATE INDEX show_folder_show ON show_folder(show_id)",
            """CREATE TABLE season(id INTEGER PRIMARY KEY AUTOINCREMENT,
                show_id INTEGER NOT NULL REFERENCES show(id) ON DELETE CASCADE,
                number INTEGER NOT NULL, title TEXT, summary TEXT, UNIQUE(show_id, number))""",
            """CREATE TABLE episode(id INTEGER PRIMARY KEY AUTOINCREMENT,
                show_id INTEGER NOT NULL REFERENCES show(id) ON DELETE CASCADE,
                season_id INTEGER NOT NULL REFERENCES season(id) ON DELETE CASCADE,
                file_id INTEGER REFERENCES media_file(id) ON DELETE SET NULL,
                season_no INTEGER NOT NULL, episode_no INTEGER NOT NULL, episode_end INTEGER,
                title TEXT, summary TEXT, aired TEXT, runtime_s INTEGER, rating REAL, votes INTEGER, user_rating INTEGER,
                display_season INTEGER, display_episode INTEGER,
                match_state TEXT NOT NULL, match_source TEXT NOT NULL, added_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)""",
            "CREATE INDEX episode_show ON episode(show_id, season_no, episode_no)",
            "CREATE INDEX episode_season ON episode(season_id)",
            "CREATE INDEX episode_file ON episode(file_id)",
            "CREATE INDEX episode_added ON episode(added_at)",
            """CREATE TABLE external_id(owner_type TEXT NOT NULL, owner_id INTEGER NOT NULL, provider TEXT NOT NULL,
                value TEXT NOT NULL, PRIMARY KEY(owner_type, owner_id, provider))""",
            "CREATE INDEX external_id_value ON external_id(provider, value)",
            "CREATE TABLE person(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, tmdb_id TEXT, image_url TEXT)",
            "CREATE INDEX person_name ON person(name)",
            "CREATE INDEX person_tmdb ON person(tmdb_id)",
            """CREATE TABLE credit(owner_type TEXT NOT NULL, owner_id INTEGER NOT NULL,
                person_id INTEGER NOT NULL REFERENCES person(id) ON DELETE CASCADE,
                role TEXT NOT NULL, character TEXT, sort INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX credit_owner ON credit(owner_type, owner_id)",
            "CREATE INDEX credit_person ON credit(person_id)",
            "CREATE TABLE genre(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE COLLATE NOCASE)",
            """CREATE TABLE genre_link(owner_type TEXT NOT NULL, owner_id INTEGER NOT NULL,
                genre_id INTEGER NOT NULL REFERENCES genre(id) ON DELETE CASCADE, PRIMARY KEY(owner_type, owner_id, genre_id))""",
            "CREATE INDEX genre_link_genre ON genre_link(genre_id)",
            "CREATE TABLE tag(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE COLLATE NOCASE)",
            """CREATE TABLE tag_link(owner_type TEXT NOT NULL, owner_id INTEGER NOT NULL,
                tag_id INTEGER NOT NULL REFERENCES tag(id) ON DELETE CASCADE, PRIMARY KEY(owner_type, owner_id, tag_id))""",
            """CREATE TABLE artwork(owner_type TEXT NOT NULL, owner_id INTEGER NOT NULL, kind TEXT NOT NULL,
                ref_type TEXT NOT NULL, ref TEXT NOT NULL, origin TEXT, width INTEGER, height INTEGER, provider TEXT,
                user_chosen INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(owner_type, owner_id, kind))""",
            """CREATE TABLE artwork_choice(owner_type TEXT NOT NULL, owner_id INTEGER NOT NULL, kind TEXT NOT NULL,
                url TEXT NOT NULL, preview TEXT, provider TEXT, language TEXT, width INTEGER, height INTEGER, rating REAL,
                PRIMARY KEY(owner_type, owner_id, kind, url))""",
            """CREATE TABLE field_lock(owner_type TEXT NOT NULL, owner_id INTEGER NOT NULL, field TEXT NOT NULL,
                user_value TEXT, PRIMARY KEY(owner_type, owner_id, field))""",
            """CREATE TABLE play_state(owner_type TEXT NOT NULL, owner_id INTEGER NOT NULL,
                position_ms INTEGER NOT NULL DEFAULT 0, duration_ms INTEGER NOT NULL DEFAULT 0, part INTEGER NOT NULL DEFAULT 1,
                play_count INTEGER NOT NULL DEFAULT 0, last_played INTEGER, PRIMARY KEY(owner_type, owner_id))""",
            "CREATE INDEX play_state_recent ON play_state(last_played)",
            """CREATE TABLE watched_memory(owner_type TEXT NOT NULL, provider TEXT NOT NULL, value TEXT NOT NULL,
                play_count INTEGER NOT NULL, last_played INTEGER, PRIMARY KEY(owner_type, provider, value))""",
            """CREATE TABLE import_run(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, started_at INTEGER NOT NULL,
                finished_at INTEGER, fingerprint TEXT, summary_json TEXT)""",
            """CREATE TABLE artist(id INTEGER PRIMARY KEY AUTOINCREMENT,
                library_id INTEGER NOT NULL REFERENCES library(id) ON DELETE CASCADE,
                name TEXT NOT NULL COLLATE NOCASE, sort_name TEXT, mbid TEXT, summary TEXT,
                search_text TEXT NOT NULL DEFAULT '', UNIQUE(library_id, name))""",
            """CREATE TABLE album(id INTEGER PRIMARY KEY AUTOINCREMENT,
                library_id INTEGER NOT NULL REFERENCES library(id) ON DELETE CASCADE,
                artist_id INTEGER NOT NULL REFERENCES artist(id) ON DELETE CASCADE,
                title TEXT NOT NULL COLLATE NOCASE, year INTEGER, mbid TEXT, compilation INTEGER NOT NULL DEFAULT 0,
                folder_source_id TEXT, folder_path TEXT, search_text TEXT NOT NULL DEFAULT '', added_at INTEGER NOT NULL,
                UNIQUE(library_id, artist_id, title))""",
            """CREATE TABLE track(id INTEGER PRIMARY KEY AUTOINCREMENT,
                album_id INTEGER NOT NULL REFERENCES album(id) ON DELETE CASCADE,
                file_id INTEGER REFERENCES media_file(id) ON DELETE SET NULL,
                title TEXT NOT NULL, artist TEXT, track_no INTEGER, disc_no INTEGER, duration_ms INTEGER, mbid TEXT,
                added_at INTEGER NOT NULL)""",
            "CREATE INDEX track_album ON track(album_id, disc_no, track_no)",
            "CREATE INDEX track_file ON track(file_id)",
        )
    }
}

// ---- small cursor and statement helpers --------------------------------------------------------

internal fun Cursor.str(column: String): String? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString)
internal fun Cursor.lng(column: String): Long? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getLong)
internal fun Cursor.int(column: String): Int? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getInt)
internal fun Cursor.dbl(column: String): Double? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getDouble)

internal inline fun <T> SQLiteDatabase.list(sql: String, args: Array<String> = emptyArray(), map: (Cursor) -> T): List<T> =
    rawQuery(sql, args).use { cursor ->
        val out = ArrayList<T>(cursor.count.coerceAtLeast(0))
        while (cursor.moveToNext()) out += map(cursor)
        out
    }

internal inline fun <T> SQLiteDatabase.first(sql: String, args: Array<String> = emptyArray(), map: (Cursor) -> T): T? =
    rawQuery(sql, args).use { cursor -> if (cursor.moveToFirst()) map(cursor) else null }

internal fun SQLiteDatabase.longValue(sql: String, args: Array<String> = emptyArray()): Long? =
    rawQuery(sql, args).use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null }

internal fun values(vararg pairs: Pair<String, Any?>): ContentValues = ContentValues(pairs.size).apply {
    pairs.forEach { (key, value) ->
        when (value) {
            null -> putNull(key)
            is String -> put(key, value)
            is Int -> put(key, value)
            is Long -> put(key, value)
            is Double -> put(key, value)
            is Float -> put(key, value.toDouble())
            is Boolean -> put(key, if (value) 1 else 0)
            is ByteArray -> put(key, value)
            else -> put(key, value.toString())
        }
    }
}

internal fun args(vararg values: Any?): Array<String> = values.map { it?.toString().orEmpty() }.toTypedArray()

/** Removes everything that hangs on an owner by type and id; the owner's own row is the caller's. */
internal fun SQLiteDatabase.deleteOwnerData(ownerType: String, ownerId: Long, keepPlayState: Boolean = false) {
    val where = "owner_type=? AND owner_id=?"
    val a = args(ownerType, ownerId)
    delete("external_id", where, a)
    delete("credit", where, a)
    delete("genre_link", where, a)
    delete("tag_link", where, a)
    delete("artwork", where, a)
    delete("artwork_choice", where, a)
    delete("field_lock", where, a)
    if (!keepPlayState) delete("play_state", where, a)
}

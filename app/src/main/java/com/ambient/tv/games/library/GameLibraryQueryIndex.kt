package com.ambient.tv.games.library

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal

/**
 * Rebuildable display projection of the ROM index and portable choices. No ROM, credential or
 * independent user state lives here. The source tables/preferences remain the export contract.
 * Access is serialized by GameLibraryRepository; projection and scanner writes share a transaction.
 */
internal object GameLibraryQueryIndex {
    // Bump when title/search/system-label/eligibility rules change, so old projections rebuild without a NAS scan.
    // Repair old projections whose signature could have been stamped from a later configuration.
    const val POLICY_VERSION = 14

    fun create(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE game_query (
            file_id TEXT NOT NULL PRIMARY KEY, folder_id TEXT NOT NULL, system_id TEXT NOT NULL,
            favorite INTEGER NOT NULL, last_played INTEGER NOT NULL, custom_title TEXT,folder_depth INTEGER NOT NULL,
            title_auto TEXT NOT NULL,title_internal TEXT NOT NULL,title_filename TEXT NOT NULL,
            sort_auto BLOB NOT NULL,sort_internal BLOB NOT NULL,sort_filename BLOB NOT NULL,
            sort_system BLOB NOT NULL,
            search_auto TEXT NOT NULL,search_internal TEXT NOT NULL,search_filename TEXT NOT NULL,
            search_filename_raw TEXT NOT NULL,projection_stamp TEXT NOT NULL,
            metadata_title TEXT,metadata_year INTEGER,cover_path TEXT,backdrop_path TEXT,
            cover_width INTEGER,cover_height INTEGER,metadata_region TEXT,metadata_platform TEXT,
            search_mask_low INTEGER,search_mask_high INTEGER,metadata_category TEXT)""")
        createSearchMaskIndex(db)
        // Most browsing uses automatic titles. Avoid nine copies of every title/file id in
        // secondary indexes; uncommon internal/filename sorting stays in SQLite.
        db.execSQL("CREATE INDEX game_query_title_auto ON game_query(sort_auto,file_id)")
        db.execSQL("CREATE INDEX game_query_system_auto ON game_query(system_id,sort_auto,file_id)")
        db.execSQL("CREATE INDEX game_query_favorite_auto ON game_query(sort_auto,file_id) WHERE favorite=1")
        db.execSQL("CREATE INDEX game_query_recent ON game_query(last_played DESC,folder_depth DESC,file_id)")
        db.execSQL("CREATE TABLE game_query_metadata (id INTEGER NOT NULL PRIMARY KEY CHECK(id=1),signature TEXT NOT NULL)")
        createEntryLookupIndexes(db)
    }

    fun createEntryLookupIndexes(db: SQLiteDatabase) {
        // The primary key is folder-first: a single ROM can belong to several folders.
        // Keep these lookups non-unique and retain source-prefix lookup support.
        db.execSQL("CREATE INDEX IF NOT EXISTS game_entries_file ON game_entries(file_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS game_entries_source_path ON game_entries(source_id,path)")
        db.execSQL("DROP INDEX IF EXISTS game_entries_source")
    }

    /** Existing projections remain usable; NULL signatures always pass exact verification. */
    fun addSearchMasks(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE game_query ADD COLUMN search_mask_low INTEGER")
        db.execSQL("ALTER TABLE game_query ADD COLUMN search_mask_high INTEGER")
        createSearchMaskIndex(db)
    }

    private fun createSearchMaskIndex(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS ${GameSearchMask.INDEX} ON game_query(search_mask_low,search_mask_high)")
        // All normal projection writes replace the whole row. A direct search-key UPDATE
        // (repair or migration) must never leave a stale signature that excludes a match.
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS game_query_invalidate_search_mask
            AFTER UPDATE OF search_auto,search_internal,search_filename,search_filename_raw ON game_query
            BEGIN UPDATE game_query SET search_mask_low=NULL,search_mask_high=NULL WHERE rowid=NEW.rowid; END""")
    }

    /**
     * The old order index remains preferable for small, bounded and selective-section reads.
     * Probe the narrow covering index first and avoid a large temporary candidate set.
     * All of this runs under the same catalog ownership as the subsequent exact query.
     */
    fun searchMask(db: SQLiteDatabase, query: GameLibraryQuery, signal: CancellationSignal?): GameSearchMask? {
        if (query.section != "all" || query.limit != null || query.fileId != null ||
            query.folderId != null || query.afterFileId != null || query.search.isBlank()) return null
        val mask = GameSearchMask.forSearch(gameSearchKey(query.search))?.takeIf { it.worthProbing } ?: return null
        val total = db.rawQuery("SELECT COUNT(*) FROM game_query", null, signal).use {
            it.moveToFirst(); it.getLong(0)
        }
        val cap = gameSearchCandidateLimit(total)
        if (cap == 0) return null
        val candidates = db.rawQuery(
            "SELECT COUNT(*) FROM (${GameSearchMask.CANDIDATES} LIMIT ${cap + 1})",
            mask.arguments(), signal,
        ).use { it.moveToFirst(); it.getInt(0) }
        return mask.takeIf { candidates <= cap }
    }

    /** At most one small transaction; -1 means admission revoked, with no partial publication. */
    fun backfillSearchMasks(db: SQLiteDatabase, batchSize: Int = 128, admitted: () -> Boolean = { true }): Int {
        require(batchSize in 1..128)
        fun checkpoint(): Boolean {
            if (Thread.interrupted()) throw InterruptedException()
            return admitted()
        }
        if (!checkpoint()) return -1
        if (!db.rawQuery("SELECT 1 FROM game_query WHERE search_mask_low IS NULL LIMIT 1", null)
                .use { it.moveToFirst() }) return 0
        if (!checkpoint()) return -1
        db.beginTransaction()
        try {
            val rows = db.rawQuery("""SELECT rowid,search_auto,search_internal,search_filename,search_filename_raw
                FROM game_query WHERE search_mask_low IS NULL LIMIT $batchSize""", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        if (!checkpoint()) return -1
                        add(cursor.getLong(0) to GameSearchMask.fromKeys(
                            cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4),
                        ))
                    }
                }
            }
            db.compileStatement("UPDATE game_query SET search_mask_low=?,search_mask_high=? WHERE rowid=?").use { update ->
                for ((id, mask) in rows) {
                    if (!checkpoint()) return -1
                    update.bindLong(1, mask.low)
                    update.bindLong(2, mask.high)
                    update.bindLong(3, id)
                    update.executeUpdateDelete()
                }
            }
            if (!checkpoint()) return -1
            db.setTransactionSuccessful()
            return rows.size
        } finally { db.endTransaction() }
    }

    fun addMetadataColumns(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE game_query ADD COLUMN metadata_title TEXT")
        db.execSQL("ALTER TABLE game_query ADD COLUMN metadata_year INTEGER")
        db.execSQL("ALTER TABLE game_query ADD COLUMN cover_path TEXT")
        db.execSQL("ALTER TABLE game_query ADD COLUMN backdrop_path TEXT")
    }

    fun addCoverGeometryColumns(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE game_query ADD COLUMN cover_width INTEGER")
        db.execSQL("ALTER TABLE game_query ADD COLUMN cover_height INTEGER")
        db.execSQL("ALTER TABLE game_query ADD COLUMN metadata_region TEXT")
        db.execSQL("ALTER TABLE game_query ADD COLUMN metadata_platform TEXT")
    }

    fun addCategoryColumn(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE game_query ADD COLUMN metadata_category TEXT")
    }

    fun signature(db: SQLiteDatabase, signal: android.os.CancellationSignal? = null): String? = db.rawQuery(
        "SELECT signature FROM game_query_metadata WHERE id=1", null, signal,
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun signature(db: SQLiteDatabase, value: String) = db.execSQL(
        "INSERT OR REPLACE INTO game_query_metadata(id,signature) VALUES(1,?)", arrayOf(value),
    )

    // Each nullable field must preserve the distinction between SQL NULL and empty text.
    // gameQueryDigest length-prefixes these encoded values, including the presence marker.
    private fun stampField(value: String?): String = if (value == null) "0" else "1$value"

    fun put(db: SQLiteDatabase, game: LibraryGame, systemName: String, checkExisting: Boolean = true, folderDepth: Int = 0) {
        val filename = gameDisplayFileName(game.filename)
        val cleanFilename = com.ambient.tv.games.metadata.gameFilenameLookupTitle(game.systemId, game.filename, game.path)
        val internal = game.internalTitle?.takeIf(String::isNotBlank)
        val verified = game.verifiedTitle?.takeIf(String::isNotBlank)
        val sourceTitles = mapOf(
            "auto" to (game.customTitle ?: game.metadataTitle?.takeIf(String::isNotBlank) ?: verified ?: internal ?: cleanFilename),
            "internal" to (game.customTitle ?: internal ?: filename),
            "filename" to (game.customTitle ?: filename),
        )
        // Manual renames are literal user choices. Other sources retain their full names in the
        // catalog while all display modes omit explicit region/language annotations.
        val titles = if (game.customTitle != null) sourceTitles else {
            // Auto/internal/filename frequently share the same source string on large
            // libraries. Reuse its presentation without changing the ordered stamp fields.
            val autoSource = sourceTitles.getValue("auto")
            val internalSource = sourceTitles.getValue("internal")
            val filenameSource = sourceTitles.getValue("filename")
            val autoTitle = gameDisplayTitle(autoSource)
            val internalTitle = if (internalSource == autoSource) autoTitle else gameDisplayTitle(internalSource)
            val filenameTitle = when (filenameSource) {
                autoSource -> autoTitle
                internalSource -> internalTitle
                else -> gameDisplayTitle(filenameSource)
            }
            mapOf("auto" to autoTitle, "internal" to internalTitle, "filename" to filenameTitle)
        }
        // A rescan normally changes only game_entries.seen. Keep the title indexes untouched
        // in that case; rewriting every unchanged index page is wasted I/O on TV flash.
        val stamp = gameQueryDigest(listOf(POLICY_VERSION.toString(), game.folderId, game.systemId, game.favorite.toString(),
            game.lastPlayed.toString(), stampField(game.customTitle), folderDepth.toString(), systemName, game.filename,
            stampField(game.metadataTitle), stampField(game.metadataYear?.toString()), stampField(game.coverPath),
            stampField(game.backdropPath), stampField(game.coverWidth?.toString()), stampField(game.coverHeight?.toString()),
            stampField(game.metadataRegion), stampField(game.metadataPlatform), stampField(game.metadataCategory)) +
            sourceTitles.values + titles.values)
        if (checkExisting && db.rawQuery("SELECT projection_stamp FROM game_query WHERE file_id=?",
                arrayOf(game.fileId)).use { it.moveToFirst() && it.getString(0) == stamp }) return
        val values = ContentValues(29).apply {
            put("file_id", game.fileId)
            put("folder_id", game.folderId)
            put("system_id", game.systemId)
            put("favorite", if (game.favorite) 1 else 0)
            put("last_played", game.lastPlayed)
            put("custom_title", game.customTitle)
            put("folder_depth", folderDepth)
            titles.forEach { (style, title) ->
                put("title_$style", title)
                put("sort_$style", gameSortKey(title))
                val sourceTitle = sourceTitles.getValue(style)
                // Both the clean visible name and exact source name remain searchable, so a
                // region/language query distinguishes editions even when the filename is opaque.
                put("search_$style", gameSearchKey(if (title == sourceTitle) title else "$title\n$sourceTitle"))
            }
            put("sort_system", gameSortKey(systemName))
            put("search_filename_raw", gameSearchKey(game.filename))
            put("projection_stamp", stamp)
            put("metadata_title", game.metadataTitle)
            if (game.metadataYear == null) putNull("metadata_year") else put("metadata_year", game.metadataYear)
            put("cover_path", game.coverPath)
            put("backdrop_path", game.backdropPath)
            if (game.coverWidth == null) putNull("cover_width") else put("cover_width", game.coverWidth)
            if (game.coverHeight == null) putNull("cover_height") else put("cover_height", game.coverHeight)
            put("metadata_region", game.metadataRegion)
            put("metadata_platform", game.metadataPlatform)
            put("metadata_category", game.metadataCategory)
            val mask = GameSearchMask.fromKeys(checkNotNull(getAsString("search_auto")), checkNotNull(getAsString("search_internal")),
                checkNotNull(getAsString("search_filename")), checkNotNull(getAsString("search_filename_raw")))
            put("search_mask_low", mask.low)
            put("search_mask_high", mask.high)
        }
        db.replaceOrThrow("game_query", null, values)
    }
}

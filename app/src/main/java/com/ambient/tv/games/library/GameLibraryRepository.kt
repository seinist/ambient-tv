package com.ambient.tv.games.library

import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.GameScanFileSession
import com.ambient.tv.data.files.withNfsScanCancellation
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FilePaths
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.files.WakeOnLan
import com.ambient.tv.data.local.RegularPrefs
import com.ambient.tv.data.local.AppPreferences
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import com.ambient.tv.games.GameSystems
import com.ambient.tv.games.GameArchives
import com.ambient.tv.games.metadata.GameArtworkFile
import com.ambient.tv.games.metadata.GameArtworkFiles
import com.ambient.tv.games.metadata.GameArtworkKind
import com.ambient.tv.games.metadata.GameMetadata
import com.ambient.tv.games.metadata.GameNameDatabases
import com.ambient.tv.games.metadata.GameMetadataProviderIds
import com.ambient.tv.games.metadata.GameMetadataStorage
import com.ambient.tv.games.metadata.gameCategoryKey
import com.ambient.tv.games.metadata.GameMetadataTicket
import com.ambient.tv.games.metadata.gameArtworkLock
import com.ambient.tv.games.metadata.withArtwork
import com.ambient.tv.games.metadata.gameFilenameLookupTitle
import com.ambient.tv.games.metadata.correctedEngineMetadataTitle
import com.ambient.tv.games.metadata.hasDescriptiveGameFilename
import com.ambient.tv.games.metadata.catalogDisplayMetadata
import com.ambient.tv.games.metadata.localGameCatalogMatches
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlin.concurrent.withLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** A reference to an existing Files source, not a new NAS connection or a separate WOL profile. */
@Serializable
data class GameLibraryFolder(
    val id: String = UUID.randomUUID().toString(),
    val sourceId: String,
    val path: String,
    /** "auto" infers the console from a known signature, suffix or unambiguous parent. */
    val systemId: String = "auto",
    val recursive: Boolean = true,
    /** Excluded from Files by default, even on a shared video + ROM NAS source. */
    val alsoShowInFiles: Boolean = false,
)

/** Portable per-ROM user choices. The ROM bytes and local SQLite index are never synced. */
@Serializable
data class GamePortableState(
    val sourceId: String,
    val path: String,
    val title: String? = null,
    val favorite: Boolean = false,
    val lastPlayed: Long = 0L,
    /** Explicit user edits/matches only. Automatic scraper payloads remain in SQLite. */
    val metadata: GameMetadata? = null,
    /** Explicit per-ROM assignment, only effective in automatically detected folders. */
    val systemId: String? = null,
)

data class LibraryGame(
    override val fileId: String,
    val folderId: String,
    val sourceId: String,
    val path: String,
    override val filename: String,
    override val systemId: String,
    override val title: String,
    val internalTitle: String?,
    val size: Long,
    val modified: Long,
    override val favorite: Boolean,
    val lastPlayed: Long,
    val customTitle: String? = null,
    val verifiedTitle: String? = null,
    /** Parser revision used for this ROM, to recheck older cached archives once. */
    val probeVersion: Int = 0,
    /** DAT generation last checked, including a negative match. */
    val datVersion: Long = -1L,
    val archiveCrc: String? = null,
    /** Compatibility with Settings/Game library audit: DAT check completed for this revision. */
    val datChecked: Boolean = false,
    val metadataTitle: String? = null,
    override val metadataYear: Int? = null,
    override val coverPath: String? = null,
    override val backdropPath: String? = null,
    /** Validated local image bounds; null for a missing/legacy image awaiting IO maintenance. */
    val coverWidth: Int? = null,
    val coverHeight: Int? = null,
    override val metadataRegion: String? = null,
    /** Matched provider platform namespace, used only to disambiguate grouped systems. */
    val metadataPlatform: String? = null,
    /** Headerless catalog CRC, when it differs from the original ROM checksum. */
    val datCrc: String? = null,
    override val metadataCategory: String? = null,
) : LocalGameBrowseItem {
    override val coverAspectRatio: Float get() = GameCoverFormats.aspectRatio(systemId, filename, metadataRegion, coverWidth, coverHeight, metadataPlatform)
    override val coverModel: Any? get() = coverPath?.let(::gameArtworkModel)
}

/** Preserve the previous fast-negative-match contract for existing library users/tests. */
internal fun reuseDatLookup(previous: LibraryGame?, systemId: String, size: Long, modified: Long): Boolean =
    previous != null && previous.datChecked && previous.systemId == systemId &&
        modified != 0L && previous.size == size && previous.modified == modified

/** A previously bounded packed ROM probe gets one checksum attempt when its DAT is first available. */
internal fun needsArchiveDatChecksum(filename: String, previous: LibraryGame?, catalogVersion: Long): Boolean =
    GameSystems.extension(filename) in setOf("7z", "gz") && previous != null && previous.archiveCrc == null &&
        catalogVersion > 0L && previous.datVersion != catalogVersion

/** A null result is also a completed attempt for an unchanged ROM and catalog revision. */
internal fun reuseScanChecksums(previous: LibraryGame?, catalogVersion: Long): Boolean =
    previous != null && (previous.archiveCrc != null || catalogVersion == 0L ||
        previous.datVersion == catalogVersion)

/** Also filter old cache rows immediately, without opening a ROM or waking its source. */
internal fun cachedGameMatchesFolder(
    folder: GameLibraryFolder,
    sourceId: String,
    filename: String,
    systemId: String,
): Boolean {
    if (folder.sourceId != sourceId || (folder.systemId != "auto" && folder.systemId != systemId)) return false
    val system = GameSystems.byId(systemId) ?: return false
    // Prior archive indices did not persist the inner filename. Preserve their offline cache;
    // the parser revision forces one content check on the next explicit refresh.
    return if (GameSystems.extension(filename) in GameSystems.archiveExtensions) GameSystems.isGame(filename)
        else GameSystems.acceptsFile(system, filename)
}

// Engine distributions may include identical resources under several game/edition names.
private val engineDatSystems = setOf("doom", "quake", "quake2")
private fun datTitleTable(systemId: String): String =
    if (systemId in engineDatSystems) "game_dat_engine_names" else "game_dat_entries"

private class GameIndexDb(context: Context) : SQLiteOpenHelper(context, com.ambient.tv.data.local.AppStorage.database(context, "game_library.db"), null, 14) {
    /** libretro metadata DATs (genre, developer, ...) by ROM checksum or catalog title. */
    private fun createDatFacts(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS game_dat_facts (
            system_id TEXT NOT NULL, crc32 TEXT NOT NULL, title TEXT,
            genre TEXT, developer TEXT, publisher TEXT, franchise TEXT, users INTEGER, year INTEGER,
            PRIMARY KEY(system_id,crc32))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS game_dat_facts_title ON game_dat_facts(system_id,title)")
    }
    private fun createEngineNames(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS game_dat_engine_names (
            system_id TEXT NOT NULL, crc32 TEXT NOT NULL, title TEXT NOT NULL, search_title TEXT NOT NULL,
            PRIMARY KEY(system_id,crc32,title))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS game_dat_engine_search ON game_dat_engine_names(system_id,search_title)")
    }
    init { setWriteAheadLoggingEnabled(com.ambient.tv.data.local.AppStorage.writeAheadLogging(context, "game_library.db")) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE game_entries (
            folder_id TEXT NOT NULL, file_id TEXT NOT NULL, source_id TEXT NOT NULL,
            path TEXT NOT NULL, filename TEXT NOT NULL, system_id TEXT NOT NULL,
            internal_title TEXT, file_size INTEGER NOT NULL, modified INTEGER NOT NULL,
            favorite INTEGER NOT NULL DEFAULT 0, last_played INTEGER NOT NULL DEFAULT 0,
            seen INTEGER NOT NULL DEFAULT 0, manual_title TEXT, verified_title TEXT,
            dat_checked INTEGER NOT NULL DEFAULT 0,
            probe_version INTEGER NOT NULL DEFAULT 0, dat_version INTEGER NOT NULL DEFAULT -1,
            archive_crc TEXT, dat_crc TEXT,
            PRIMARY KEY(folder_id, file_id))""")
        db.execSQL("CREATE INDEX game_entries_system ON game_entries(system_id)")
        db.execSQL("""CREATE TABLE game_dat_entries (
            system_id TEXT NOT NULL, crc32 TEXT NOT NULL, title TEXT NOT NULL, search_title TEXT NOT NULL,
            PRIMARY KEY(system_id, crc32))""")
        db.execSQL("CREATE INDEX game_dat_search ON game_dat_entries(system_id,search_title)")
        createEngineNames(db)
        db.execSQL("""CREATE TABLE game_dat_versions (
            system_id TEXT NOT NULL PRIMARY KEY, revision INTEGER NOT NULL, auto_blocked INTEGER NOT NULL DEFAULT 0)""")
        GameLibraryQueryIndex.create(db)
        GameMetadataStorage.create(db)
        createDatFacts(db)
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE game_entries ADD COLUMN manual_title TEXT")
            db.execSQL("ALTER TABLE game_entries ADD COLUMN verified_title TEXT")
            db.execSQL("""CREATE TABLE IF NOT EXISTS game_dat_entries (
                system_id TEXT NOT NULL, crc32 TEXT NOT NULL, title TEXT NOT NULL,
                PRIMARY KEY(system_id, crc32))""")
        }
        if (oldVersion < 3) {
            // Version 3 from main already installed this column on existing devices.
            db.execSQL("ALTER TABLE game_entries ADD COLUMN dat_checked INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE game_entries ADD COLUMN probe_version INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE game_entries ADD COLUMN dat_version INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE game_entries ADD COLUMN archive_crc TEXT")
            db.execSQL("""CREATE TABLE IF NOT EXISTS game_dat_versions (
                system_id TEXT NOT NULL PRIMARY KEY, revision INTEGER NOT NULL)""")
            db.execSQL("""INSERT OR IGNORE INTO game_dat_versions(system_id,revision)
                SELECT DISTINCT system_id,1 FROM game_dat_entries""")
        }
        if (oldVersion < 5) GameLibraryQueryIndex.create(db)
        if (oldVersion < 6) {
            GameMetadataStorage.create(db)
            // A migration from v4 creates the current projection directly.
            if (oldVersion >= 5) GameLibraryQueryIndex.addMetadataColumns(db)
        }
        if (oldVersion < 7) {
            // Older upgrades create the current tables directly; only pre-existing tables
            // need ALTERs. No cover bitmap is decoded while the schema lock is held.
            if (oldVersion >= 6) GameMetadataStorage.addCoverGeometryColumns(db)
            if (oldVersion >= 5) GameLibraryQueryIndex.addCoverGeometryColumns(db)
        }
        if (oldVersion < 8) {
            db.execSQL("ALTER TABLE game_entries ADD COLUMN dat_crc TEXT")
            db.execSQL("ALTER TABLE game_dat_entries ADD COLUMN search_title TEXT NOT NULL DEFAULT ''")
            db.compileStatement("UPDATE game_dat_entries SET search_title=? WHERE rowid=?").use { update ->
                db.rawQuery("SELECT rowid,title FROM game_dat_entries", null).use { rows ->
                    while (rows.moveToNext()) {
                        update.bindString(1, gameDatSearchKey(rows.getString(1)))
                        update.bindLong(2, rows.getLong(0))
                        update.executeUpdateDelete()
                    }
                }
            }
        }
        if (oldVersion < 9)
            db.execSQL("CREATE INDEX IF NOT EXISTS game_dat_search ON game_dat_entries(system_id,search_title)")
        if (oldVersion < 10) db.execSQL("ALTER TABLE game_dat_versions ADD COLUMN auto_blocked INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 11) {
            createEngineNames(db)
            // Preserve existing locally imported names. A new DAT import can restore
            // aliases that earlier versions had already collapsed.
            db.execSQL("""INSERT OR IGNORE INTO game_dat_engine_names(system_id,crc32,title,search_title)
                SELECT system_id,crc32,title,search_title FROM game_dat_entries
                WHERE system_id IN ('doom','quake','quake2')""")
        }
        // v4 and older create the current projection directly above.
        if (oldVersion in 5..11) GameLibraryQueryIndex.addSearchMasks(db)
        // v4 and older create the projection and membership indexes together above.
        // Existing projections may predate the lookup indexes even when their schema is current.
        if (oldVersion in 5..12) GameLibraryQueryIndex.createEntryLookupIndexes(db)
        if (oldVersion < 14) {
            createDatFacts(db)
            // Older upgrades created both tables with the current columns above.
            if (oldVersion >= 6 && !hasColumn(db, "game_metadata", "genres")) GameMetadataStorage.addGenresColumn(db)
            if (oldVersion >= 5 && !hasColumn(db, "game_query", "metadata_category")) GameLibraryQueryIndex.addCategoryColumn(db)
        }
    }

    private fun hasColumn(db: SQLiteDatabase, table: String, column: String): Boolean =
        db.rawQuery("PRAGMA table_info($table)", null).use { rows ->
            var found = false
            while (rows.moveToNext()) if (rows.getString(1) == column) found = true
            found
        }
}

@Singleton
class GameLibraryRepository @Inject constructor(
    @ApplicationContext context: Context,
    @RegularPrefs private val prefs: SharedPreferences,
    private val files: FileStore,
    private val preferences: AppPreferences,
    private val access: FileAccess,
    private val wake: WakeOnLan,
) {
    private val db = GameIndexDb(context)
    val artworkFiles = GameArtworkFiles(context)
    private val changeSignal = MutableStateFlow(0L)
    private val catalogRevision = java.util.concurrent.atomic.AtomicLong()
    val revisions = changeSignal.asStateFlow()
    private val scanLock = kotlinx.coroutines.sync.Mutex()
    /** Folder scans hold [scanLock] for minutes on a NAS; short holders (DAT updates,
     * deferred probes) do not count, so a user edit only waits for those. */
    internal val activeFolderScans = java.util.concurrent.atomic.AtomicInteger()
    private val coverGeometryLock = kotlinx.coroutines.sync.Mutex()
    private val searchMaskBackfillLock = kotlinx.coroutines.sync.Mutex()
    // Mutations retain their existing reentrant, non-interruptible ownership. An obsolete
    // browse read can leave the wait queue without acquiring the catalog lock.
    private val queryLock = GameCatalogMeasuredLock(
        enabled = { com.ambient.tv.diagnostics.DiagnosticLog.verbose },
        emit = { com.ambient.tv.diagnostics.DiagnosticLog.log(
            com.ambient.tv.diagnostics.DiagnosticLevel.INFO, "game-catalog-lock", it.logFields(), deduplicate = false,
        ) },
    )
    private val queryExecutions = java.util.concurrent.atomic.AtomicLong()
    private var queryConfiguration: QueryConfiguration? = null
    private var artworkReconciled = false
    private val folderEpochs = mutableMapOf<String, Long>()
    private var metadataBatchDepth = 0
    private var metadataChangePending = false
    private var artworkTrimPending = false
    /** Diagnostic counter for invalidation audits; counting does not perform database writes. */
    internal val readQueryCount: Long get() = queryExecutions.get()
    private fun changed(catalog: Boolean = true) {
        if (catalog) catalogRevision.incrementAndGet()
        changeSignal.update { it + 1 }
    }

    /** Folder enrichment can write many records without reloading every visible row per ROM. */
    fun beginMetadataBatch() = queryLock.withLock catalog@ { metadataBatchDepth += 1 }

    fun flushMetadataBatch() = queryLock.withLock catalog@ {
        if (metadataChangePending || artworkTrimPending) {
            if (artworkTrimPending) {
                trimArtwork()
                artworkTrimPending = false
            }
            metadataChangePending = false
            changed()
        }
    }

    fun endMetadataBatch() = queryLock.withLock catalog@ {
        check(metadataBatchDepth > 0) { "Metadata batch was not started" }
        metadataBatchDepth -= 1
        if (metadataBatchDepth == 0) flushMetadataBatch()
    }

    private fun metadataChanged() {
        if (metadataBatchDepth > 0) metadataChangePending = true else changed()
    }

    internal fun revisionSnapshot(includeOverrides: Boolean = true): GameLibraryRevision = GameLibraryRevision(
        catalog = catalogRevision.get(),
        folders = prefs.getString("game_library_folders", "[]").orEmpty(),
        overrides = if (includeOverrides) prefs.getString("game_library_overrides", "[]").orEmpty() else "",
        sources = prefs.getString("file_sources", "[]").orEmpty(),
        sourceScopes = prefs.getString("file_playback_scopes", "{}").orEmpty(),
    )

    private inline fun <T : Any> withCurrentCatalogPreferences(
        expected: GameLibraryRevision, action: () -> T,
    ): T? = withCurrentGameCatalogRevision(preferences.fileSourceLock, expected,
        { revisionSnapshot().browseConfiguration() }, action)

    fun folders(): List<GameLibraryFolder> = validFolders(preferences.gameLibraryFolders)

    /** One stable managed folder per system, not one slot per downloaded game. */
    internal suspend fun <T> withContentStorageUpdate(block: () -> T): T = scanLock.withLock { block() }

    internal fun ensureContentFolder(systemId: String): GameLibraryFolder {
        val source = com.ambient.tv.data.files.ManagedGameContentSource.source
        val folder = synchronized(preferences.fileSourceLock) {
            require(GameSystems.byId(systemId) != null)
            val present = folders()
            present.firstOrNull { it.sourceId == source.id && it.systemId == systemId } ?: GameLibraryFolder(
                id = "libretro-content-$systemId", sourceId = source.id, path = systemId, systemId = systemId,
            ).also { preferences.gameLibraryFolders = present + it }
        }
        changed()
        return folder
    }

    private fun validFolders(folders: List<GameLibraryFolder>): List<GameLibraryFolder> = folders.filter {
        it.sourceId.isNotBlank() && (it.systemId == "auto" || GameSystems.byId(it.systemId) != null)
    }.distinctBy { it.id }.let { valid ->
        valid.filter { it.sourceId != com.ambient.tv.data.files.ManagedGameContentSource.ID }.take(200) +
            valid.filter { it.sourceId == com.ambient.tv.data.files.ManagedGameContentSource.ID }.distinctBy { it.systemId }
    }

    /** Games must stay hidden until an assigned folder exists on a configured source. */
    fun hasConfiguredFolders(): Boolean {
        val sourceIds = files.gameSources().mapTo(hashSetOf()) { it.id }
        return folders().any { it.sourceId in sourceIds }
    }

    fun addFolder(source: FileSource, path: String, systemId: String, recursive: Boolean = true): GameLibraryFolder {
        val folder = synchronized(preferences.fileSourceLock) {
            require(files.sources().any { it == source }) { "Source changed" }
            require(systemId == "auto" || GameSystems.byId(systemId) != null) { "Unknown game system" }
            val checkedPath = if (source.kind == "local") path else FilePaths.relative(path)
            require(checkedPath.length <= 4096)
            val present = folders()
            require(present.count { it.sourceId != com.ambient.tv.data.files.ManagedGameContentSource.ID } < 200) { "Too many game folders" }
            require(present.none { it.sourceId == source.id && it.path == checkedPath &&
                it.systemId == systemId }) { "This folder is already assigned" }
            val folder = GameLibraryFolder(sourceId = source.id, path = checkedPath,
                systemId = systemId, recursive = recursive)
            preferences.gameLibraryFolders = present + folder
            folder
        }
        changed()
        return folder
    }

    /** Preserve assignment ID and portable user choices; invalidate the previous system identity. */
    fun changeFolderSystem(id: String, systemId: String): GameLibraryFolder = queryLock.withLock catalog@ {
        require(systemId == "auto" || GameSystems.byId(systemId) != null) { "Unknown game system" }
        val configuration = ensureQueryIndex()
        val present = validFolders(preferences.decodeGameLibraryFolders(configuration.folderJson))
        val before = present.firstOrNull { it.id == id } ?: throw IOException("Folder was removed")
        if (before.systemId == systemId) return@catalog before
        require(before.sourceId != com.ambient.tv.data.files.ManagedGameContentSource.ID) { "Managed content cannot be reassigned" }
        require(present.none { it.id != id && it.sourceId == before.sourceId &&
            it.path == before.path && it.systemId == systemId }) { "This folder is already assigned" }
        val updated = before.copy(systemId = systemId)
        if (withCurrentCatalogPreferences(configuration.revision) {
                folderEpochs[id] = (folderEpochs[id] ?: 0L) + 1L
                // Auto detection must run again; preserve portable choices until a new
                // system is actually confirmed.
                db.writableDatabase.execSQL("UPDATE game_entries SET probe_version=0 WHERE folder_id=?", arrayOf(id))
                preferences.gameLibraryFolders = present.map { if (it.id == id) updated else it }
                true
            } != true) throw IOException("Game library configuration changed")
        ensureQueryIndex()
        changed()
        updated
    }

    /** Restrict per-ROM choices to compatible raw files in auto folders. Ambiguous archives
     * need inner-file validation; their assignment remains available in folder management. */
    fun gameSystemChoices(fileId: String): List<com.ambient.tv.games.GameSystem> = queryLock.withLock catalog@ {
        val configuration = ensureQueryIndex()
        val game = game(fileId) ?: return@catalog emptyList()
        if (GameSystems.extension(game.filename) in GameSystems.archiveExtensions ||
            GameSystems.requiresHeaderProbe(game.filename)) return@catalog emptyList()
        val onlyAuto = db.readableDatabase.rawQuery("SELECT folder_id FROM game_entries WHERE file_id=?",
            arrayOf(fileId)).use { rows ->
            var allowed = true
            while (rows.moveToNext()) {
                if (configuration.folders[rows.getString(0)]?.systemId != "auto") allowed = false
            }
            allowed
        }
        if (!onlyAuto) return@catalog emptyList()
        GameSystems.alphabetical.filter { GameSystems.acceptsFile(it, game.filename) }
    }

    /** Serialize with scans and preserve raw user state and stable source/file IDs. */
    suspend fun changeGameSystem(fileId: String, targetId: String?): Boolean {
        // Answer at once instead of a silently busy detail page until the scan ends.
        if (activeFolderScans.get() > 0) throw GameLibraryScanRunningException()
        return changeGameSystemLocked(fileId, targetId)
    }

    private suspend fun changeGameSystemLocked(fileId: String, targetId: String?): Boolean = scanLock.withLock {
        withContext(Dispatchers.IO) {
            queryLock.withLock catalog@ {
                val configuration = ensureQueryIndex()
                val current = game(fileId) ?: return@catalog false
                val choices = gameSystemChoices(fileId)
                if (choices.isEmpty() || (targetId != null && choices.none { it.id == targetId }))
                    return@catalog false
                val detected = GameSystems.forAssignedFile(current.filename, targetId,
                    GameSystems.forSourceFile(current.filename, current.path)) ?: return@catalog false
                val writable = db.writableDatabase
                val systemChanged = current.systemId != detected.id
                val key = current.sourceId to current.path
                val before = configuration.overrides[key]
                val retainedMetadata = if (systemChanged)
                    before?.metadata?.withoutSystemIdentity() else before?.metadata
                val choice = GamePortableState(current.sourceId, current.path, current.customTitle,
                    current.favorite, current.lastPlayed, retainedMetadata, targetId)
                val discarded = mutableListOf<String>()
                var ended = false
                writable.beginTransaction()
                try {
                    if (systemChanged) {
                        writable.rawQuery("SELECT path FROM game_artwork WHERE file_id=? AND pinned=0",
                            arrayOf(fileId)).use { rows -> while (rows.moveToNext()) discarded += rows.getString(0) }
                        writable.delete("game_artwork", "file_id=? AND pinned=0", arrayOf(fileId))
                        for (table in listOf("game_metadata", "game_metadata_checks", "game_metadata_guards"))
                            writable.delete(table, "file_id=?", arrayOf(fileId))
                        retainedMetadata?.let { GameMetadataStorage.write(writable, fileId, it) }
                        writable.execSQL("""UPDATE game_entries SET system_id=?,internal_title=NULL,verified_title=NULL,
                            probe_version=0,dat_version=-1,archive_crc=NULL,dat_crc=NULL,dat_checked=0 WHERE file_id=?""",
                            arrayOf(detected.id, fileId))
                    } else {
                        writable.execSQL("UPDATE game_entries SET probe_version=0 WHERE file_id=?", arrayOf(fileId))
                    }
                    refreshQueryFiles(listOf(fileId), configuration)
                    // Commit the bounded SQL edit and its portable choice before a
                    // backup can replace the source. Never mutate the new graph.
                    if (withCurrentCatalogPreferences(configuration.revision) {
                            writable.setTransactionSuccessful()
                            ended = true
                            writable.endTransaction()
                            preferences.gameLibraryOverrides = (preferences.gameLibraryOverrides.filterNot {
                                it.sourceId == key.first && it.path == key.second
                            } + choice).takeLast(5000)
                            true
                        } != true) return@catalog false
                } finally { if (!ended) writable.endTransaction() }
                discarded.forEach(artworkFiles::removePath)
                changed()
                true
            }
        }
    }

    fun setAlsoShowInFiles(id: String, visible: Boolean) {
        synchronized(preferences.fileSourceLock) {
            val existing = folders()
            if (existing.none { it.id == id && it.sourceId != com.ambient.tv.data.files.ManagedGameContentSource.ID }) return
            preferences.gameLibraryFolders = existing.map {
                if (it.id == id) it.copy(alsoShowInFiles = visible) else it
            }
            if (visible) preferences.filesEnabled = true
        }
        changed()
    }

    fun removeFolder(id: String) = queryLock.withLock catalog@ {
        val configuration = ensureQueryIndex()
        val (unindexedChoices, expected) = withCurrentCatalogPreferences(configuration.revision) {
            val current = folders()
            val removed = current.firstOrNull { it.id == id }
            require(removed?.sourceId != com.ambient.tv.data.files.ManagedGameContentSource.ID) { "Remove managed packages from the content catalogue" }
            val remaining = current.filterNot { it.id == id }
            // Imported explicit choices may exist before this device has scanned the ROM.
            // Retire only choices no longer covered by another assignment.
            val candidates = if (removed == null) emptySet() else preferences.gameLibraryOverrides
                .filter { choice -> folderContains(removed, choice.sourceId, choice.path) &&
                    remaining.none { folderContains(it, choice.sourceId, choice.path) } }
                .mapTo(hashSetOf()) { it.sourceId to it.path }
            // Invalidate pending scans even if an import immediately restores the same folder ID.
            folderEpochs[id] = (folderEpochs[id] ?: 0L) + 1L
            preferences.gameLibraryFolders = remaining
            candidates to revisionSnapshot().browseConfiguration()
        } ?: throw IOException("Game library configuration changed")
        // The current index still protects indexed/overlapping rows. Remove unindexed
        // choices only for this exact preference write; reconciliation handles indexed rows.
        purgePortableChoices(unindexedChoices, expected)
        ensureQueryIndex()
        changed()
    }

    private fun folderContains(folder: GameLibraryFolder, sourceId: String, path: String): Boolean {
        if (folder.sourceId != sourceId) return false
        val prefix = folder.path.trimEnd('/')
        val relative = if (prefix.isEmpty()) path else path.takeIf { it.startsWith("$prefix/") }
            ?.removePrefix("$prefix/") ?: return false
        if (!folder.recursive && '/' in relative) return false
        val filename = relative.substringAfterLast('/')
        val system = GameSystems.byId(folder.systemId)
        return if (system == null) GameSystems.isGame(filename, path) else GameSystems.acceptsFile(system, filename) ||
            (GameSystems.extension(filename) in GameSystems.archiveExtensions && GameSystems.isGame(filename))
    }

    /** Minimal catalog lookup for the sidebar; don't load every game on the UI thread. */
    fun systemIds(): List<String> = systemIds(null)

    internal suspend fun browseSystemIds(): List<String> =
        cancellableCatalogQuery { signal -> systemIds(signal) }

    private fun systemIds(signal: CancellationSignal?): List<String> {
        signal?.throwIfCanceled()
        val current = files.gameSources().map { it.id }.toSet()
        val allowed = folders().filter { it.sourceId in current }.associateBy { it.id }
        val systems = linkedSetOf<String>()
        db.readableDatabase.rawQuery("SELECT DISTINCT folder_id,source_id,system_id FROM game_entries", null, signal).use { rows ->
            while (rows.moveToNext()) {
                if (signal != null) {
                    if (Thread.interrupted()) throw InterruptedException()
                    signal.throwIfCanceled()
                }
                val folder = allowed[rows.getString(0)] ?: continue
                val systemId = rows.getString(2)
                if (folder.sourceId == rows.getString(1) && GameSystems.byId(systemId) != null &&
                    (folder.systemId == "auto" || folder.systemId == systemId)) systems += systemId
            }
        }
        signal?.throwIfCanceled()
        return GameSystems.sortIdsByName(systems)
    }

    fun gridColumns(section: String = "all"): Int = prefs.getInt(GameLibraryViewModes.densityKey(viewStyle(section)), 8).coerceIn(4, 12)
    fun listRows(): Int = prefs.getInt("game_library_list_rows", 7).coerceIn(4, 10)
    fun setGridColumns(value: Int, section: String = "all") {
        prefs.edit().putInt(GameLibraryViewModes.densityKey(viewStyle(section)), value.coerceIn(4, 12)).apply()
        changed(catalog = false)
    }
    fun setListRows(value: Int) {
        prefs.edit().putInt("game_library_list_rows", value.coerceIn(4, 10)).apply()
        changed(catalog = false)
    }

    fun titleStyle(): String = prefs.getString("game_library_title_style", "auto").orEmpty()
    fun setTitleStyle(style: String) {
        require(style in setOf("auto", "internal", "filename"))
        prefs.edit().putString("game_library_title_style", style).apply()
        changed(catalog = false)
    }

    fun viewStyle(section: String = "all"): String {
        val fallback = prefs.getString(GameLibraryViewModes.VIEW_KEY, "grid")
            ?.takeIf { it in GameLibraryViewModes.values } ?: "grid"
        return GameLibraryViewModes.scopedKey(section)?.let { prefs.getString(it, null) }
            ?.takeIf { it in GameLibraryViewModes.values } ?: fallback
    }
    fun setViewStyle(style: String, section: String = "all") {
        require(style in GameLibraryViewModes.values)
        prefs.edit().putString(GameLibraryViewModes.scopedKey(section) ?: GameLibraryViewModes.VIEW_KEY, style).apply()
        changed(catalog = false)
    }

    /**
     * An optional DAT provides verified full names by ROM CRC32: chosen by the user here, or
     * loaded on request from libretro-database ([importDats]). Import is transactional and
     * limited; the library itself never fetches a database.
     */
    suspend fun importDat(systemId: String, input: InputStream): Int =
        replaceDat(systemId) { insert ->
            input.use { GameRomDatReader.parse(it, GameNameDatabases.keysBySetName(systemId), insert) }
        }

    /** Downloaded name databases: all supplied [files] must contribute before replacing names. */
    suspend fun importDats(systemId: String, files: List<java.io.File>): Int =
        replaceDat(systemId) { insert ->
            files.fold(0) { total, file ->
                val count = file.inputStream().use {
                    GameRomDatReader.parse(it, GameNameDatabases.keysBySetName(systemId), insert)
                }
                require(count > 0) { "A DAT catalog part contains no ROM CRC32 entries" }
                Math.addExact(total, count)
            }
        }

    /** Field → column of [GameIndexDb]'s game_dat_facts. */
    private val datFactColumns = mapOf("genre" to "genre", "developer" to "developer", "publisher" to "publisher",
        "franchise" to "franchise", "users" to "users", "releaseyear" to "year")

    /**
     * libretro metadata DATs of one system ([files]: value key → staged DATs), replacing that
     * system's facts. Library rows of the system are re-projected so their category follows.
     */
    suspend fun importDatFacts(systemId: String, files: Map<String, List<java.io.File>>): Int = scanLock.withLock {
        require(GameSystems.byId(systemId) != null)
        kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
            queryLock.withLock catalog@ {
                val configuration = ensureQueryIndex()
                val writable = db.writableDatabase
                writable.beginTransaction()
                try {
                    writable.delete("game_dat_facts", "system_id=?", arrayOf(systemId))
                    // Marks the system as checked even when upstream has no metadata DATs for it.
                    writable.execSQL("INSERT INTO game_dat_facts(system_id,crc32) VALUES(?,'')", arrayOf(systemId))
                    var count = 0
                    for ((field, parts) in files) {
                        val column = datFactColumns[field] ?: continue
                        val insert = writable.compileStatement(
                            "INSERT OR IGNORE INTO game_dat_facts(system_id,crc32,title) VALUES(?,?,?)")
                        val update = writable.compileStatement(
                            "UPDATE game_dat_facts SET $column=?,title=COALESCE(title,?) WHERE system_id=? AND crc32=?")
                        try {
                            for (file in parts) file.inputStream().use { input ->
                                count += GameRomDatReader.parseFacts(input, field) { fact ->
                                    val key = fact.crc32 ?: ("T:" + gameDatSearchKey(fact.title ?: return@parseFacts))
                                    val value: Any = when (column) {
                                        "users" -> fact.value.trim().toIntOrNull()?.takeIf { it in 1..64 } ?: return@parseFacts
                                        "year" -> fact.value.trim().take(4).toIntOrNull()?.takeIf { it in 1950..2100 } ?: return@parseFacts
                                        else -> fact.value.trim().take(160)
                                    }
                                    insert.clearBindings()
                                    insert.bindString(1, systemId); insert.bindString(2, key)
                                    if (fact.title == null) insert.bindNull(3) else insert.bindString(3, fact.title)
                                    insert.executeInsert()
                                    update.clearBindings()
                                    if (value is Int) update.bindLong(1, value.toLong()) else update.bindString(1, value as String)
                                    if (fact.title == null) update.bindNull(2) else update.bindString(2, fact.title)
                                    update.bindString(3, systemId); update.bindString(4, key)
                                    update.executeUpdateDelete()
                                }
                            }
                        } finally { insert.close(); update.close() }
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    }
                    val affected = writable.rawQuery("SELECT file_id FROM game_entries WHERE system_id=?",
                        arrayOf(systemId)).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(0)) } }
                    refreshQueryFiles(affected, configuration)
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    writable.setTransactionSuccessful()
                    changed()
                    count
                } finally { writable.endTransaction() }
            }
        }
    }

    /** Systems whose metadata DATs were loaded (or found missing upstream). */
    suspend fun datFactSystems(): Set<String> = withContext(Dispatchers.IO) {
        db.readableDatabase.rawQuery("SELECT DISTINCT system_id FROM game_dat_facts", null).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    /** Facts known for this ROM by checksum, else by its catalog title; null without any. */
    suspend fun datFacts(fileId: String): GameDatFacts? = withContext(Dispatchers.IO) {
        val columns = "f.genre,f.developer,f.publisher,f.franchise,f.users,f.year"
        fun read(sql: String, args: Array<String>): GameDatFacts? = db.readableDatabase.rawQuery(sql, args).use { r ->
            if (!r.moveToFirst()) null else GameDatFacts(r.getString(0), r.getString(1), r.getString(2), r.getString(3),
                if (r.isNull(4)) null else r.getInt(4), if (r.isNull(5)) null else r.getInt(5))
        }
        read("""SELECT $columns FROM game_entries g JOIN game_dat_facts f ON f.system_id=g.system_id
                AND f.crc32=COALESCE(g.archive_crc,g.dat_crc) WHERE g.file_id=? LIMIT 1""", arrayOf(fileId))
            ?: read("""SELECT $columns FROM game_entries g JOIN game_dat_facts f ON f.system_id=g.system_id
                AND f.title=g.verified_title WHERE g.file_id=? AND g.verified_title IS NOT NULL LIMIT 1""", arrayOf(fileId))
            ?: db.readableDatabase.rawQuery("SELECT system_id,verified_title FROM game_entries WHERE file_id=? LIMIT 1",
                arrayOf(fileId)).use { r -> if (r.moveToFirst() && !r.isNull(1)) r.getString(0) to r.getString(1) else null }
                ?.let { (system, title) -> read("SELECT $columns FROM game_dat_facts f WHERE f.system_id=? AND f.crc32=?",
                    arrayOf(system, "T:" + gameDatSearchKey(title))) }
    }

    /** Names in each system's catalog (imported or loaded); systems without one are absent. */
    suspend fun datCatalogSizes(): Map<String, Int> = withContext(Dispatchers.IO) {
        db.readableDatabase.rawQuery("""SELECT system_id,COUNT(*) FROM game_dat_entries
            WHERE system_id NOT IN ('doom','quake','quake2') GROUP BY system_id
            UNION ALL SELECT system_id,COUNT(DISTINCT crc32) FROM game_dat_engine_names GROUP BY system_id""", null).use { rows ->
            buildMap { while (rows.moveToNext()) put(rows.getString(0), rows.getInt(1)) }
        }
    }

    /** A removed catalog stays removed until an explicit download or import. */
    suspend fun blockedNameCatalogs(): Set<String> = withContext(Dispatchers.IO) {
        db.readableDatabase.rawQuery("SELECT system_id FROM game_dat_versions WHERE auto_blocked=1", null).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    suspend fun removeDat(systemId: String) {
        replaceDat(systemId, removing = true) { 0 }
        withContext(Dispatchers.IO) { db.writableDatabase.delete("game_dat_facts", "system_id=?", arrayOf(systemId)) }
    }

    /** Folders holding games of [systemId]: the ones a new name catalog for it changes. */
    suspend fun foldersWithSystem(systemId: String): Set<String> = withContext(Dispatchers.IO) {
        db.readableDatabase.rawQuery("SELECT DISTINCT folder_id FROM game_entries WHERE system_id=?",
            arrayOf(systemId)).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(0)) } }
    }

    /** Systems with games in the library. */
    suspend fun indexedSystems(): Set<String> = withContext(Dispatchers.IO) {
        db.readableDatabase.rawQuery("SELECT DISTINCT system_id FROM game_entries", null).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    /** Local, bounded manual search. No ROM read or network lookup; callers use an IO context. */
    fun searchDatTitles(systemId: String, query: String, limit: Int = 30): List<String> {
        val key = gameDatSearchKey(query.take(256))
        if (key.isEmpty() || limit <= 0) return emptyList()
        return db.readableDatabase.rawQuery("""SELECT DISTINCT title,search_title FROM ${datTitleTable(systemId)}
            WHERE system_id=? AND instr(search_title,?)>0
            ORDER BY CASE WHEN search_title=? THEN 0 ELSE 1 END,title COLLATE NOCASE
            LIMIT ?""", arrayOf(systemId, key, key, limit.coerceAtMost(100).toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    /** Automatic matching only needs exact/prefix candidates, not an entire DAT substring scan. */
    internal fun searchDatTitlePrefixes(systemId: String, query: String, limit: Int = 100): List<String> {
        val key = gameDatSearchKey(query.take(256))
        if (key.isEmpty() || limit <= 0) return emptyList()
        return db.readableDatabase.rawQuery("""SELECT DISTINCT title,search_title FROM ${datTitleTable(systemId)}
            WHERE system_id=? AND search_title>=? AND search_title<?
            ORDER BY CASE WHEN search_title=? THEN 0 ELSE 1 END,title COLLATE NOCASE
            LIMIT ?""", arrayOf(systemId, key, key + '\uFFFF', key, limit.coerceAtMost(100).toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    private suspend fun replaceDat(
        systemId: String, removing: Boolean = false, read: ((GameRomDatReader.Entry) -> Unit) -> Int,
    ): Int = scanLock.withLock {
        require(GameSystems.byId(systemId) != null)
        // DAT parsing and SQLite writes are blocking. Interrupt the import worker on
        // cancellation so its transaction rolls back instead of publishing a partial job.
        kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
            queryLock.withLock catalog@ {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val configuration = ensureQueryIndex()
                val writable = db.writableDatabase
                writable.beginTransaction()
                try {
                    writable.delete("game_dat_entries", "system_id=?", arrayOf(systemId))
                    val titleTable = datTitleTable(systemId)
                    if (systemId in engineDatSystems)
                        writable.delete(titleTable, "system_id=?", arrayOf(systemId))
                    val imported = read { record ->
                        val values = android.content.ContentValues().apply {
                            put("system_id", systemId)
                            put("crc32", record.crc32)
                            put("title", record.title)
                            put("search_title", gameDatSearchKey(record.title))
                        }
                        writable.insertWithOnConflict(titleTable, null, values,
                            SQLiteDatabase.CONFLICT_REPLACE)
                    }
                    require(removing || imported > 0) { "DAT contains no ROM CRC32 entries" }
                    if (systemId in engineDatSystems) {
                        // Only CRCs with one distinct title are identity evidence. All
                        // aliases remain separately searchable, regardless of import order.
                        writable.execSQL("""INSERT INTO game_dat_entries(system_id,crc32,title,search_title)
                            SELECT system_id,crc32,MIN(title),MIN(search_title)
                            FROM game_dat_engine_names WHERE system_id=?
                            GROUP BY system_id,crc32 HAVING COUNT(*)=1""", arrayOf(systemId))
                    }
                    val previous = writable.rawQuery(
                        "SELECT revision FROM game_dat_versions WHERE system_id=?", arrayOf(systemId)
                    ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
                    writable.execSQL(
                        "INSERT OR REPLACE INTO game_dat_versions(system_id,revision,auto_blocked) VALUES(?,?,?)",
                        arrayOf<Any>(systemId, previous + 1, if (removing) 1 else 0)
                    )
                    // Reuse checksums already collected for these files before asking their
                    // source for anything. Manual title/metadata locks remain untouched.
                    if (GameNameDatabases.usesChecksums(systemId)) writable.execSQL(
                        """UPDATE game_entries SET verified_title=COALESCE(
                            (SELECT title FROM game_dat_entries d WHERE d.system_id=game_entries.system_id
                                AND d.crc32=game_entries.archive_crc),
                            (SELECT title FROM game_dat_entries d WHERE d.system_id=game_entries.system_id
                                AND d.crc32=game_entries.dat_crc)),
                            dat_checked=CASE WHEN archive_crc IS NOT NULL THEN 1 ELSE 0 END,
                            dat_version=CASE WHEN archive_crc IS NOT NULL THEN ? ELSE -1 END
                            WHERE system_id=?""",
                        arrayOf<Any>(previous + 1, systemId)
                    )
                    if (!GameNameDatabases.usesChecksums(systemId)) {
                        // Title-only catalogs still change lookup identity, so old negative
                        // artwork cache entries must not hide newly available release names.
                        writable.execSQL("UPDATE game_entries SET dat_version=? WHERE system_id=?",
                            arrayOf<Any>(previous + 1, systemId))
                    }
                    val affected = writable.rawQuery("SELECT file_id FROM game_entries WHERE system_id=?",
                        arrayOf(systemId)).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(0)) } }
                    refreshQueryFiles(affected, configuration, updateVerifiedMetadata = true, resolveCatalogNames = !removing)
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    writable.setTransactionSuccessful()
                    changed()
                    imported
                } finally {
                    writable.endTransaction()
                }
            }
        }
    }

    private fun catalogVersions(): Map<String, Long> {
        val versions = mutableMapOf<String, Long>()
        db.readableDatabase.rawQuery("SELECT system_id,revision FROM game_dat_versions", null).use { rows ->
            while (rows.moveToNext()) versions[rows.getString(0)] = rows.getLong(1)
        }
        return versions
    }

    private fun datNameFromCrc(systemId: String, crc32: String): String? =
        db.readableDatabase.rawQuery(
            "SELECT title FROM game_dat_entries WHERE system_id=? AND crc32=? LIMIT 1",
            arrayOf(systemId, crc32),
        ).use { rows -> if (rows.moveToFirst()) rows.getString(0) else null }

    private fun datChecksums(session: () -> GameScanFileSession, entry: FileEntry, systemId: String,
                             remote: Boolean): GameRomChecksums.Result {
        // Never read a large remote ROM end-to-end merely to populate library artwork.
        if (!GameRomChecksums.canHashDuringScan(entry.name, entry.size, remote)) return GameRomChecksums.Result(null)
        return gameCatalogIo {
            session().open(entry.path).use { media ->
                GameRomChecksums.read(systemId, entry.size, media)
            }
        }
    }

    fun sortKey(): String = prefs.getString("game_library_sort", "name").orEmpty()
    fun sortDescending(): Boolean = prefs.getBoolean("game_library_descending", false)
    fun setSortKey(key: String) {
        require(key in setOf("name", "recent", "system"))
        prefs.edit().putString("game_library_sort", key).apply()
        changed(catalog = false)
    }
    fun setSortDescending(value: Boolean) {
        prefs.edit().putBoolean("game_library_descending", value).apply()
        changed(catalog = false)
    }

    /** A manual edit always wins over ROM headers and imported DAT titles. */
    fun setCustomTitle(fileId: String, value: String) {
        require(value.length <= 160 && value.none { it.isISOControl() })
        val normalized = value.trim().takeIf { it.isNotBlank() }
        editGame(fileId) { writable ->
            writable.execSQL("UPDATE game_entries SET manual_title=? WHERE file_id=?",
                arrayOf<Any?>(normalized, fileId))
        }
    }

    /** Query the offline display index; no file open, listing or Wake-on-LAN is involved. */
    fun games(query: GameLibraryQuery = GameLibraryQuery()): List<LibraryGame> =
        readCatalog(query, null, GameLibraryProjection.FULL, ::readLibraryGame)

    internal suspend fun browseGame(fileId: String): LibraryGame? =
        cancellableCatalogQuery { signal ->
            readCatalog(GameLibraryQuery(fileId = fileId, limit = 1), signal,
                GameLibraryProjection.FULL, ::readLibraryGame).firstOrNull()
        }

    internal suspend fun browseCards(query: GameLibraryQuery): List<GameLibraryBrowseCard> =
        cancellableCatalogQuery { signal ->
            readCatalog(query, signal, GameLibraryProjection.BROWSE, ::readBrowseCard)
        }

    /** Small catalogs keep the direct compact path. Large catalogs publish a complete
     * lightweight order/identity index plus only one bounded window of hydrated cards. */
    internal suspend fun browseSnapshot(
        query: GameLibraryQuery,
        preferredIds: List<String> = emptyList(),
    ): GameLibraryBrowseSnapshot = cancellableCatalogQuery { signal ->
        queryLock.withCatalogReadLock {
            signal.throwIfCanceled()
            val configuration = ensureQueryIndex(signal)
            signal.throwIfCanceled()
            val readable = db.readableDatabase
            val style = titleStyle()
            // The SQL projection belongs to the reconciled inputs, not preferences
            // that may have changed while SQLite was working.
            val revision = configuration.revision.copy(catalog = catalogRevision.get())
            val large = query.limit == null && readable.rawQuery(
                "SELECT 1 FROM game_query LIMIT 1 OFFSET $GAME_BROWSE_COMPACT_LIMIT", null, signal,
            ).use { it.moveToFirst() }
            if (!large) {
                val cards = readCatalogRows(readable, query, signal, style, GameLibraryProjection.BROWSE, ::readBrowseCard)
                GameLibraryBrowseSnapshot(cards, null, emptyList(), revision, style)
            } else {
                val index = readCatalogRows(readable, query, signal, style, GameLibraryProjection.INDEX, ::readBrowseIndexEntry)
                val seedIds = initialGameBrowseWindowIds(index, preferredIds)
                val seed = if (seedIds.isEmpty()) emptyList() else
                    readCatalogRows(readable, GameLibraryQuery(), signal, style, GameLibraryProjection.BROWSE, ::readBrowseCard, seedIds)
                if (index.size <= GAME_BROWSE_WINDOW_LIMIT) {
                    val byId = seed.associateBy { it.fileId }
                    GameLibraryBrowseSnapshot(index.map { checkNotNull(byId[it.fileId]) }, null, emptyList(), revision, style)
                } else {
                    GameLibraryBrowseSnapshot(null, index, seed, revision, style)
                }
            }
        }
    }

    /** Fetch a bounded positional window by the IDs in the selected ordered snapshot.
     * Reject stale source/catalog/title generations before and after the read. */
    internal suspend fun browseWindowCards(
        ids: List<String>,
        revision: GameLibraryRevision,
        style: String,
    ): List<GameLibraryBrowseCard>? = cancellableCatalogQuery { signal ->
        require(ids.size <= GAME_BROWSE_QUERY_BATCH)
        if (ids.isEmpty()) return@cancellableCatalogQuery emptyList()
        queryLock.withCatalogReadLock {
            if (queryConfiguration?.revision != revision.browseConfiguration() ||
                revisionSnapshot() != revision || titleStyle() != style) return@withCatalogReadLock null
            signal.throwIfCanceled()
            // The snapshot already reconciled the index. Do not repair/rebuild it for an
            // obsolete viewport request. Config changes invalidate its revision above.
            val cards = readCatalogRows(db.readableDatabase, GameLibraryQuery(), signal, style,
                GameLibraryProjection.BROWSE, ::readBrowseCard, ids)
            signal.throwIfCanceled()
            cards.takeIf { revisionSnapshot() == revision && titleStyle() == style }
        }
    }

    private fun <T> readCatalog(
        query: GameLibraryQuery, signal: CancellationSignal?, projection: GameLibraryProjection,
        readRow: (Cursor) -> T,
    ): List<T> = queryLock.withCatalogReadLock {
        signal?.throwIfCanceled()
        ensureQueryIndex(signal)
        signal?.throwIfCanceled()
        readCatalogRows(db.readableDatabase, query, signal, titleStyle(), projection, readRow)
    }

    /** Caller owns the catalog lock, so the index and its initial hydration share a revision. */
    private fun <T> readCatalogRows(
        readable: SQLiteDatabase, query: GameLibraryQuery, signal: CancellationSignal?, style: String,
        projection: GameLibraryProjection, readRow: (Cursor) -> T, fileIds: List<String>? = null,
    ): List<T> {
        val mask = if (fileIds == null) GameLibraryQueryIndex.searchMask(readable, query, signal) else null
        val sql = gameLibrarySql(query, style, projection, mask, fileIds)
        queryExecutions.incrementAndGet()
        return readable.rawQuery(sql.sql, sql.args, signal).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    if (Thread.interrupted()) throw InterruptedException()
                    signal?.throwIfCanceled()
                    add(readRow(rows))
                }
            }
        }
    }

    private fun readLibraryGame(rows: Cursor) = LibraryGame(
        folderId = rows.getString(0), fileId = rows.getString(1),
        sourceId = rows.getString(2), path = rows.getString(3), filename = rows.getString(4),
        systemId = rows.getString(5), title = rows.getString(6), internalTitle = rows.getString(7),
        size = rows.getLong(8), modified = rows.getLong(9), favorite = rows.getInt(10) == 1,
        lastPlayed = rows.getLong(11), customTitle = rows.getString(12), verifiedTitle = rows.getString(13),
        metadataTitle = rows.getString(14), metadataYear = if (rows.isNull(15)) null else rows.getInt(15),
        coverPath = rows.getString(16), backdropPath = rows.getString(17),
        coverWidth = if (rows.isNull(18)) null else rows.getInt(18),
        coverHeight = if (rows.isNull(19)) null else rows.getInt(19),
        metadataRegion = rows.getString(20), metadataPlatform = rows.getString(21),
        datVersion = rows.getLong(22), metadataCategory = rows.getString(23),
    )

    private fun readBrowseCard(rows: Cursor): GameLibraryBrowseCard {
        val system = rows.getString(1)
        val filename = rows.getString(3)
        val region = rows.getString(10)
        val width = if (rows.isNull(8)) null else rows.getInt(8)
        val height = if (rows.isNull(9)) null else rows.getInt(9)
        return GameLibraryBrowseCard(
            fileId = rows.getString(0), systemId = system, title = rows.getString(2),
            filename = filename, favorite = rows.getInt(4) == 1,
            metadataYear = if (rows.isNull(5)) null else rows.getInt(5),
            coverPath = rows.getString(6), backdropPath = rows.getString(7), metadataRegion = region,
            coverAspectRatio = GameCoverFormats.aspectRatio(system, filename, region, width, height, rows.getString(11)),
            metadataCategory = rows.getString(12),
        )
    }

    private fun readBrowseIndexEntry(rows: Cursor): GameLibraryBrowseIndexEntry {
        val system = rows.getString(1)
        val filename = rows.getString(3)
        val region = rows.getString(8)
        val width = if (rows.isNull(6)) null else rows.getInt(6)
        val height = if (rows.isNull(7)) null else rows.getInt(7)
        return GameLibraryBrowseIndexEntry(
            fileId = rows.getString(0), systemId = system, title = rows.getString(2),
            filename = filename, favorite = rows.getInt(4) == 1,
            metadataYear = if (rows.isNull(5)) null else rows.getInt(5), metadataRegion = region,
            coverAspectRatio = GameCoverFormats.aspectRatio(system, filename, region, width, height, rows.getString(9)),
            metadataCategory = rows.getString(10),
        )
    }

    fun game(fileId: String): LibraryGame? = games(GameLibraryQuery(fileId = fileId, limit = 1)).firstOrNull()

    /**
     * Migrate old search keys only after the first browse publication and optional idle
     * admission. A partially migrated index is exact; NULL rows pass every candidate test.
     * No catalog revision is published because neither membership nor display fields change.
     */
    internal suspend fun backfillSearchMasks() = searchMaskBackfillLock.withLock {
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            com.ambient.tv.data.browse.BrowseWorkBudget.awaitIdleOr()
            val updated = interruptibleCatalogRead {
                // Optional, derived-cache writes may roll back on cancellation. Existing
                // catalog mutation owners keep their non-interruptible lock contract.
                queryLock.lockInterruptibly()
                try {
                    if (!com.ambient.tv.data.browse.BrowseWorkBudget.idle()) -1
                    else GameLibraryQueryIndex.backfillSearchMasks(db.writableDatabase,
                        admitted = com.ambient.tv.data.browse.BrowseWorkBudget::idle)
                } finally { queryLock.unlock() }
            }
            if (updated in 0..127) break
            kotlinx.coroutines.yield()
        }
    }

    /** IO-only hook for Settings/Companion source changes while the library screen is closed. */
    fun reconcile() = queryLock.withLock catalog@ { ensureQueryIndex(); Unit }

    /**
     * One-time migration of cached cover headers and metadata projections. The caller may be
     * any thread: all file/SQLite work moves to IO. Each row is marked once, including missing
     * or invalid files; new artwork records arrive with validated dimensions already present.
     */
    suspend fun backfillCoverGeometry(): Int = backfillCoverGeometry { artworkFiles.dimensions(it) }

    /** Reader and clock seams keep migration races and refresh throttling deterministic in tests. */
    internal suspend fun backfillCoverGeometry(
        monotonicNanos: () -> Long = System::nanoTime,
        readBounds: suspend (String) -> Pair<Int, Int>?,
    ): Int =
        withContext(Dispatchers.IO) {
            coverGeometryLock.withLock {
                val task = kotlinx.coroutines.currentCoroutineContext()
                var updated = 0
                var dirty = false
                var lastPublishedNanos = monotonicNanos()
                // Keep this local: an unrelated favorite/artwork edit must still publish at once.
                fun publishPending(force: Boolean = false) {
                    if (!dirty) return
                    val now = monotonicNanos()
                    if (force || now - lastPublishedNanos >= 500_000_000L) {
                        metadataChanged()
                        dirty = false
                        lastPublishedNanos = now
                    }
                }
                try {
                    // Old metadata payloads already contain region/provider identity. Project them
                    // once in small batches instead of deserializing full descriptions in browse.
                    while (true) {
                        task.ensureActive()
                        val batch = queryLock.withLock catalog@ {
                            ensureQueryIndex()
                            db.readableDatabase.rawQuery(
                                "SELECT file_id,payload FROM game_metadata WHERE region IS NULL LIMIT 32", null,
                            ).use { rows -> buildList {
                                while (rows.moveToNext()) add(rows.getString(0) to rows.getString(1))
                            } }
                        }
                        if (batch.isEmpty()) break
                        val projected = batch.map { (id, payload) -> Triple(id, payload, GameMetadataStorage.decode(payload)) }
                        task.ensureActive()
                        queryLock.withLock catalog@ {
                            val configuration = ensureQueryIndex()
                            val writable = db.writableDatabase
                            val changedIds = linkedSetOf<String>()
                            writable.beginTransaction()
                            try {
                                for ((id, payload, metadata) in projected) {
                                    task.ensureActive()
                                    val values = android.content.ContentValues().apply {
                                        put("region", metadata?.region.orEmpty())
                                        put("platform", metadata?.let(GameMetadataStorage::platform).orEmpty())
                                    }
                                    if (writable.update("game_metadata", values,
                                            "file_id=? AND payload=? AND region IS NULL", arrayOf(id, payload)) > 0)
                                        changedIds += id
                                }
                                refreshQueryFiles(changedIds, configuration)
                                writable.setTransactionSuccessful()
                            } finally { writable.endTransaction() }
                            if (changedIds.isNotEmpty()) {
                                dirty = true
                                publishPending()
                            }
                        }
                        kotlinx.coroutines.yield()
                    }
                    while (true) {
                        task.ensureActive()
                        val batch = queryLock.withLock catalog@ {
                            ensureQueryIndex()
                            db.readableDatabase.rawQuery("""SELECT file_id,path FROM game_artwork
                                WHERE kind='cover' AND geometry_checked=0 LIMIT 32""", null).use { rows -> buildList {
                                while (rows.moveToNext()) add(rows.getString(0) to rows.getString(1))
                            } }
                        }
                        if (batch.isEmpty()) break
                        val measured = batch.map { (id, path) ->
                            task.ensureActive()
                            val bounds = try { readBounds(path) } catch (_: IOException) { null }
                            Triple(id, path, bounds?.takeIf { GameArtworkFiles.validDimensions(it.first, it.second) })
                        }
                        task.ensureActive()
                        queryLock.withLock catalog@ {
                            val configuration = ensureQueryIndex()
                            val writable = db.writableDatabase
                            val changedIds = linkedSetOf<String>()
                            writable.beginTransaction()
                            try {
                                for ((id, path, bounds) in measured) {
                                    task.ensureActive()
                                    val values = android.content.ContentValues().apply {
                                        if (bounds == null) { putNull("image_width"); putNull("image_height") }
                                        else { put("image_width", bounds.first); put("image_height", bounds.second) }
                                        put("geometry_checked", 1)
                                    }
                                    // A manual replacement owns a new UUID path. A removed folder
                                    // has no eligible record. Neither can be overwritten by late IO.
                                    if (writable.update("game_artwork", values,
                                            "file_id=? AND kind='cover' AND path=? AND geometry_checked=0",
                                            arrayOf(id, path)) > 0) changedIds += id
                                }
                                refreshQueryFiles(changedIds, configuration)
                                writable.setTransactionSuccessful()
                            } finally { writable.endTransaction() }
                            updated += changedIds.size
                            if (changedIds.isNotEmpty()) {
                                dirty = true
                                publishPending()
                            }
                        }
                        kotlinx.coroutines.yield()
                    }
                    updated
                } finally {
                    // No suspension: committed batches remain visible after cancellation or failure.
                    queryLock.withLock catalog@ { publishPending(force = true) }
                }
            }
        }

    /** Stable pages for enrichment; a 100,000-ROM folder does not become one in-memory job. */
    fun folderGames(folderId: String, afterFileId: String? = null, limit: Int = 128, systemId: String? = null): List<LibraryGame> =
        queryLock.withLock catalog@ {
            val folder = folders().firstOrNull { it.id == folderId } ?: return@catalog emptyList()
            games(GameLibraryQuery(section = systemId ?: if (folder.systemId == "auto") "all" else folder.systemId,
                folderId = folderId, afterFileId = afterFileId, limit = limit.coerceIn(1, 512)))
        }

    /** Promote one visible game without reading a catalog page or touching its ROM source. */
    fun folderGame(folderId: String, fileId: String, afterFileId: String? = null, systemId: String? = null): LibraryGame? =
        queryLock.withLock catalog@ {
            val folder = folders().firstOrNull { it.id == folderId } ?: return@catalog null
            // Membership comes from game_entries, not the winning display row's folderId:
            // parent and child folder assignments can legitimately share the same ROM.
            games(GameLibraryQuery(section = systemId ?: if (folder.systemId == "auto") "all" else folder.systemId,
                folderId = folderId, fileId = fileId, afterFileId = afterFileId, limit = 1)).firstOrNull()
        }

    fun folderGameCount(folderId: String, systemId: String? = null): Int = queryLock.withLock catalog@ {
        ensureQueryIndex()
        val folder = folders().firstOrNull { it.id == folderId } ?: return@catalog 0
        val wanted = systemId ?: folder.systemId.takeUnless { it == "auto" }
        countFolderGames(folderId, wanted)
    }

    /** A large already-enriched library must not download its whole ZIP again on every scan.
     * Count missing indexed image kinds without decoding images or traversing the ROM source. */
    internal fun folderMissingArtworkCount(folderId: String, systemId: String,
        backdrops: Boolean, titleScreens: Boolean): Int = queryLock.withLock catalog@ {
        val folder = ensureQueryIndex().folders[folderId] ?: return@catalog 0
        if (folder.systemId != "auto" && folder.systemId != systemId) return@catalog 0
        countFolderGames(folderId, systemId, missingArtwork = true, backdrops = backdrops, titleScreens = titleScreens)
    }

    /** At most two bounded covering-index probes; large/selective-system counts keep
     * the prior plan. No table statistics, new schema, or catalog cardinality cap. */
    private fun countFolderGames(folderId: String, systemId: String?, missingArtwork: Boolean = false,
        backdrops: Boolean = false, titleScreens: Boolean = false): Int {
        val readable = db.readableDatabase
        val membershipFirst = systemId == null ||
            (!readable.rawQuery("SELECT 1 FROM game_entries WHERE folder_id=? LIMIT 1 OFFSET $GAME_FOLDER_COUNT_PROBE_LIMIT",
                arrayOf(folderId)).use { it.moveToFirst() } &&
                readable.rawQuery("SELECT 1 FROM game_query WHERE system_id=? LIMIT 1 OFFSET $GAME_FOLDER_COUNT_PROBE_LIMIT",
                    arrayOf(systemId)).use { it.moveToFirst() })
        val sql = gameFolderCountSql(folderId, systemId, membershipFirst, missingArtwork, backdrops, titleScreens)
        return readable.rawQuery(sql.sql, sql.args).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    /** Indexed point lookups keep streaming sidecar imports independent of library size. */
    fun folderGameByPath(folderId: String, path: String): LibraryGame? =
        folderGameLookup(folderId, "g.path", path)

    /** Opaque SAF document IDs need a name fallback; duplicate filenames deliberately fail. */
    fun folderGameByUniqueFilename(folderId: String, filename: String): LibraryGame? =
        folderGameLookup(folderId, "g.filename", filename)

    private fun folderGameLookup(folderId: String, column: String, value: String): LibraryGame? = queryLock.withLock catalog@ {
        val folder = ensureQueryIndex().folders[folderId] ?: return@catalog null
        val system = if (folder.systemId == "auto") "" else " AND q.system_id=? AND g.system_id=?"
        val args = mutableListOf(folderId, folder.sourceId, value)
        if (folder.systemId != "auto") { args += folder.systemId; args += folder.systemId }
        val id = db.readableDatabase.rawQuery("""SELECT g.file_id FROM game_entries g
            JOIN game_query q ON q.file_id=g.file_id
            WHERE g.folder_id=? AND g.source_id=? AND $column=?$system LIMIT 2""", args.toTypedArray()).use {
            if (!it.moveToFirst()) null else it.getString(0).takeUnless { _ -> it.moveToNext() }
        } ?: return@catalog null
        game(id)
    }

    fun metadata(fileId: String): GameMetadata? = queryLock.withLock catalog@ {
        ensureQueryIndex()
        GameMetadataStorage.read(db.readableDatabase, fileId)
    }

    /** Obtain on IO before starting a provider request. It reads existing catalog data only. */
    fun metadataTicket(fileId: String, originFolderId: String? = null,
                       originToken: String? = null): GameMetadataTicket? = queryLock.withLock catalog@ {
        ensureQueryIndex()
        val game = game(fileId) ?: return@catalog null
        val folder = folders().firstOrNull { it.id == (originFolderId ?: game.folderId) } ?: return@catalog null
        if (originFolderId != null && (folderFingerprint(folder) != originToken ||
            !db.readableDatabase.rawQuery("SELECT 1 FROM game_entries WHERE folder_id=? AND file_id=?",
                arrayOf(folder.id, fileId)).use { it.moveToFirst() })) return@catalog null
        val fingerprint = metadataFileFingerprint(game)
        val writable = db.writableDatabase
        val previous = writable.rawQuery("SELECT fingerprint,epoch FROM game_metadata_guards WHERE file_id=?",
            arrayOf(fileId)).use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }
        val epoch = previous?.takeIf { it.first == fingerprint }?.second ?: UUID.randomUUID().toString().also {
            writable.execSQL("INSERT OR REPLACE INTO game_metadata_guards(file_id,fingerprint,epoch) VALUES(?,?,?)",
                arrayOf(fileId, fingerprint, it))
        }
        val crc = writable.rawQuery("SELECT archive_crc FROM game_entries WHERE folder_id=? AND file_id=?",
            arrayOf(game.folderId, fileId)).use { if (it.moveToFirst()) it.getString(0) else null }
        GameMetadataTicket(fileId, folder.id, folderFingerprint(folder), fingerprint, epoch, crc)
    }

    /** Capture before sidecar/source IO; a removal/re-add cannot adopt the old in-flight read. */
    internal fun folderToken(folderId: String): String? = queryLock.withLock catalog@ {
        ensureQueryIndex().folders[folderId]?.let(::folderFingerprint)
    }

    /** Durable scan checkpoints also depend on the physical source root and scope.
     * Store only the digest, not paths or connection details, in the work queue. */
    internal fun scanCheckpoint(folderId: String): String? = queryLock.withLock catalog@ {
        val folder = folders().firstOrNull { it.id == folderId } ?: return@catalog null
        val source = files.gameSources().firstOrNull { it.id == folder.sourceId } ?: return@catalog null
        gameQueryDigest(listOf(folderFingerprint(folder), source.kind, source.treeUri,
            source.host.lowercase(java.util.Locale.ROOT), source.port.toString(), source.share,
            source.rootPath, source.secure.toString(), source.serverKey))
    }

    private fun metadataFileFingerprint(game: LibraryGame): String = gameQueryDigest(listOf(
        game.sourceId, game.path, game.systemId, game.size.toString(), game.modified.toString(),
        preferences.filePlaybackScopes[game.sourceId].orEmpty(),
    ))

    private fun folderFingerprint(folder: GameLibraryFolder): String = gameQueryDigest(listOf(
        folder.id, folder.sourceId, folder.path, folder.systemId, folder.recursive.toString(),
        preferences.filePlaybackScopes[folder.sourceId].orEmpty(), (folderEpochs[folder.id] ?: 0L).toString(),
    ))

    private fun accepts(ticket: GameMetadataTicket): Boolean {
        val folder = folders().firstOrNull { it.id == ticket.folderId } ?: return false
        if (folderFingerprint(folder) != ticket.folderFingerprint) return false
        val game = game(ticket.fileId) ?: return false
        if (metadataFileFingerprint(game) != ticket.fileFingerprint) return false
        return db.readableDatabase.rawQuery("""SELECT guard.epoch FROM game_metadata_guards guard
            WHERE guard.file_id=? AND EXISTS(
                SELECT 1 FROM game_entries member WHERE member.file_id=guard.file_id AND member.folder_id=?
                    AND member.source_id=?)""",
            arrayOf(ticket.fileId, folder.id, folder.sourceId)).use { it.moveToFirst() && it.getString(0) == ticket.epoch }
    }

    fun saveMetadata(
        ticket: GameMetadataTicket,
        metadata: GameMetadata,
        lockedFields: Set<String> = metadata.lockedFields,
        manual: Boolean = false,
    ): Boolean = queryLock.withLock catalog@ {
        val configuration = ensureQueryIndex()
        if (!accepts(ticket)) return@catalog false
        val writable = db.writableDatabase
        val previous = GameMetadataStorage.read(writable, ticket.fileId)
        val merged = GameMetadataStorage.merge(previous,
            metadata.copy(lockedFields = lockedFields, updatedAt = System.currentTimeMillis()), manual)
        persistGameMetadata(writable, ticket, previous, merged, manual, configuration)
    }

    /** Merge curated local fields with the latest provider identity and locks under the catalog lock. */
    internal fun saveLocalMetadata(ticket: GameMetadataTicket, imported: GameMetadata): Boolean = queryLock.withLock catalog@ {
        val configuration = ensureQueryIndex()
        if (!accepts(ticket)) return@catalog false
        val writable = db.writableDatabase
        val previous = GameMetadataStorage.read(writable, ticket.fileId)
        val merged = com.ambient.tv.games.metadata.mergeLocalFields(previous, imported)
        persistGameMetadata(writable, ticket, previous, merged, manual = false, configuration = configuration)
    }

    private fun persistGameMetadata(
        writable: SQLiteDatabase, ticket: GameMetadataTicket, previous: GameMetadata?,
        merged: GameMetadata, manual: Boolean, configuration: QueryConfiguration,
    ): Boolean {
        // Sidecar rescans and a provider's unchanged response need neither a payload rewrite
        // nor a browse refresh. Explicit edits still synchronize portable choices and pins.
        if (!manual && previous?.copy(updatedAt = merged.updatedAt) == merged) {
            return withCurrentCatalogPreferences(configuration.revision) { true } == true
        }
        writable.beginTransaction()
        try {
            var expected = configuration.revision
            GameMetadataStorage.write(writable, ticket.fileId, merged)
            if (manual) {
                GameArtworkKind.entries.forEach { kind ->
                    val field = if (kind == GameArtworkKind.TITLE) "title_screen" else kind.key
                    writable.execSQL("UPDATE game_artwork SET pinned=? WHERE file_id=? AND kind=?",
                        arrayOf<Any>(if (field in merged.lockedFields) 1 else 0, ticket.fileId, kind.key))
                }
                expected = savePortableChoice(ticket.fileId, expected, merged) ?: return false
            }
            val refreshed = if (manual) ensureQueryIndex() else configuration
            if (refreshed.revision != expected) return false
            refreshQueryFiles(listOf(ticket.fileId), refreshed)
            if (withCurrentCatalogPreferences(expected) { writable.setTransactionSuccessful(); true } != true)
                return false
        } finally { writable.endTransaction() }
        if (manual) changed() else metadataChanged()
        return true
    }

    /**
     * Earlier Libretro matching promoted screenshots/title screens into the cover field.
     * Repair only proven, unlocked aliases, preserving the cached image and manual choices.
     * No ROM access, decoder or network request is needed.
     */
    internal fun repairLegacyGameCover(fileId: String) = queryLock.withLock catalog@ {
        ensureQueryIndex()
        val writable = db.writableDatabase
        val old = GameMetadataStorage.read(writable, fileId) ?: return@catalog
        if ("cover" in old.lockedFields || artworkPinned(fileId, GameArtworkKind.COVER)) return@catalog
        val cover = old.coverUrl ?: return@catalog
        if ((old.artworkProviders["cover"] ?: old.provider) != GameMetadataProviderIds.LIBRETRO) return@catalog
        val kind = when {
            cover.contains("/Named_Snaps/") && cover == old.backdropUrl -> GameArtworkKind.BACKDROP
            cover.contains("/Named_Titles/") && cover == old.titleScreenUrl -> GameArtworkKind.TITLE
            else -> return@catalog
        }
        val realCover = cover.replace(if (kind == GameArtworkKind.BACKDROP) "/Named_Snaps/" else "/Named_Titles/", "/Named_Boxarts/")
        val oldPath = artworkPath(fileId, GameArtworkKind.COVER)
        val destination = artworkPath(fileId, kind)
        writable.beginTransaction()
        try {
            GameMetadataStorage.write(writable, fileId, old.copy(coverUrl = realCover))
            if (oldPath != null) {
                if (destination == null) writable.execSQL(
                    "UPDATE game_artwork SET kind=? WHERE file_id=? AND kind='cover' AND pinned=0",
                    arrayOf(kind.key, fileId))
                else writable.delete("game_artwork", "file_id=? AND kind='cover' AND pinned=0", arrayOf(fileId))
            }
            refreshQueryFiles(listOf(fileId), ensureQueryIndex())
            writable.setTransactionSuccessful()
        } finally { writable.endTransaction() }
        if (destination != null && oldPath != null && destination != oldPath) artworkFiles.removePath(oldPath)
        metadataChanged()
    }

    fun artworkPath(fileId: String, kind: GameArtworkKind): String? = queryLock.withLock catalog@ {
        ensureQueryIndex()
        db.readableDatabase.rawQuery("SELECT path FROM game_artwork WHERE file_id=? AND kind=?",
            arrayOf(fileId, kind.key)).use { if (it.moveToFirst()) it.getString(0) else null }
    }

    fun artworkPinned(fileId: String, kind: GameArtworkKind): Boolean = queryLock.withLock catalog@ {
        ensureQueryIndex()
        db.readableDatabase.rawQuery("SELECT pinned FROM game_artwork WHERE file_id=? AND kind=?",
            arrayOf(fileId, kind.key)).use { it.moveToFirst() && it.getInt(0) == 1 }
    }

    /** A staged image is always consumed, including stale work and attempts to replace a pin. */
    fun setArtwork(ticket: GameMetadataTicket, kind: GameArtworkKind, staged: GameArtworkFile?,
                   pinned: Boolean = false): Boolean = commitArtwork(ticket, kind, staged, pinned, null)

    /** Local sidecars are curated but not explicit user edits. Publish image and metadata lock
     * together, and never replace a pin or an explicit artwork lock created during source IO. */
    internal fun setLocalArtwork(ticket: GameMetadataTicket, kind: GameArtworkKind,
                                 staged: GameArtworkFile, fallbackTitle: String): Boolean =
        commitArtwork(ticket, kind, staged, true, fallbackTitle)

    private fun commitArtwork(ticket: GameMetadataTicket, kind: GameArtworkKind, staged: GameArtworkFile?,
                              pinned: Boolean, localTitle: String?): Boolean = queryLock.withLock catalog@ {
        val configuration = ensureQueryIndex()
        if (!accepts(ticket) || ((!pinned || localTitle != null) && artworkPinned(ticket.fileId, kind))) {
            staged?.let(artworkFiles::discard)
            return@catalog false
        }
        val writable = db.writableDatabase
        val localMetadata = localTitle?.let { title ->
            val current = GameMetadataStorage.read(writable, ticket.fileId) ?: GameMetadata(title = title)
            if (gameArtworkLock(kind) in current.lockedFields) {
                staged?.let(artworkFiles::discard)
                return@catalog false
            }
            current.withArtwork(kind, null, null, null).copy(
                lockedFields = current.lockedFields + gameArtworkLock(kind),
                updatedAt = System.currentTimeMillis()).bounded()
        }
        val previous = artworkPath(ticket.fileId, kind)
        var nextPath: String? = null
        var committed = false
        try {
            nextPath = staged?.let { artworkFiles.commit(ticket.fileId, kind, it) }
            writable.beginTransaction()
            try {
                if (nextPath == null) writable.delete("game_artwork", "file_id=? AND kind=?", arrayOf(ticket.fileId, kind.key))
                else writable.execSQL("""INSERT OR REPLACE INTO game_artwork(file_id,kind,path,bytes,pinned,updated_at,
                    image_width,image_height,geometry_checked) VALUES(?,?,?,?,?,?,?,?,1)""",
                    arrayOf<Any>(ticket.fileId, kind.key, nextPath, staged!!.bytes,
                        if (pinned) 1 else 0, System.currentTimeMillis(), staged.width, staged.height))
                localMetadata?.let { GameMetadataStorage.write(writable, ticket.fileId, it) }
                refreshQueryFiles(listOf(ticket.fileId), configuration)
                // The source may have been replaced while validating or moving the image.
                // Reject the old ticket's SQL publication; finally consumes the staged file.
                if (withCurrentCatalogPreferences(configuration.revision) {
                        writable.setTransactionSuccessful()
                        true
                    } != true) return@catalog false
            } finally { writable.endTransaction() }
            committed = true
        } finally {
            staged?.let(artworkFiles::discard)
            if (!committed) nextPath?.let(artworkFiles::removePath)
        }
        previous?.takeIf { it != nextPath }?.let(artworkFiles::removePath)
        if (metadataBatchDepth == 0) trimArtwork()
        else if (!pinned && staged != null) artworkTrimPending = true
        metadataChanged()
        true
    }

    fun lookupStatus(fileId: String, provider: String, fingerprint: String,
                     now: Long = System.currentTimeMillis()): String? = queryLock.withLock catalog@ {
        ensureQueryIndex()
        db.readableDatabase.rawQuery("""SELECT status FROM game_metadata_checks
            WHERE file_id=? AND provider=? AND fingerprint=? AND expires_at>?""",
            arrayOf(fileId, provider, fingerprint, now.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
    }

    fun saveLookupStatus(ticket: GameMetadataTicket, provider: String, fingerprint: String,
                         status: String, expiresAt: Long): Boolean = queryLock.withLock catalog@ {
        require(provider.length in 1..64 && fingerprint.length in 1..256)
        require(status in setOf("found", "not_found", "ambiguous"))
        val configuration = ensureQueryIndex()
        if (!accepts(ticket)) return@catalog false
        val writable = db.writableDatabase
        writable.beginTransaction()
        try {
            writable.execSQL("""INSERT OR REPLACE INTO game_metadata_checks
                (file_id,provider,fingerprint,status,expires_at) VALUES(?,?,?,?,?)""",
                arrayOf<Any>(ticket.fileId, provider, fingerprint, status, expiresAt))
            // Query matches and each image's miss coexist. Expired/old identity variants are
            // pruned per ROM, avoiding an unbounded history or a whole-table expiry scan.
            writable.delete("game_metadata_checks", "file_id=? AND expires_at<=?",
                arrayOf(ticket.fileId, System.currentTimeMillis().toString()))
            writable.execSQL("""DELETE FROM game_metadata_checks WHERE file_id=? AND rowid NOT IN (
                SELECT rowid FROM game_metadata_checks WHERE file_id=? ORDER BY expires_at DESC,rowid DESC LIMIT 32)""",
                arrayOf(ticket.fileId, ticket.fileId))
            // A late miss must not suppress a lookup for a replacement source.
            if (withCurrentCatalogPreferences(configuration.revision) {
                    writable.setTransactionSuccessful()
                    true
                } != true) return@catalog false
        } finally { writable.endTransaction() }
        true
    }

    data class MediaStorage(val metadata: Int, val artwork: Int, val artworkBytes: Long, val removableArtworkBytes: Long)

    suspend fun mediaStorage(): MediaStorage = withContext(Dispatchers.IO) {
        queryLock.withLock catalog@ {
            val readable = db.readableDatabase
            val metadata = readable.rawQuery("SELECT COUNT(*) FROM game_metadata", null)
                .use { it.moveToFirst(); it.getInt(0) }
            readable.rawQuery("""SELECT COUNT(*),COALESCE(SUM(bytes),0),
                COALESCE(SUM(CASE WHEN pinned=0 THEN bytes ELSE 0 END),0) FROM game_artwork""", null)
                .use { it.moveToFirst(); MediaStorage(metadata, it.getInt(0), it.getLong(1), it.getLong(2)) }
        }
    }

    /** Delete only app-owned, unpinned artwork, never manually chosen images or source files.
     * Invalidate outstanding tickets before the transaction commits so a late download cannot
     * recreate an image from the old operation. Normal browsing may fetch it again later. */
    suspend fun clearDownloadedArtwork(): Int = withContext(Dispatchers.IO) {
        queryLock.withLock catalog@ {
            val configuration = ensureQueryIndex()
            val writable = db.writableDatabase
            val removed = writable.rawQuery("SELECT file_id,path FROM game_artwork WHERE pinned=0", null)
                .use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0) to rows.getString(1)) } }
            val ids = removed.map { it.first }.toSet()
            writable.beginTransaction()
            try {
                writable.delete("game_artwork", "pinned=0", null)
                ids.chunked(400).forEach { batch ->
                    val clause = "file_id IN (${batch.joinToString(",") { "?" }})"
                    writable.delete("game_metadata_guards", clause, batch.toTypedArray())
                    writable.delete("game_metadata_checks", clause, batch.toTypedArray())
                }
                refreshQueryFiles(ids, configuration)
                writable.setTransactionSuccessful()
            } finally { writable.endTransaction() }
            removed.forEach { (_, path) -> artworkFiles.removePath(path) }
            if (removed.isNotEmpty()) changed()
            removed.size
        }
    }

    /** Only discard automatically obtained online text. Preserve local information, portable
     * edits, explicitly matched games, protected fields, and all artwork. */
    suspend fun resetAutomaticMetadata(): Int = withContext(Dispatchers.IO) {
        queryLock.withLock catalog@ {
            val configuration = ensureQueryIndex()
            val writable = db.writableDatabase
            val protected = preferences.gameLibraryOverrides.filter { it.metadata != null }
                .map { it.sourceId to it.path }.toSet()
            val ids = writable.rawQuery("""SELECT m.file_id,m.payload,g.source_id,g.path
                FROM game_metadata m JOIN game_entries g ON g.file_id=m.file_id""", null).use { rows ->
                buildSet {
                    while (rows.moveToNext()) {
                        val data = GameMetadataStorage.decode(rows.getString(1)) ?: continue
                        if (!data.matchLocked && data.lockedFields.isEmpty() &&
                            data.provider in setOf(GameMetadataProviderIds.LIBRETRO,
                                GameMetadataProviderIds.SCREENSCRAPER, GameMetadataProviderIds.THEGAMESDB) &&
                            (rows.getString(2) to rows.getString(3)) !in protected) add(rows.getString(0))
                    }
                }
            }
            writable.beginTransaction()
            try {
                ids.chunked(400).forEach { batch ->
                    val clause = "file_id IN (${batch.joinToString(",") { "?" }})"
                    writable.delete("game_metadata", clause, batch.toTypedArray())
                    writable.delete("game_metadata_guards", clause, batch.toTypedArray())
                    writable.delete("game_metadata_checks", clause, batch.toTypedArray())
                }
                refreshQueryFiles(ids, configuration)
                writable.setTransactionSuccessful()
            } finally { writable.endTransaction() }
            if (ids.isNotEmpty()) changed()
            ids.size
        }
    }

    /** Applies a changed disk budget on IO even if the library is not currently scraping. */
    internal fun applyArtworkBudget() = queryLock.withLock catalog@ {
        ensureQueryIndex()
        if (trimArtwork()) metadataChanged()
    }

    private fun trimArtwork(): Boolean {
        val writable = db.writableDatabase
        var bytes = writable.rawQuery("SELECT COALESCE(SUM(bytes),0) FROM game_artwork WHERE pinned=0", null)
            .use { it.moveToFirst(); it.getLong(0) }
        val budget = artworkFiles.budgetBytes(preferences.gameMetadataOptions.artworkCacheMb, bytes)
        if (bytes <= budget) return false
        val evicted = mutableListOf<Triple<String, String, String>>()
        writable.rawQuery("SELECT file_id,kind,path,bytes FROM game_artwork WHERE pinned=0 ORDER BY CASE WHEN kind='cover' THEN 1 ELSE 0 END,updated_at", null).use { rows ->
            while (bytes > budget && rows.moveToNext()) {
                evicted += Triple(rows.getString(0), rows.getString(1), rows.getString(2))
                bytes -= rows.getLong(3)
            }
        }
        writable.beginTransaction()
        try {
            evicted.forEach { (file, kind, _) -> writable.delete("game_artwork", "file_id=? AND kind=?", arrayOf(file, kind)) }
            refreshQueryFiles(evicted.map { it.first }.toSet(), ensureQueryIndex())
            writable.setTransactionSuccessful()
        } finally { writable.endTransaction() }
        evicted.forEach { artworkFiles.removePath(it.third) }
        return evicted.isNotEmpty()
    }

    /** Read configuration only once per actual preference change, not per search keystroke. */
    private data class QueryConfiguration(
        val revision: GameLibraryRevision,
        val sourceIds: Set<String>,
        val scopeValues: Map<String, String>,
        val folders: Map<String, GameLibraryFolder>,
        val overrides: Map<Pair<String, String>, GamePortableState>,
        val signature: String,
    ) {
        val folderJson get() = revision.folders
        val overrideJson get() = revision.overrides
        val sourceScopes get() = revision.sourceScopes
    }

    private fun currentQueryConfiguration(): QueryConfiguration {
        // Cheap unchanged path: no preference-map allocation or repeated JSON parsing.
        val observed = revisionSnapshot().browseConfiguration()
        queryConfiguration?.takeIf { it.revision == observed }?.let { return it }
        // Backup/source replacement holds this lock across the related preference writes.
        // Capture the raw strings together, then decode exactly those strings off that lock.
        val revision = synchronized(preferences.fileSourceLock) { gameCatalogPreferenceRevision(prefs.all) }
        queryConfiguration?.takeIf { it.revision == revision }?.let { return it }
        val configuredFolders = validFolders(preferences.decodeGameLibraryFolders(revision.folders))
        val managedId = com.ambient.tv.data.files.ManagedGameContentSource.ID
        val sourceIds = preferences.decodeFileSources(revision.sources).mapTo(hashSetOf()) { it.id }
        // A virtual source without any installed/assigned folders contributes no projection
        // data; adding it unconditionally invalidates every existing user's index.
        if (configuredFolders.any { it.sourceId == managedId }) sourceIds.add(managedId)
        val signature = gameQueryDigest(listOf(GameLibraryQueryIndex.POLICY_VERSION.toString(),
            revision.folders, revision.overrides, revision.sourceScopes) + sourceIds.sorted())
        return QueryConfiguration(revision, sourceIds, preferences.decodeFilePlaybackScopes(revision.sourceScopes),
            configuredFolders.filter { it.sourceId in sourceIds }.associateBy { it.id },
            preferences.decodeGameLibraryOverrides(revision.overrides).associateBy { it.sourceId to it.path },
            signature)
    }

    /** A backup/import rebuilds local display data once; scans and single-ROM edits update only affected files. */
    private fun ensureQueryIndex(signal: CancellationSignal? = null): QueryConfiguration {
        while (true) {
            signal?.throwIfCanceled()
            val configuration = currentQueryConfiguration()
            val previous = queryConfiguration
            if (configuration === previous && artworkReconciled) return configuration
            val writable = db.writableDatabase
            val nested = writable.inTransaction()
            if (configuration !== previous && GameLibraryQueryIndex.signature(writable, signal = signal) != configuration.signature) {
                val incrementalFrom = previous?.takeIf {
                    it.folderJson == configuration.folderJson && it.sourceIds == configuration.sourceIds &&
                        it.sourceScopes == configuration.sourceScopes
                }
                // A manual edit can refresh its portable overrides inside its enclosing
                // write. Structural repairs require their own top-level transaction:
                // otherwise file deletion and preference cleanup could outlive a rollback.
                if (nested && incrementalFrom == null)
                    throw IOException("Game library configuration changed during catalog write")
                var abandoned = emptySet<String>()
                var removedChoices = emptySet<Pair<String, String>>()
                signal?.throwIfCanceled()
                var accepted = false
                writable.beginTransaction()
                try {
                    if (!nested) removedChoices = pruneRemovedAssignments(writable, configuration, signal)
                    restorePortableMetadata(writable, configuration, previous, signal)
                    signal?.throwIfCanceled()
                    if (incrementalFrom != null) {
                        val changedPaths = (incrementalFrom.overrides.keys + configuration.overrides.keys).filter {
                            incrementalFrom.overrides[it] != configuration.overrides[it]
                        }
                        val ids = linkedSetOf<String>()
                        changedPaths.forEach { (source, path) ->
                            signal?.throwIfCanceled()
                            writable.rawQuery("SELECT file_id FROM game_entries WHERE source_id=? AND path=?",
                                arrayOf(source, path), signal).use { rows ->
                                while (rows.moveToNext()) { signal?.throwIfCanceled(); ids += rows.getString(0) }
                            }
                        }
                        refreshQueryFiles(ids, configuration, signal = signal)
                    } else {
                        reconcileVerifiedMetadataTitles(writable, configuration, signal)
                        signal?.throwIfCanceled()
                        writable.delete("game_query", null, null)
                        forEachIndexedGame(configuration, signal = signal) { game ->
                            signal?.throwIfCanceled()
                            putQueryGame(writable, game, configuration, checkExisting = false)
                        }
                    }
                    abandoned = pruneOrphanedMetadata(writable, signal)
                    signal?.throwIfCanceled()
                    GameLibraryQueryIndex.signature(writable, configuration.signature)
                    // Reject a retired import/configuration before marking this transaction
                    // successful. The database signature is always the exact input signature.
                    synchronized(preferences.fileSourceLock) {
                        signal?.throwIfCanceled()
                        if (revisionSnapshot().browseConfiguration() == configuration.revision) {
                            writable.setTransactionSuccessful()
                            accepted = true
                        }
                    }
                } finally { writable.endTransaction() }
                if (!accepted) {
                    // A failed nested transaction also rolls back its caller: do not retry it here.
                    if (nested) throw IOException("Game library configuration changed")
                    continue
                }
                if (nested) {
                    // Android only commits the outermost transaction. An inner success is
                    // provisional; do not cache it or perform irreversible filesystem work.
                    // Invalidate even the old cached inputs: the outer writer might commit
                    // these new rows while preferences return to their previous revision.
                    queryConfiguration = null
                    if (abandoned.isNotEmpty()) artworkReconciled = false
                    return configuration
                }
                // Record the exact committed inputs before any preference cleanup. A later
                // configuration must go through its own SQL reconciliation, never just be stamped.
                queryConfiguration = configuration
                if (previous != null) catalogRevision.incrementAndGet()
                // Files are removed only after the catalog transaction succeeds. A crash between
                // these steps leaves a harmless orphan, collected during the next reconciliation.
                abandoned.forEach(artworkFiles::remove)
                if (purgePortableChoices(removedChoices, configuration.revision)) continue
            }
            if (nested) {
                // A matching signature can itself belong to the enclosing uncommitted
                // write. Reconciliation of physical artwork always waits for top-level IO.
                if (configuration !== previous) queryConfiguration = null
                return configuration
            }
            queryConfiguration = configuration
            if (!artworkReconciled) {
                val retained = writable.rawQuery("SELECT path FROM game_artwork", null).use { rows -> buildSet {
                    while (rows.moveToNext()) add(rows.getString(0))
                } }
                artworkFiles.reconcile(retained)
                artworkReconciled = true
            }
            return configuration
        }
    }

    /** Reconcile folder/source removal from Settings, backups and Companion without any NAS IO. */
    private fun pruneRemovedAssignments(writable: SQLiteDatabase,
                                        configuration: QueryConfiguration,
                                        signal: CancellationSignal?): Set<Pair<String, String>> {
        val storedScopes = writable.rawQuery("SELECT folder_id,source_id,path,source_scope FROM game_folder_scopes", null, signal)
            .use { rows -> buildMap { while (rows.moveToNext()) {
                signal?.throwIfCanceled()
                put(rows.getString(0), Triple(rows.getString(1), rows.getString(2), rows.getString(3)))
            } } }
        val currentScopes = configuration.scopeValues
        val changedFolders = configuration.folders.filter { (id, folder) ->
            storedScopes[id]?.let { it != Triple(folder.sourceId, folder.path, currentScopes[folder.sourceId].orEmpty()) } == true
        }.keys
        val groups = writable.rawQuery("SELECT DISTINCT folder_id,source_id FROM game_entries", null, signal).use { rows -> buildList {
            while (rows.moveToNext()) { signal?.throwIfCanceled(); add(rows.getString(0) to rows.getString(1)) }
        } }
        val removedChoices = hashSetOf<Pair<String, String>>()
        groups.forEach { (folderId, sourceId) ->
            signal?.throwIfCanceled()
            val folder = configuration.folders[folderId]
            if (folder == null || folder.sourceId != sourceId || folderId in changedFolders) {
                // An observed removal retires old tickets even if the SQL repair rolls back.
                // A later restore of the same folder ID must not revive those tickets.
                folderEpochs[folderId] = (folderEpochs[folderId] ?: 0L) + 1L
                // An incoming backup may already carry portable choices for the replacement
                // source incarnation. Evict old local rows, not choices still covered by
                // a current assignment (which may not have been scanned on this device).
                val remaining = configuration.folders.values.filter { it.sourceId == sourceId }
                removedChoices += existingChoices(writable, "folder_id=? AND source_id=?",
                    arrayOf(folderId, sourceId), configuration, signal).filterNot { (source, path) ->
                    signal?.throwIfCanceled()
                    remaining.any { folderContains(it, source, path) }
                }
                writable.delete("game_entries", "folder_id=? AND source_id=?", arrayOf(folderId, sourceId))
            }
        }
        storedScopes.keys.filterNot(configuration.folders::containsKey).forEach {
            signal?.throwIfCanceled()
            writable.delete("game_folder_scopes", "folder_id=?", arrayOf(it))
        }
        configuration.folders.forEach { (id, folder) ->
            signal?.throwIfCanceled()
            val expected = Triple(folder.sourceId, folder.path, currentScopes[folder.sourceId].orEmpty())
            if (storedScopes[id] != expected) writable.execSQL(
                "INSERT OR REPLACE INTO game_folder_scopes(folder_id,source_id,path,source_scope) VALUES(?,?,?,?)",
                arrayOf(id, expected.first, expected.second, expected.third))
        }
        return removedChoices
    }

    /** Only retain at most the existing 5,000 portable keys while streaming a large deletion. */
    private fun existingChoices(writable: SQLiteDatabase, where: String, args: Array<String>,
                                configuration: QueryConfiguration, signal: CancellationSignal? = null): Set<Pair<String, String>> {
        if (configuration.overrides.isEmpty()) return emptySet()
        return writable.rawQuery("SELECT source_id,path FROM game_entries WHERE $where", args, signal).use { rows -> buildSet {
            while (rows.moveToNext()) {
                signal?.throwIfCanceled()
                val key = rows.getString(0) to rows.getString(1)
                if (key in configuration.overrides) add(key)
            }
        } }
    }

    private fun purgePortableChoices(candidates: Set<Pair<String, String>>,
                                     expected: GameLibraryRevision? = null): Boolean {
        if (candidates.isEmpty()) return false
        val removed = candidates.filterTo(hashSetOf()) { (source, path) ->
            !db.readableDatabase.rawQuery("""SELECT 1 FROM game_entries g JOIN game_query q ON q.file_id=g.file_id
                WHERE g.source_id=? AND g.path=? LIMIT 1""", arrayOf(source, path)).use { it.moveToFirst() }
        }
        if (removed.isEmpty()) return false
        return synchronized(preferences.fileSourceLock) {
            if (expected != null && revisionSnapshot().browseConfiguration() != expected)
                return@synchronized false
            val old = preferences.gameLibraryOverrides
            val next = old.filterNot { (it.sourceId to it.path) in removed }
            if (next == old) return@synchronized false
            preferences.gameLibraryOverrides = next
            true
        }
    }

    private fun restorePortableMetadata(writable: SQLiteDatabase, configuration: QueryConfiguration,
                                        previous: QueryConfiguration?, signal: CancellationSignal?) {
        configuration.overrides.forEach { (key, value) ->
            signal?.throwIfCanceled()
            val incoming = value.metadata?.bounded() ?: return@forEach
            if (previous?.overrides?.get(key)?.metadata == incoming) return@forEach
            val ids = writable.rawQuery("SELECT DISTINCT file_id FROM game_entries WHERE source_id=? AND path=?",
                arrayOf(key.first, key.second), signal).use { rows -> buildList {
                while (rows.moveToNext()) { signal?.throwIfCanceled(); add(rows.getString(0)) }
            } }
            ids.forEach { id ->
                signal?.throwIfCanceled()
                val current = GameMetadataStorage.read(writable, id)
                // A projection-policy migration must not roll back later automatic enrichment.
                val restored = if (current != null && current.updatedAt > incoming.updatedAt &&
                    current.provider == incoming.provider && current.providerGameId == incoming.providerGameId)
                    GameMetadataStorage.merge(incoming, current, manual = false) else incoming
                if (current != restored) GameMetadataStorage.write(writable, id, restored)
            }
        }
    }

    private fun pruneOrphanedMetadata(writable: SQLiteDatabase, signal: CancellationSignal? = null): Set<String> {
        val orphaned = writable.rawQuery("""SELECT file_id FROM (
            SELECT file_id FROM game_metadata UNION SELECT file_id FROM game_artwork
            UNION SELECT file_id FROM game_metadata_checks UNION SELECT file_id FROM game_metadata_guards) candidates
            WHERE NOT EXISTS(SELECT 1 FROM game_query q WHERE q.file_id=candidates.file_id)""", null, signal).use { rows -> buildSet {
            while (rows.moveToNext()) { signal?.throwIfCanceled(); add(rows.getString(0)) }
        } }
        orphaned.chunked(400).forEach { ids ->
            signal?.throwIfCanceled()
            val clause = "file_id IN (${ids.joinToString(",") { "?" }})"
            for (table in listOf("game_metadata", "game_artwork", "game_metadata_checks", "game_metadata_guards"))
                writable.delete(table, clause, ids.toTypedArray())
        }
        return orphaned
    }

    private fun refreshQueryFiles(fileIds: Collection<String>, configuration: QueryConfiguration,
                                  updateVerifiedMetadata: Boolean = false, resolveCatalogNames: Boolean = false,
                                  signal: CancellationSignal? = null) {
        val writable = db.writableDatabase
        // A catalog can contain several editions of the same game. Reuse bounded prefix
        // lookups within this transaction, never across a DAT generation change.
        val catalogSystems = if (resolveCatalogNames) writable.rawQuery(
            "SELECT DISTINCT system_id FROM game_dat_entries", null).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
        } else emptySet()
        val names = object : LinkedHashMap<Pair<String, String>, List<String>>(256, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, List<String>>?): Boolean =
                size > 2048
        }
        fileIds.chunked(400).forEach { ids ->
            signal?.throwIfCanceled()
            val clause = "file_id IN (${ids.joinToString(",") { "?" }})"
            val removed = ids.toMutableSet()
            // At most 400 selected rows. Close the source cursor before a DAT correction
            // updates a metadata row that was part of its join.
            val games = buildList { forEachIndexedGame(configuration, clause, ids.toTypedArray(), signal = signal, consume = ::add) }
            for (game in games) {
                signal?.throwIfCanceled()
                var current = if (updateVerifiedMetadata) refreshVerifiedMetadataTitle(writable, game) else game
                if (current.systemId in catalogSystems && current.verifiedTitle.isNullOrBlank() &&
                    current.customTitle.isNullOrBlank()) {
                    val previous = GameMetadataStorage.read(writable, current.fileId)
                    if (previous?.matchLocked != true && previous?.lockedFields?.contains("title") != true &&
                        (previous == null || previous.provider == GameMetadataProviderIds.LIBRETRO ||
                            previous.title.isBlank())) {
                        val titles = localGameCatalogMatches(current, previous) { system, query ->
                            names.getOrPut(system to gameDatSearchKey(query)) { searchDatTitlePrefixes(system, query) }
                        }
                        catalogDisplayMetadata(current, previous, titles)?.let { named ->
                            val merged = GameMetadataStorage.merge(previous, named, manual = false)
                            GameMetadataStorage.write(writable, current.fileId, merged)
                            current = current.copy(title = merged.title, metadataTitle = merged.title)
                        }
                    }
                }
                putQueryGame(writable, current, configuration)
                removed.remove(game.fileId)
            }
            if (removed.isNotEmpty()) writable.delete("game_query",
                "file_id IN (${removed.joinToString(",") { "?" }})", removed.toTypedArray())
        }
    }

    /** Repair previously cached automatic names once when the display projection is rebuilt. */
    private fun reconcileVerifiedMetadataTitles(writable: SQLiteDatabase, configuration: QueryConfiguration,
                                                signal: CancellationSignal?) {
        var afterFileId = ""
        while (true) {
            signal?.throwIfCanceled()
            // Keyset batches also advance past protected matches. Close both source cursors
            // before updating metadata, and leave the full projection rebuild to the caller.
            val ids = writable.rawQuery("""SELECT DISTINCT g.file_id
                FROM game_entries g JOIN game_metadata m ON m.file_id=g.file_id
                WHERE g.file_id>? AND m.title IS NOT NULL AND (
                    (g.verified_title IS NOT NULL AND g.verified_title!='' AND m.title!=g.verified_title)
                    OR (g.system_id IN ('quake','quake2') AND LOWER(g.filename) LIKE 'pak0.pak%'))
                ORDER BY g.file_id LIMIT 400""", arrayOf(afterFileId), signal).use { rows ->
                buildList { while (rows.moveToNext()) { signal?.throwIfCanceled(); add(rows.getString(0)) } }
            }
            if (ids.isEmpty()) return
            val clause = "file_id IN (${ids.joinToString(",") { "?" }})"
            val games = buildList { forEachIndexedGame(configuration, clause, ids.toTypedArray(), signal = signal, consume = ::add) }
            games.forEach { signal?.throwIfCanceled(); refreshVerifiedMetadataTitle(writable, it) }
            afterFileId = ids.last()
        }
    }

    /** A new catalog name is visible even with automatic online metadata disabled. */
    private fun refreshVerifiedMetadataTitle(writable: SQLiteDatabase, game: LibraryGame): LibraryGame {
        if (game.customTitle != null || game.metadataTitle.isNullOrBlank()) return game
        val verified = game.verifiedTitle?.takeIf(String::isNotBlank)
        if (verified == game.metadataTitle) return game
        // Avoid another SQLite lookup for the ordinary, unverified ROM.
        if (verified == null && game.systemId !in setOf("quake", "quake2")) return game
        val metadata = GameMetadataStorage.read(writable, game.fileId) ?: return game
        if (metadata.provider != GameMetadataProviderIds.LIBRETRO || metadata.matchLocked ||
            "title" in metadata.lockedFields) return game
        val corrected = verified ?: correctedEngineMetadataTitle(game, metadata) ?: return game
        // Keep the old provider identity and freshness: the next online refresh sees that
        // its canonical name differs and resolves artwork for the newly identified name.
        GameMetadataStorage.write(writable, game.fileId, metadata.copy(title = corrected))
        return game.copy(title = corrected, metadataTitle = corrected)
    }

    private fun putQueryGame(writable: SQLiteDatabase, game: LibraryGame, configuration: QueryConfiguration,
                             checkExisting: Boolean = true) =
        GameLibraryQueryIndex.put(writable, game, GameSystems.byId(game.systemId)?.shortName ?: game.systemId,
            checkExisting, configuration.folders[game.folderId]?.path?.length ?: 0)

    /** Streaming grouping keeps only one overlap candidate in memory, even on initial migration. */
    private fun forEachIndexedGame(
        configuration: QueryConfiguration,
        where: String? = null,
        args: Array<String>? = null,
        deduplicate: Boolean = true,
        includeIncompatible: Boolean = false,
        signal: CancellationSignal? = null,
        consume: (LibraryGame) -> Unit,
    ) {
        val clause = where?.let { " WHERE " + it.replace(Regex("\\b(file_id|folder_id)\\b"), "g.$1") }.orEmpty()
        db.readableDatabase.rawQuery("""SELECT g.folder_id,g.file_id,g.source_id,g.path,g.filename,g.system_id,
            g.internal_title,g.file_size,g.modified,g.favorite,g.last_played,g.manual_title,g.verified_title,
            g.probe_version,g.dat_version,g.archive_crc,g.dat_checked,m.title,m.year,c.path,COALESCE(b.path,t.path),
            c.image_width,c.image_height,m.region,m.platform,g.dat_crc,m.genres,
            COALESCE((SELECT f.genre FROM game_dat_facts f WHERE f.system_id=g.system_id
                    AND f.crc32=COALESCE(g.archive_crc,g.dat_crc) AND f.genre IS NOT NULL),
                (SELECT f.genre FROM game_dat_facts f WHERE f.system_id=g.system_id AND g.verified_title IS NOT NULL
                    AND f.title=g.verified_title AND f.genre IS NOT NULL LIMIT 1))
            FROM game_entries g LEFT JOIN game_metadata m ON m.file_id=g.file_id
            LEFT JOIN game_artwork c ON c.file_id=g.file_id AND c.kind='cover'
            LEFT JOIN game_artwork b ON b.file_id=g.file_id AND b.kind='backdrop'
            LEFT JOIN game_artwork t ON t.file_id=g.file_id AND t.kind='title'
            $clause ORDER BY g.file_id,g.rowid""", args, signal).use { cursor ->
            var selected: LibraryGame? = null
            var depth = -1
            while (cursor.moveToNext()) {
                if (Thread.interrupted()) throw InterruptedException()
                signal?.throwIfCanceled()
                val folder = configuration.folders[cursor.getString(0)] ?: continue
                val filename = cursor.getString(4)
                if (!includeIncompatible && !cachedGameMatchesFolder(folder, cursor.getString(2), filename, cursor.getString(5))) continue
                val portable = configuration.overrides[cursor.getString(2) to cursor.getString(3)]
                val custom = portable?.title?.takeIf(String::isNotBlank)
                    ?: cursor.getString(11)?.takeIf(String::isNotBlank)
                val verified = cursor.getString(12)?.takeIf(String::isNotBlank)
                val internal = cursor.getString(6)?.takeIf(String::isNotBlank)
                val game = LibraryGame(
                    fileId = cursor.getString(1), folderId = cursor.getString(0),
                    sourceId = cursor.getString(2), path = cursor.getString(3), filename = filename,
                    systemId = cursor.getString(5), title = custom ?: cursor.getString(17)?.takeIf(String::isNotBlank)
                        ?: verified ?: internal ?: gameFilenameLookupTitle(cursor.getString(5), filename, cursor.getString(3)),
                    internalTitle = cursor.getString(6), size = cursor.getLong(7), modified = cursor.getLong(8),
                    favorite = portable?.favorite ?: (cursor.getInt(9) == 1),
                    lastPlayed = maxOf(cursor.getLong(10), portable?.lastPlayed ?: 0L),
                    customTitle = custom, verifiedTitle = verified, probeVersion = cursor.getInt(13),
                    datVersion = cursor.getLong(14), archiveCrc = cursor.getString(15), datChecked = cursor.getInt(16) == 1,
                    metadataTitle = cursor.getString(17), metadataYear = if (cursor.isNull(18)) null else cursor.getInt(18),
                    coverPath = cursor.getString(19), backdropPath = cursor.getString(20),
                    coverWidth = if (cursor.isNull(21)) null else cursor.getInt(21),
                    coverHeight = if (cursor.isNull(22)) null else cursor.getInt(22),
                    metadataRegion = cursor.getString(23), metadataPlatform = cursor.getString(24),
                    datCrc = cursor.getString(25),
                    metadataCategory = gameCategoryKey(cursor.getString(26), cursor.getString(27)),
                )
                if (!deduplicate) { consume(game); continue }
                if (selected?.fileId != game.fileId) {
                    selected?.let(consume)
                    selected = game
                    depth = folder.path.length
                } else if (folder.path.length > depth) {
                    selected = game
                    depth = folder.path.length
                }
            }
            selected?.let(consume)
        }
    }

    fun setFavorite(fileId: String, value: Boolean) = editGame(fileId) { writable ->
        writable.execSQL("UPDATE game_entries SET favorite=? WHERE file_id=?",
            arrayOf<Any>(if (value) 1 else 0, fileId))
    }

    fun recordPlayed(fileId: String) = editGame(fileId) { writable ->
        writable.execSQL("UPDATE game_entries SET last_played=? WHERE file_id=?",
            arrayOf<Any>(System.currentTimeMillis(), fileId))
    }

    private fun editGame(fileId: String, edit: (SQLiteDatabase) -> Unit) = queryLock.withLock catalog@ {
        val configuration = ensureQueryIndex()
        val effective = game(fileId) ?: return@catalog
        val writable = db.writableDatabase
        var committed = false
        writable.beginTransaction()
        try {
            // Imported choices are authoritative. Editing one field must not replace an
            // imported name/newer play time with an older raw scanner row's other fields.
            val favorite = if (effective.favorite) 1 else 0
            writable.execSQL("""UPDATE game_entries SET manual_title=?,favorite=?,last_played=?
                WHERE file_id=? AND (manual_title IS NOT ? OR favorite!=? OR last_played!=?)""",
                arrayOf<Any?>(effective.customTitle, favorite, effective.lastPlayed, fileId,
                    effective.customTitle, favorite, effective.lastPlayed))
            edit(writable)
            val expected = savePortableChoice(fileId, configuration.revision)
                ?: throw IOException("Game library configuration changed")
            val refreshed = ensureQueryIndex()
            if (refreshed.revision != expected)
                throw IOException("Game library configuration changed")
            refreshQueryFiles(listOf(fileId), refreshed)
            if (withCurrentCatalogPreferences(expected) { writable.setTransactionSuccessful(); true } != true)
                throw IOException("Game library configuration changed")
            committed = true
        } finally {
            writable.endTransaction()
            if (!committed) queryConfiguration = null
        }
        changed()
    }

    private fun savePortableChoice(
        fileId: String, expected: GameLibraryRevision, metadata: GameMetadata? = null,
    ): GameLibraryRevision? = db.readableDatabase.rawQuery(
        "SELECT source_id,path,manual_title,favorite,last_played FROM game_entries WHERE file_id=? LIMIT 1",
        arrayOf(fileId)
    ).use { rows ->
        if (!rows.moveToFirst()) return@use null
        // An import can replace both the source ID's owner and its portable choices.
        // Compare and update under the same lock as the importer, not just its setter.
        withCurrentCatalogPreferences(expected) {
            val existing = preferences.gameLibraryOverrides
            val before = existing.firstOrNull { it.sourceId == rows.getString(0) && it.path == rows.getString(1) }
            val rawTitle = rows.getString(2)?.takeIf(String::isNotBlank)
            val rawFavorite = rows.getInt(3) == 1
            val rawPlayed = rows.getLong(4)
            val value = GamePortableState(
                sourceId = rows.getString(0), path = rows.getString(1),
                // Metadata-only edits must preserve authoritative imported user fields.
                // editGame has already copied effective fields to its raw rows before editing.
                title = if (metadata != null) before?.title?.takeIf(String::isNotBlank) ?: rawTitle else rawTitle,
                favorite = if (metadata != null) before?.favorite ?: rawFavorite else rawFavorite,
                lastPlayed = if (metadata != null) maxOf(before?.lastPlayed ?: 0L, rawPlayed) else rawPlayed,
                metadata = metadata ?: before?.metadata,
                systemId = before?.systemId,
            )
            preferences.gameLibraryOverrides = (existing.filterNot {
                it.sourceId == value.sourceId && it.path == value.path
            } + value).takeLast(5000)
            revisionSnapshot().browseConfiguration()
        }
    }

    /** A launch probe is user-initiated and passive. No magic packets are sent. */
    suspend fun needsWakeForLaunch(sourceId: String): Boolean {
        val source = files.gameSources().firstOrNull { it.id == sourceId }
            ?: throw IOException("Source was removed")
        if (!source.network || source.wolAuto || source.wolMac.isBlank()) return false
        // Ensure the existing WireGuard route first, without automatically waking the NAS.
        access.prepare(source.copy(wolAuto = false))
        return !wake.isReachable(source)
    }

    /** Explicit manual wake uses the SAME machine coordinator and notification as Files. */
    suspend fun wakeSource(sourceId: String): Boolean = withContext(Dispatchers.IO) {
        val source = files.gameSources().firstOrNull { it.id == sourceId } ?: return@withContext false
        if (source.wolMac.isBlank()) return@withContext false
        if (wake.isMachineWaking(source)) return@withContext false
        access.prepare(source.copy(wolAuto = false))
        wake.wakeAndWait(source, manual = true)
    }

    /**
     * User-triggered scan, never a cold-start/background network poll. Builds a complete
     * snapshot before deletions. New entries are published in bounded batches; failed or truncated scans never delete cached games.
     * No ROM is copied to cache, and metadata reads are fixed-size seek requests.
     */
    suspend fun scan(
        folderId: String,
        onProgress: (processed: Int, discovered: Int) -> Unit = { _, _ -> },
    ): Int = scan(folderId, null, onProgress)

    /** Scoped scan of an auto-detected folder: preserve all other console entries and artwork. */
    suspend fun scan(
        folderId: String,
        systemId: String?,
        onProgress: (processed: Int, discovered: Int) -> Unit = { _, _ -> },
    ): Int = scanWithIndexed(folderId, systemId, {}, onProgress)

    /** Confirmed new rows may start online work while listing/probing continues.
     * The callback must not block or touch the source. */
    internal suspend fun scanWithIndexed(
        folderId: String,
        systemId: String?,
        onIndexed: (List<String>) -> Unit,
        onProgress: (processed: Int, discovered: Int) -> Unit,
    ): Int = scanLock.withLock {
        activeFolderScans.incrementAndGet()
        try { scanFolderLocked(folderId, systemId, onIndexed, onProgress) }
        finally { activeFolderScans.decrementAndGet() }
    }

    private suspend fun scanFolderLocked(
        folderId: String,
        systemId: String?,
        onIndexed: (List<String>) -> Unit,
        onProgress: (processed: Int, discovered: Int) -> Unit,
    ): Int {
        return withContext(Dispatchers.IO) {
            val folder = folders().firstOrNull { it.id == folderId } ?: return@withContext 0
            if (systemId != null && folder.systemId != "auto" && folder.systemId != systemId) return@withContext 0
            val folderRevision = queryLock.withLock catalog@ { folderFingerprint(folder) }
            val assigned = GameSystems.byId(folder.systemId)
            val previous = existing(folder.id)
            fun scanManualSystems(configuration: QueryConfiguration): Map<String, String> =
                if (assigned != null) emptyMap() else buildMap {
                    for ((key, state) in configuration.overrides) {
                        if (key.first != folder.sourceId) continue
                        state.systemId?.let(GameSystems::byId)?.let { put(key.second, it.id) }
                    }
                }
            val initialConfiguration = queryLock.withLock catalog@ { currentQueryConfiguration() }
            val manualSystems = scanManualSystems(initialConfiguration)
            val systemSnapshot = GameScanSystemSnapshot(initialConfiguration.overrideJson, manualSystems)
            // Only system assignments affect classification/grouping. Metadata-only edits
            // remain allowed. All revalidation is serialized by queryLock.
            fun sameManualSystems(configuration: QueryConfiguration): Boolean =
                assigned != null || systemSnapshot.matches(configuration.overrideJson) {
                    scanManualSystems(configuration)
                }
            val managedLaunches = if (folder.sourceId == com.ambient.tv.data.files.ManagedGameContentSource.ID)
                access.managedGameLaunchPaths(folder.systemId) else null
            fun candidate(entry: FileEntry): Boolean {
                if (entry.directory || (managedLaunches != null && entry.path !in managedLaunches)) return false
                if (systemId != null && previous[entry.id]?.systemId?.let { it != systemId } == true) return false
                return if (assigned == null) entry.game else GameSystems.acceptsFile(assigned, entry.name) ||
                    (GameSystems.extension(entry.name) in GameSystems.archiveExtensions && entry.game)
            }
            val source = files.gameSources().firstOrNull { it.id == folder.sourceId }
                ?: throw IOException("Source was removed")
            // Only explicit scans wake a NAS. All workers reuse its prepared VPN/WOL route.
            access.prepare(source)
            val datVersions = catalogVersions()
            val remote = source.network
            val preferFilename = titleStyle() != "internal"
            // Archive header CRCs remain usable; do not inflate an entire remote 7z
            // just to synthesize a missing CRC. Local scans retain checksum verification.
            val archiveChecksumSystems = if (remote) emptySet()
                else datVersions.keys.filter(GameNameDatabases::usesChecksums).toSet()
            val discovered = java.util.concurrent.atomic.AtomicInteger()
            val processed = java.util.concurrent.atomic.AtomicInteger()
            val scanContext = kotlinx.coroutines.currentCoroutineContext()
            val previewGeneration = System.nanoTime()
            val published = hashSetOf<String>()
            var pendingPreviewChange = false
            var lastPreviewPulse = 0L
            fun flushPreview(force: Boolean = false) = queryLock.withLock catalog@ {
                val now = System.nanoTime()
                if (pendingPreviewChange && (force || lastPreviewPulse == 0L ||
                        now - lastPreviewPulse >= 250_000_000L)) {
                    pendingPreviewChange = false
                    lastPreviewPulse = now
                    changed()
                }
            }
            // Keep local sidecar priority. The root listing establishes whether local
            // metadata/media exists before any online image is queued.
            val earlyArtworkAllowed = java.util.concurrent.atomic.AtomicBoolean(false)
            // New files may be published before the complete snapshot. Existing files are
            // never removed or overwritten until successful validation of the whole scan.
            fun publishAdditions(batch: List<IndexedGame>) = queryLock.withLock catalog@ {
                scanContext.ensureActive()
                val configuration = ensureQueryIndex()
                if (configuration.folders[folder.id] != folder || folderFingerprint(folder) != folderRevision ||
                    !sameManualSystems(configuration) || files.gameSources().none { it.sameAccessIdentity(source) && it.id == source.id })
                    throw kotlinx.coroutines.CancellationException("Game folder changed")
                val writable = db.writableDatabase
                val ids = ArrayList<String>(batch.size)
                writable.beginTransaction()
                try {
                    for (game in batch) {
                        scanContext.ensureActive()
                        val e = game.entry
                        if (e.id in previous) continue
                        if (published.add(e.id)) {
                            if (writable.insertWithOnConflict("game_entries", null,
                                    indexedValues(folder.id, game, previewGeneration),
                                    SQLiteDatabase.CONFLICT_IGNORE) != -1L) ids += e.id
                        } else if (game.probeVersion > 0) {
                            val values = indexedValues(folder.id, game, previewGeneration).apply {
                                remove("favorite"); remove("last_played"); remove("manual_title")
                            }
                            if (writable.update("game_entries", values,
                                    "folder_id=? AND file_id=? AND seen=? AND probe_version=0",
                                    arrayOf(folder.id, e.id, previewGeneration.toString())) > 0) ids += e.id
                        }
                    }
                    if (ids.isNotEmpty()) refreshQueryFiles(ids, configuration, updateVerifiedMetadata = true,
                        resolveCatalogNames = true)
                    // The configuration used for row hydration must still own the write.
                    // Even fixed-system scans can retire during a large SQLite batch.
                    if (withCurrentCatalogPreferences(configuration.revision) {
                            scanContext.ensureActive()
                            writable.setTransactionSuccessful()
                            true
                        } != true) throw kotlinx.coroutines.CancellationException("Game folder changed")
                } finally { writable.endTransaction() }
                if (ids.isNotEmpty()) {
                    pendingPreviewChange = true
                    flushPreview()
                    if (earlyArtworkAllowed.get()) {
                        val committed = ids.toHashSet()
                        val confirmed = batch.filter { it.probeVersion > 0 && it.entry.id in committed }
                            .map { it.entry.id }
                        if (confirmed.isNotEmpty()) onIndexed(confirmed)
                    }
                }
            }
            // Disc grouping and ISO signatures need the complete verified snapshot.
            // Cartridge files with a compatible extension are safe to publish from listings.
            fun earlySystem(entry: FileEntry): com.ambient.tv.games.GameSystem? {
                val ext = GameSystems.extension(entry.name)
                val target = assigned ?: manualSystems[entry.path]?.let(GameSystems::byId)
                if (GameSystems.requiresHeaderProbe(entry.name) || GameDiscGrouping.isNumberedEngineCompanion(entry.name)) return null
                if (ext in GameSystems.archiveExtensions) {
                    val inner = entry.name.substringBeforeLast('.')
                    if (GameSystems.requiresHeaderProbe(inner)) return null
                    return target?.takeIf { !GameDiscGrouping.groupsDiscTitles(it) &&
                        GameSystems.extension(inner) != "m3u" &&
                        GameSystems.acceptsFile(it, inner) }
                }
                val detected = GameSystems.forAssignedFile(entry.name, target?.id ?: "auto",
                    GameSystems.forSourceFile(entry.name, entry.path))
                return detected?.takeUnless { ext == "m3u" || GameDiscGrouping.groupsDiscTitles(it) }
            }

            // Header workers start with the first listed entries, so listing and probing
            // overlap. The queue never blocks the lister: its listing connection is released
            // as soon as the directory walk ends, not after the slowest worker. The existing
            // 200k discovery limit bounds the queue; no per-entry coroutine or file handle.
            val results = try { withNfsScanCancellation(source.kind == "nfs") { nfsOwner ->
                val queue = kotlinx.coroutines.channels.Channel<FileEntry>(kotlinx.coroutines.channels.Channel.UNLIMITED)
                val lister = launch(Dispatchers.IO) {
                    try {
                        access.gameScanSession(source, nfsOwner).use { session ->
                            val pending = ArrayDeque<Pair<String, Int>>()
                            val visited = hashSetOf<String>()
                            val listingIdentities = GameScanIdentity<FileEntry>({ it.id }, { it.path })
                            pending.add(folder.path to 0)
                            val previews = ArrayList<IndexedGame>(128)
                            while (pending.isNotEmpty()) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                val (path, depth) = pending.removeFirst()
                                if (!visited.add(path)) continue
                                require(visited.size <= 50000 && depth <= 40) {
                                    "Game folder scan limit reached"
                                }
                                var limit = 20_000
                                fun listingCandidate(entry: FileEntry): Boolean = candidate(entry) ||
                                    (depth == 0 && !entry.directory && entry.name.equals("gamelist.xml", true))
                                var listing = session.list(path, limit, ::listingCandidate)
                                while (listing.more && limit < 200_000) {
                                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                    limit = (limit * 2).coerceAtMost(200_000)
                                    listing = session.list(path, limit, ::listingCandidate)
                                }
                                if (listing.more) throw IOException(
                                    "Directory exceeds 200000 entries; the existing catalog was not changed"
                                )
                                if (depth == 0) earlyArtworkAllowed.set(listing.entries.none { entry ->
                                    if (entry.directory) entry.name.lowercase(java.util.Locale.ROOT) in
                                        setOf("images", "covers", "screenshots", "media", "downloaded_media")
                                    else entry.name.equals("gamelist.xml", true)
                                })
                                for (entry in listing.entries) {
                                    if (entry.directory) {
                                        if (folder.recursive) pending.add(entry.path to depth + 1)
                                        continue
                                    }
                                    if (!candidate(entry)) continue
                                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                    if (entry.sourceId != source.id) throw IOException("Game listing returned a different source")
                                    if (!listingIdentities.add(entry)) continue
                                    val known = discovered.incrementAndGet()
                                    require(known <= 200000) { "Game library item limit reached" }
                                    queue.trySend(entry).getOrThrow()
                                    if (entry.id !in previous) earlySystem(entry)?.let { target ->
                                        previews += IndexedGame(entry, target.id, null, false, 0L,
                                            null, null, 0, -1L, null, null)
                                    }
                                    if (previews.size >= 128) {
                                        publishAdditions(previews)
                                        previews.clear()
                                    }
                                }
                                if (previews.isNotEmpty()) {
                                    publishAdditions(previews)
                                    previews.clear()
                                }
                                onProgress(processed.get(), discovered.get())
                            }
                        }
                        flushPreview(force = true)
                    } finally {
                        queue.close()
                    }
                }
                val workerCount = if (source.kind == "local") 2 else 3
                val workers = (0 until workerCount).map {
                    async(Dispatchers.IO) {
                        val indexed = ArrayList<IndexedGame>()
                        val ready = ArrayList<IndexedGame>(64)
                        var lastPublish = System.nanoTime()
                        val descriptors = mutableMapOf<String, Set<String>>()
                        var lease: GameScanFileSession? = null
                        fun reader(): GameScanFileSession =
                            lease ?: access.gameScanSession(source, nfsOwner).also { lease = it }
                        try {
                            for (entry in queue) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                // Blocking ROM reads and checksum loops must receive thread interruption
                                // when the user cancels this scan, not only between ROM files.
                                kotlinx.coroutines.runInterruptible {
                                    // Cached ROMs need no file open and no extra login; create
                                    // the worker's session only on the first actual metadata read.
                                    val ext = GameSystems.extension(entry.name)
                                    val targetId = manualSystems[entry.path] ?: folder.systemId
                                    val doomPlaylist = ext == "m3u" && GameSystems.forAssignedFile(
                                        entry.name, targetId, GameSystems.forSourceFile(entry.name, entry.path)
                                    )?.id == "doom"
                                    if (doomPlaylist) {
                                        // Only validate descriptor syntax here. Opening each WAD for a
                                        // full launch check would turn a NAS scan into a mod download.
                                        try {
                                            reader().open(entry.path).use { com.ambient.tv.games.readDoomPlaylistReferences(it) }
                                        } catch (_: com.ambient.tv.games.DoomPlaylistFormatException) {
                                            return@runInterruptible
                                        }
                                    } else if (ext in setOf("cue", "gdi", "m3u")) {
                                        val refs = runCatching {
                                            val text = reader().readText(entry.path, 256 * 1024)
                                            GameDiscGrouping.referenced(entry.path, text)
                                        }.getOrElse { error ->
                                            if (error is InterruptedException || error is kotlinx.coroutines.CancellationException ||
                                                error is java.io.InterruptedIOException || error is java.nio.channels.ClosedByInterruptException ||
                                                error is Error) throw error
                                            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                                            emptySet()
                                        }
                                        recordGameScanDescriptor(descriptors, entry.path, refs)
                                    }
                                    val last = previous[entry.id]
                                    val unchanged = last != null && last.size == entry.size &&
                                        last.modified == entry.modified && entry.modified != 0L
                                    // An arcade set or DOS installation is the archive itself: its identity
                                    // is the file name, so nothing inside needs to be opened.
                                    val archiveContent = GameSystems.archiveContentSystem(entry.name, entry.path,
                                        targetId.takeUnless { it == "auto" })
                                    val needsArchiveChecksum = archiveContent == null && !remote &&
                                        needsArchiveDatChecksum(entry.name, last, last?.let { datVersions[it.systemId] } ?: 0L)
                                    val cachedProbe = unchanged &&
                                        (last.probeVersion == probeVersion(last.systemId, entry.name) ||
                                            preferFilename && last.probeVersion == deferredProbeVersion(last.systemId)) &&
                                        (targetId == "auto" || targetId == last.systemId) && !needsArchiveChecksum &&
                                        (ext != "m3u" || GameSystems.forAssignedFile(entry.name, targetId,
                                            GameSystems.forSourceFile(entry.name, entry.path))?.id == last.systemId)
                                    val archive = if (archiveContent != null) {
                                        GameArchives.archiveContentMetadata(entry.name, entry.path,
                                            targetId.takeUnless { it == "auto" })
                                    } else if (ext in GameSystems.archiveExtensions && !cachedProbe) {
                                        if (ext == "rar") {
                                            // RAR title inference is filename-only. Don't open 1,000
                                            // remote archives for metadata we cannot read in-place.
                                            val nested = entry.name.substringBeforeLast('.')
                                            GameArchives.Metadata(nested, GameSystems.forSourceFile(nested, entry.path))
                                        } else {
                                            val probed = runCatching {
                                                reader().open(entry.path).use {
                                                    GameArchives.probe(entry.name, it, targetId.takeUnless { id -> id == "auto" },
                                                         checksumSystems = archiveChecksumSystems, originalPath = entry.path)
                                                }
                                            }
                                            // Network/decoder errors must NOT silently delete a
                                            // previously indexed title and commit a truncated DB.
                                            probed.getOrElse { problem ->
                                                if (problem is InterruptedException || problem is kotlinx.coroutines.CancellationException) throw problem
                                                throw IOException(
                                                    "Archive metadata read failed: ${entry.name}",
                                                    problem,
                                                )
                                            }
                                        }
                                    } else null
                                    val system = when {
                                        cachedProbe -> GameSystems.byId(last.systemId)
                                        ext in GameSystems.archiveExtensions -> archive?.innerName?.let { inner ->
                                            val detected = archive.system ?: GameSystems.forSourceFile(inner, entry.path)
                                            GameSystems.forAssignedFile(inner, targetId, detected,
                                                archive.systemFromHeader)
                                        }
                                        else -> classify(entry, ::reader, targetId)
                                    }
                                    if (system != null && (systemId == null || system.id == systemId)) {
                                        val deferred = if (cachedProbe)
                                            last.probeVersion == deferredProbeVersion(system.id)
                                        else preferFilename && ext !in GameSystems.archiveExtensions &&
                                            !(unchanged && last.systemId == system.id &&
                                                (last.internalTitle != null || last.archiveCrc != null)) &&
                                            hasDescriptiveGameFilename(system.id, entry.name)
                                        val internal = managedLaunches?.get(entry.path) ?: if (cachedProbe) last.internalTitle
                                            else archive?.internalTitle ?: if (deferred || ext in GameSystems.archiveExtensions)
                                                null else extractTitle(entry, ::reader, system.id)
                                        val version = datVersions[system.id] ?: 0L
                                        val checksums = when {
                                            deferred -> GameRomChecksums.Result(
                                                last?.archiveCrc?.takeIf { unchanged && last.systemId == system.id },
                                                last?.datCrc?.takeIf { unchanged && last.systemId == system.id })
                                            cachedProbe && reuseScanChecksums(last, version) ->
                                                GameRomChecksums.Result(last.archiveCrc, last.datCrc)
                                            archive != null -> GameRomChecksums.Result(archive.crc32, archive.datCrc32)
                                            version > 0L && GameNameDatabases.usesChecksums(system.id) -> datChecksums(::reader, entry, system.id, remote)
                                            else -> GameRomChecksums.Result(null)
                                        }
                                        val verified = when {
                                            !GameNameDatabases.usesChecksums(system.id) -> last?.verifiedTitle?.takeIf { unchanged }
                                            version == 0L -> null
                                            cachedProbe && last.datVersion == version &&
                                                checksums.crc32 == last.archiveCrc && checksums.datCrc32 == last.datCrc -> last.verifiedTitle
                                            else -> checksums.crc32?.let { datNameFromCrc(system.id, it) }
                                                ?: checksums.datCrc32?.let { datNameFromCrc(system.id, it) }
                                        }
                                        val resolved = IndexedGame(entry, system.id, internal,
                                            last?.favorite ?: false, last?.lastPlayed ?: 0L,
                                            last?.customTitle, verified, if (deferred) deferredProbeVersion(system.id) else probeVersion(system.id, entry.name), version,
                                            checksums.crc32, checksums.datCrc32)
                                        indexed += resolved
                                        if (entry.id !in previous && ext != "m3u" &&
                                            !GameDiscGrouping.groupsDiscTitles(system) &&
                                            !GameDiscGrouping.isNumberedEngineCompanion(entry.name)) ready += resolved
                                    }
                                }
                                if (ready.isNotEmpty() && (ready.size >= 64 ||
                                        System.nanoTime() - lastPublish >= 500_000_000L)) {
                                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                    publishAdditions(ready)
                                    ready.clear()
                                    lastPublish = System.nanoTime()
                                }
                                val count = processed.incrementAndGet()
                                if (count % 16 == 0 || count == discovered.get())
                                    onProgress(count, discovered.get())
                            }
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            if (ready.isNotEmpty()) publishAdditions(ready)
                        } finally {
                            lease?.close()
                        }
                        indexed to descriptors
                    }
                }
                lister.join()
                workers.awaitAll()
            } } finally { flushPreview(force = true) }

            val identities = GameScanIdentity<IndexedGame>({ it.entry.id }, { it.entry.path })
            val references = HashMap<String, Set<String>>()
            for ((games, descriptors) in results) {
                for (game in games) {
                    scanContext.ensureActive()
                    identities.add(game)
                }
                for ((path, children) in descriptors) {
                    scanContext.ensureActive()
                    recordGameScanDescriptor(references, path, children)
                }
            }
            val selected = identities.values()
            val systems = HashMap<String, String>(selected.size)
            val engines = HashMap<String, String>()
            val mods = HashSet<String>()
            for (game in selected) {
                scanContext.ensureActive()
                val path = game.entry.path
                systems[path] = game.systemId
                val ext = GameSystems.extension(game.entry.name)
                if (game.systemId in GameDiscGrouping.groupedEngineSystems &&
                    (ext == "pak" || ext == "pk3" || ext == "pk4" || game.systemId == "wolf3d")) engines[path] = game.systemId
                if (game.systemId == "doom" && ext == "m3u") mods += path
            }
            val visible = GameDiscGrouping.visiblePaths(
                systems.keys, references, engines, modPlaylists = mods,
                systems = systems, protectedPaths = manualSystems.keys,
                checkActive = { scanContext.ensureActive() })
            selected.removeAll {
                scanContext.ensureActive()
                it.entry.path !in visible
            }
            scanContext.ensureActive()
            val discardedPaths = mutableListOf<String>()
            val changedSystems = hashSetOf<Pair<String, String>>()
            var abandoned = emptySet<String>()
            var removedChoices = emptySet<Pair<String, String>>()
            val accepted = queryLock.withLock catalog@ {
                val configuration = ensureQueryIndex()
                // Scanning can outlive removal, source edits or a backup restore. Its old
                // snapshot must never recreate the removed folder's rows or metadata.
                if (configuration.folders[folder.id] != folder || folderFingerprint(folder) != folderRevision ||
                    !sameManualSystems(configuration) || files.gameSources().none { it.sameAccessIdentity(source) && it.id == source.id }) return@catalog false
                val writable = db.writableDatabase
                writable.beginTransaction()
                try {
                    val folderWhere = if (systemId == null) "folder_id=?" else "folder_id=? AND system_id=?"
                    val folderArgs = if (systemId == null) arrayOf(folder.id) else arrayOf(folder.id, systemId)
                    val affected = writable.rawQuery("SELECT file_id FROM game_entries WHERE $folderWhere",
                        folderArgs).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(0)) } } +
                        selected.map { it.entry.id }
                    val generation = System.nanoTime()
                    for (game in selected) {
                        scanContext.ensureActive()
                        val e = game.entry
                        val last = previous[e.id]
                        if (last != null && last.systemId != game.systemId)
                            changedSystems += e.sourceId to e.path
                        if (last != null && (last.size != e.size || last.modified != e.modified || last.systemId != game.systemId)) {
                            writable.rawQuery("SELECT path FROM game_artwork WHERE file_id=? AND pinned=0", arrayOf(e.id)).use { rows ->
                                while (rows.moveToNext()) discardedPaths += rows.getString(0)
                            }
                            writable.delete("game_artwork", "file_id=? AND pinned=0", arrayOf(e.id))
                            writable.delete("game_metadata", "file_id=?", arrayOf(e.id))
                            writable.delete("game_metadata_checks", "file_id=?", arrayOf(e.id))
                            writable.delete("game_metadata_guards", "file_id=?", arrayOf(e.id))
                        }
                        val values = indexedValues(folder.id, game, generation)
                        // A user may rename or favourite an already visible tile mid-scan.
                        val update = android.content.ContentValues(values).apply {
                            remove("favorite"); remove("last_played"); remove("manual_title")
                        }
                        if (writable.update("game_entries", update, "folder_id=? AND file_id=?",
                                arrayOf(folder.id, e.id)) == 0)
                            writable.insertOrThrow("game_entries", null, values)
                        configuration.overrides[e.sourceId to e.path]?.metadata?.let { portable ->
                            if (GameMetadataStorage.read(writable, e.id) == null) {
                                val restored = if ((e.sourceId to e.path) in changedSystems)
                                    portable.withoutSystemIdentity() else portable
                                GameMetadataStorage.write(writable, e.id, restored)
                            }
                        }
                    }
                    removedChoices = existingChoices(writable, "$folderWhere AND seen!=?",
                        folderArgs + generation.toString(), configuration)
                    writable.delete("game_entries", "$folderWhere AND seen!=?",
                        folderArgs + generation.toString())
                    refreshQueryFiles(affected, configuration, updateVerifiedMetadata = true, resolveCatalogNames = true)
                    abandoned = pruneOrphanedMetadata(writable)
                    // The configuration used for row hydration must still own the write.
                    // Even fixed-system scans can retire during a large SQLite batch.
                    if (withCurrentCatalogPreferences(configuration.revision) {
                            scanContext.ensureActive()
                            writable.setTransactionSuccessful()
                            true
                        } != true) throw kotlinx.coroutines.CancellationException("Game folder changed")
                } finally {
                    writable.endTransaction()
                }
                abandoned.forEach(artworkFiles::remove)
                discardedPaths.forEach(artworkFiles::removePath)
                val cleanupRevision = withCurrentCatalogPreferences(configuration.revision) {
                    if (changedSystems.isNotEmpty()) {
                        preferences.gameLibraryOverrides = preferences.gameLibraryOverrides.map { choice ->
                            if ((choice.sourceId to choice.path) in changedSystems)
                                choice.copy(metadata = choice.metadata?.withoutSystemIdentity())
                            else choice
                        }
                    }
                    revisionSnapshot().browseConfiguration()
                }
                if (cleanupRevision != null && purgePortableChoices(removedChoices, cleanupRevision)) {
                    queryConfiguration = null
                    ensureQueryIndex()
                }
                true
            }
            if (!accepted) return@withContext 0
            onProgress(processed.get(), discovered.get())
            changed()
            selected.size
        }
    }

    /** Preserve deliberately edited text, not the old system's scraper identity. */
    private fun GameMetadata.withoutSystemIdentity(): GameMetadata = GameMetadata(
        title = title.takeIf { "title" in lockedFields }.orEmpty(),
        summary = summary.takeIf { "summary" in lockedFields }.orEmpty(),
        year = year.takeIf { "year" in lockedFields },
        genres = genres.takeIf { "genres" in lockedFields }.orEmpty(),
        developer = developer.takeIf { "developer" in lockedFields }.orEmpty(),
        publisher = publisher.takeIf { "publisher" in lockedFields }.orEmpty(),
        players = players.takeIf { "players" in lockedFields }.orEmpty(),
        region = region.takeIf { "region" in lockedFields }.orEmpty(),
        lockedFields = lockedFields - setOf("cover", "backdrop", "title_screen"),
    )

    private fun indexedValues(folderId: String, game: IndexedGame, generation: Long): android.content.ContentValues {
        val e = game.entry
        return android.content.ContentValues().apply {
                            put("folder_id", folderId); put("file_id", e.id); put("source_id", e.sourceId)
                            put("path", e.path); put("filename", e.name); put("system_id", game.systemId)
                            put("internal_title", game.internalTitle); put("file_size", e.size)
                            put("modified", e.modified); put("favorite", if (game.favorite) 1 else 0)
                            put("last_played", game.lastPlayed); put("seen", generation)
                            put("manual_title", game.customTitle); put("verified_title", game.verifiedTitle)
                            put("probe_version", game.probeVersion); put("dat_version", game.datVersion)
                            put("archive_crc", game.archiveCrc)
                            put("dat_crc", game.datCrc)
                            put("dat_checked", if (game.datVersion > 0L &&
                                (game.probeVersion != deferredProbeVersion(game.systemId) ||
                                    game.archiveCrc != null || !GameNameDatabases.usesChecksums(game.systemId))) 1 else 0)
                        }
    }

    private data class IndexedGame(val entry: FileEntry, val systemId: String,
        val internalTitle: String?, val favorite: Boolean, val lastPlayed: Long,
        val customTitle: String?, val verifiedTitle: String?,
        val probeVersion: Int, val datVersion: Long, val archiveCrc: String?, val datCrc: String?)

    private fun existing(folderId: String): Map<String, LibraryGame> = queryLock.withLock catalog@ {
        val configuration = currentQueryConfiguration()
        buildMap {
            forEachIndexedGame(configuration, "folder_id=?", arrayOf(folderId), deduplicate = false, includeIncompatible = true) {
                put(it.fileId, it)
            }
        }
    }

    private fun classify(entry: FileEntry, session: () -> GameScanFileSession, systemId: String): com.ambient.tv.games.GameSystem? {
        val head = if (GameSystems.requiresHeaderProbe(entry.name)) {
            runCatching { session().open(entry.path).use { media ->
                GameSystems.readClassificationHeader(media::read)
            } }.getOrElse { error ->
                if (error is InterruptedException || error is kotlinx.coroutines.CancellationException) throw error
                null
            }
        } else null
        return GameSystems.forAssignedFile(entry.name, systemId,
            GameSystems.forSourceFile(entry.name, entry.path, head),
            systemFromHeader = GameSystems.forDiscHeader(entry.name, head) != null)
    }

    private companion object {
        const val PROBE_VERSION = 3
    }

    // Engine DATs now use bounded file CRCs; invalidate only the relevant old probes.
    // Other existing systems retain their cache; no global library reprobe.
    private fun probeVersion(systemId: String, filename: String = ""): Int = (when (systemId) {
        "doom" -> PROBE_VERSION + 3 // playlist support and removal of unsupported standalone IPK3
        "quake", "quake2" -> PROBE_VERSION + 2
        "nds", "n3ds", "psp", "wii", "dreamcast", "jaguar", "3do" -> PROBE_VERSION + 1
        else -> PROBE_VERSION
    }) + if (GameSystems.extension(filename) == "gz") 1000 else 0

    private fun deferredProbeVersion(systemId: String): Int = 100 + probeVersion(systemId)

    /**
     * Explicit enrichment may resolve a filename miss. No wake or route preparation here:
     * background artwork work must never wake a sleeping NAS. Failed transport stays retryable.
     * Serialise with folder scans and publish only against the captured file/folder identity.
     */
    internal suspend fun probeDeferredMetadata(game: LibraryGame): Boolean = scanLock.withLock {
        withContext(Dispatchers.IO) {
            val ticket = metadataTicket(game.fileId) ?: return@withContext false
            val current = this@GameLibraryRepository.game(game.fileId) ?: return@withContext false
            if (current.sourceId != game.sourceId || current.path != game.path ||
                current.systemId != game.systemId || current.size != game.size ||
                current.modified != game.modified || current.verifiedTitle != null) return@withContext false
            val deferred = deferredProbeVersion(current.systemId)
            val pending = queryLock.withLock catalog@ {
                db.readableDatabase.rawQuery("SELECT 1 FROM game_entries WHERE folder_id=? AND file_id=? AND probe_version=?",
                    arrayOf(current.folderId, current.fileId, deferred.toString())).use { it.moveToFirst() }
            }
            if (!pending) return@withContext false
            val source = files.gameSources().firstOrNull { it.id == current.sourceId } ?: return@withContext false
            val version = catalogVersions()[current.systemId] ?: 0L
            val hash = version > 0L && GameNameDatabases.usesChecksums(current.systemId) &&
                GameRomChecksums.canHashDuringScan(current.filename, current.size, source.kind != "local")
            val titleRead = current.systemId in setOf("gb", "gba", "nds", "snes", "megadrive", "n64",
                "gamecube", "wii", "psp") && GameSystems.extension(current.filename) !in
                setOf("cue", "m3u", "gdi", "chd", "wbfs", "rvz", "ciso")
            val result = try {
                withNfsScanCancellation(source.kind == "nfs") { nfsOwner -> kotlinx.coroutines.runInterruptible {
                    if ((!titleRead && !hash) || current.size <= 0L) null to GameRomChecksums.Result(null)
                    else gameCatalogIo {
                        access.gameScanSession(source, nfsOwner).use { session ->
                            session.open(current.path).use { media ->
                                val title = if (titleRead) readRomProbeTitle(
                                    media, current.size, current.systemId, current.filename,
                                ) else null
                                val crc = if (hash) GameRomChecksums.read(current.systemId, current.size, media)
                                    else GameRomChecksums.Result(null)
                                title to crc
                            }
                        }
                    }
                } }
            } catch (error: IOException) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                timber.log.Timber.w(error, "Deferred ROM identification unavailable")
                return@withContext false
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            queryLock.withLock catalog@ {
                val configuration = ensureQueryIndex()
                if (!accepts(ticket) || files.gameSources().none { it.id == source.id && it.sameAccessIdentity(source) })
                    return@catalog false
                val (title, checksums) = result
                val verified = checksums.crc32?.let { datNameFromCrc(current.systemId, it) }
                    ?: checksums.datCrc32?.let { datNameFromCrc(current.systemId, it) }
                val writable = db.writableDatabase
                writable.beginTransaction()
                val updated: Boolean
                try {
                    val values = android.content.ContentValues().apply {
                        put("probe_version", probeVersion(current.systemId))
                        put("internal_title", title)
                        if (checksums.crc32 != null) {
                            put("archive_crc", checksums.crc32)
                            put("dat_crc", checksums.datCrc32)
                        }
                        if (verified != null) put("verified_title", verified)
                        put("dat_version", version)
                        put("dat_checked", if (version > 0L &&
                            (hash || !GameNameDatabases.usesChecksums(current.systemId))) 1 else 0)
                    }
                    updated = writable.update("game_entries", values,
                        "file_id=? AND system_id=? AND file_size=? AND modified=? AND probe_version=?",
                        arrayOf(current.fileId, current.systemId, current.size.toString(), current.modified.toString(),
                            deferred.toString())) > 0
                    if (updated) refreshQueryFiles(listOf(current.fileId), configuration, updateVerifiedMetadata = true)
                    writable.setTransactionSuccessful()
                } finally { writable.endTransaction() }
                if (updated) metadataChanged()
                updated && (title != null || checksums.crc32 != null)
            }
        }
    }

    private fun extractTitle(entry: FileEntry, session: () -> GameScanFileSession, system: String): String? {
        if (entry.size <= 0 || system !in setOf("gb", "gba", "nds", "snes", "megadrive",
                "n64", "gamecube", "wii", "psp")) return null
        val ext = GameSystems.extension(entry.name)
        if (ext in GameSystems.archiveExtensions || ext in setOf("cue", "m3u", "gdi", "chd",
                "wbfs", "rvz", "ciso") || (ext in setOf("cso", "zso") && system != "psp")) return null
        return try {
            gameCatalogIo {
                session().open(entry.path).use { media ->
                    readRomProbeTitle(media, entry.size, system, entry.name)
                }
            }
        } catch (error: Exception) {
            if (error is InterruptedException || error is kotlinx.coroutines.CancellationException) throw error
            // Internal labels are optional during an automatic scan; explicit identification
            // uses the same reader but refuses to cache a negative result on transport failure.
            null
        }
    }

}

/** A folder scan is running; library edits that would race its snapshot are refused. */
class GameLibraryScanRunningException : java.io.IOException("Game library scan is running")

/** libretro database values for one ROM (any field may be missing). */
data class GameDatFacts(
    val genre: String?, val developer: String?, val publisher: String?, val franchise: String?,
    val users: Int?, val year: Int?,
)

package com.ambient.tv.games.library

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import com.ambient.tv.companion.CompanionConnectionStore
import com.ambient.tv.connectivity.HostConnectivity
import com.ambient.tv.data.dlna.DlnaStore
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.files.WakeOnLan
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.vpn.WireGuardRouteController
import com.ambient.tv.wol.WakeMachines
import com.ambient.tv.ui.games.GameLibraryViewModel
import com.ambient.tv.ui.games.GameDetailViewModel
import com.ambient.tv.ui.games.gameOperationError
import com.ambient.tv.R
import com.ambient.tv.games.metadata.GameArtworkFailure
import com.ambient.tv.games.metadata.GameArtworkPriority
import com.ambient.tv.games.metadata.GameArtworkKind
import com.ambient.tv.games.metadata.GameArtworkFiles
import com.ambient.tv.games.metadata.GameArtworkValidationException
import com.ambient.tv.games.metadata.GameMetadata
import com.ambient.tv.games.metadata.GameMetadataBatchException
import com.ambient.tv.games.metadata.GameMetadataFailure
import com.ambient.tv.games.metadata.GameMetadataProviderException
import com.ambient.tv.games.metadata.GameMetadataProviders
import com.ambient.tv.games.metadata.GameMetadataRepository
import com.ambient.tv.games.metadata.GameMetadataSettings
import com.ambient.tv.games.metadata.GameMetadataLocalImporter
import com.ambient.tv.games.metadata.gameMetadataFingerprint
import com.ambient.tv.games.metadata.gameMetadataDigest
import com.ambient.tv.games.metadata.gameMetadataLookupFingerprint
import com.ambient.tv.games.metadata.gameMetadataQuery
import java.io.File
import java.util.Base64
import kotlinx.serialization.json.Json
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GameLibraryRepositoryQueryTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("game-query-test", Context.MODE_PRIVATE)
    private lateinit var preferences: AppPreferences
    private lateinit var files: FileStore
    private lateinit var access: FileAccess
    private lateinit var wake: WakeOnLan
    private val root = GameLibraryFolder(id = "root", sourceId = "nas", path = "Games", systemId = "auto")
    private val child = GameLibraryFolder(id = "snes", sourceId = "nas", path = "Games/SNES", systemId = "snes")

    @Before fun prepareLegacyDatabaseAndConfiguredSources() {
        context.deleteDatabase("game_library.db")
        prefs.edit().clear().commit()
        preferences = AppPreferences(prefs)
        // These cases count catalogue and cover requests; screenshots are on by default since #724.
        preferences.gameMetadataOptions = com.ambient.tv.games.metadata.GameMetadataOptions(downloadBackdrops = false)
        val tokens = TokenStore(prefs, preferences)
        files = FileStore(preferences, tokens, prefs)
        preferences.fileSources = listOf(FileSource(id = "nas", name = "ROMs", kind = "smb",
            host = "192.0.2.5", share = "ROMs"))
        preferences.gameLibraryFolders = listOf(root, child)
        val dlna = DlnaStore(prefs)
        val hosts = HostConnectivity(preferences, dlna, WakeMachines(preferences, dlna))
        wake = WakeOnLan(directSend = { _, _, _ -> error("A local catalog query must never wake the NAS") })
        access = FileAccess(context, files, hosts, wake,
            WireGuardRouteController(context, preferences, tokens, CompanionConnectionStore(context)))
        context.getDatabasePath("game_library.db").parentFile!!.mkdirs()
        raw().use { db ->
            db.execSQL("""CREATE TABLE game_entries (
                folder_id TEXT NOT NULL,file_id TEXT NOT NULL,source_id TEXT NOT NULL,path TEXT NOT NULL,
                filename TEXT NOT NULL,system_id TEXT NOT NULL,internal_title TEXT,file_size INTEGER NOT NULL,
                modified INTEGER NOT NULL,favorite INTEGER NOT NULL DEFAULT 0,last_played INTEGER NOT NULL DEFAULT 0,
                seen INTEGER NOT NULL DEFAULT 0,manual_title TEXT,verified_title TEXT,
                dat_checked INTEGER NOT NULL DEFAULT 0,probe_version INTEGER NOT NULL DEFAULT 0,
                dat_version INTEGER NOT NULL DEFAULT -1,archive_crc TEXT,PRIMARY KEY(folder_id,file_id))""")
            db.execSQL("CREATE INDEX game_entries_system ON game_entries(system_id)")
            db.execSQL("CREATE INDEX game_entries_source ON game_entries(source_id)")
            db.execSQL("CREATE TABLE game_dat_entries(system_id TEXT NOT NULL,crc32 TEXT NOT NULL,title TEXT NOT NULL,PRIMARY KEY(system_id,crc32))")
            db.execSQL("CREATE TABLE game_dat_versions(system_id TEXT NOT NULL PRIMARY KEY,revision INTEGER NOT NULL)")
            db.execSQL("INSERT INTO game_dat_entries VALUES('snes','12345678','Verified DAT name')")
            db.execSQL("INSERT INTO game_dat_versions VALUES('snes',7)")
            db.version = 4
        }
    }

    private fun raw(): SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("game_library.db"), null)
    private fun repository() = GameLibraryRepository(context, prefs, files, preferences, access, wake)
    private fun metadataRepository(library: GameLibraryRepository,
                                   interceptor: okhttp3.Interceptor? = null,
                                   backdrops: Boolean? = null): GameMetadataRepository {
        val settings = GameMetadataSettings(preferences, TokenStore(prefs, preferences))
        // Request-counting tests pin this: backdrops are on by default and add a Named_Snaps request per game.
        if (backdrops != null) settings.update(settings.options().copy(downloadBackdrops = backdrops))
        val providers = GameMetadataProviders(settings,
            Json { ignoreUnknownKeys = true }, okhttp3.ConnectionPool(), okhttp3.Dispatcher(), context)
        if (interceptor != null) {
            val field = providers.javaClass.getDeclaredField("client").apply { isAccessible = true }
            field.set(providers, (field.get(providers) as okhttp3.OkHttpClient).newBuilder()
                .addInterceptor(interceptor).build())
        }
        return GameMetadataRepository(context, library, providers,
            settings, GameMetadataLocalImporter(library, files, access), prefs)
    }
    private fun seed(
        id: String, folder: String = "snes", system: String = "snes", filename: String = "$id.sfc",
        title: String = id, favorite: Boolean = false, played: Long = 0, source: String = "nas",
        manual: String? = null, verified: String? = null,
    ) = raw().use { db ->
        db.execSQL("""INSERT INTO game_entries(folder_id,file_id,source_id,path,filename,system_id,
            internal_title,file_size,modified,favorite,last_played,manual_title,verified_title,probe_version,
            dat_version,archive_crc,dat_checked) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            arrayOf<Any?>(folder, id, source, "Games/SNES/$filename", filename, system, title, 100, 123,
                if (favorite) 1 else 0, played, manual, verified, 2, 7, "12345678", 1))
    }

    @Test fun managedVirtualSourceContributesToProjectionOnlyWhenConfigured() = runBlocking {
        seed("one")
        val library = repository()
        suspend fun assertSignature(expectedSources: List<String>) {
            val snapshot = library.browseSnapshot(GameLibraryQuery())
            val revision = snapshot.revision
            val expected = gameQueryDigest(listOf(GameLibraryQueryIndex.POLICY_VERSION.toString(),
                revision.folders, revision.overrides, revision.sourceScopes) + expectedSources.sorted())
            raw().use { assertEquals(expected, GameLibraryQueryIndex.signature(it)) }
        }
        assertSignature(listOf("nas"))
        val managed = library.ensureContentFolder("doom")
        assertSignature(listOf("nas", managed.sourceId))
        preferences.gameLibraryFolders = listOf(root, child)
        assertSignature(listOf("nas"))
    }

    @Test fun configurationRetiredDuringIndexCaptureIsNotStampedOrPublished() = runBlocking {
        seed("one")
        val original = GamePortableState("nas", "Games/SNES/one.sfc", title = "Before", favorite = false)
        val replacement = original.copy(title = "After", favorite = true)
        preferences.gameLibraryOverrides = listOf(original)
        var retire = true
        val racingPrefs = object : android.content.SharedPreferences by prefs {
            override fun getAll(): MutableMap<String, *> {
                val captured = prefs.all.toMutableMap()
                if (retire) {
                    retire = false
                    preferences.gameLibraryOverrides = listOf(replacement)
                }
                return captured
            }
        }
        val library = GameLibraryRepository(context, racingPrefs, files, preferences, access, wake)
        val snapshot = library.browseSnapshot(GameLibraryQuery())
        assertFalse(retire)
        val card = snapshot.cards!!.single()
        assertEquals("After", card.title)
        assertTrue(card.favorite)
        assertEquals(library.revisionSnapshot(), snapshot.revision)
        val signature = gameQueryDigest(listOf(GameLibraryQueryIndex.POLICY_VERSION.toString(),
            snapshot.revision.folders, snapshot.revision.overrides, snapshot.revision.sourceScopes, "nas"))
        raw().use { assertEquals(signature, GameLibraryQueryIndex.signature(it)) }
        assertEquals(card, library.browseWindowCards(listOf(card.fileId), snapshot.revision, snapshot.titleStyle)!!.single())
    }

    @Test fun manualMetadataEditPreservesImportedTitleFavoriteAndPlayTime() {
        seed("one", favorite = false, played = 1L, manual = "Local title")
        val incoming = GamePortableState("nas", "Games/SNES/one.sfc",
            title = "Incoming", favorite = true, lastPlayed = 123L)
        preferences.gameLibraryOverrides = listOf(incoming)
        val library = repository()
        val manual = GameMetadata(title = "Metadata edit", lockedFields = setOf("title"))
        assertTrue(library.saveMetadata(library.metadataTicket("one")!!, manual, manual = true))
        val saved = preferences.gameLibraryOverrides.single()
        assertEquals(incoming, saved.copy(metadata = null))
        assertEquals("Metadata edit", saved.metadata?.title)
        val game = library.game("one")!!
        assertEquals("Incoming", game.title)
        assertTrue(game.favorite)
        assertEquals(123L, game.lastPlayed)
    }

    @Test fun sourceRestoreDuringManualEditCannotOverwriteIncomingPortableChoices() {
        seed("one")
        val incoming = GamePortableState("nas", "Games/SNES/one.sfc",
            title = "Incoming", favorite = false, lastPlayed = 123L,
            metadata = GameMetadata(title = "Incoming metadata"))
        var retire = false
        lateinit var writable: SQLiteDatabase
        val racingPrefs = object : android.content.SharedPreferences by prefs {
            override fun getString(key: String?, defValue: String?): String? {
                // At the write's revision check, simulate a restore that won admission
                // immediately before this caller. The outer SQL edit is still provisional.
                if (retire && key == "game_library_folders" && writable.inTransaction()) {
                    retire = false
                    preferences.fileSources = listOf(preferences.fileSources.single().copy(username = "replacement"))
                    preferences.gameLibraryFolders = listOf(root, child)
                    preferences.gameLibraryOverrides = listOf(incoming)
                }
                return prefs.getString(key, defValue)
            }
        }
        val library = GameLibraryRepository(context, racingPrefs, files, preferences, access, wake)
        assertFalse(library.game("one")!!.favorite)
        val helper = library.javaClass.getDeclaredField("db").apply { isAccessible = true }
            .get(library) as android.database.sqlite.SQLiteOpenHelper
        writable = helper.writableDatabase
        retire = true
        assertThrows(java.io.IOException::class.java) { library.setFavorite("one", true) }
        assertFalse(retire)
        assertEquals(listOf(incoming), preferences.gameLibraryOverrides)
        assertNull(library.game("one"))
        assertEquals(listOf(incoming), preferences.gameLibraryOverrides)
    }

    @Test fun retiredSourceCannotPublishArtworkOrLookupStatusDuringTransaction() {
        for (artwork in listOf(true, false)) {
            // Use a fresh catalog for each operation and the real staged-image path.
            if (!artwork) prepareLegacyDatabaseAndConfiguredSources()
            seed("one")
            var retire = false
            lateinit var writable: SQLiteDatabase
            val racingPrefs = object : android.content.SharedPreferences by prefs {
                override fun getString(key: String?, defValue: String?): String? {
                    if (retire && key == "game_library_folders" && writable.inTransaction()) {
                        retire = false
                        preferences.fileSources = listOf(preferences.fileSources.single().copy(username = "replacement"))
                        preferences.gameLibraryFolders = listOf(root, child)
                    }
                    return prefs.getString(key, defValue)
                }
            }
            val library = GameLibraryRepository(context, racingPrefs, files, preferences, access, wake)
            val ticket = library.metadataTicket("one")!!
            val helper = library.javaClass.getDeclaredField("db").apply { isAccessible = true }
                .get(library) as android.database.sqlite.SQLiteOpenHelper
            writable = helper.writableDatabase
            try {
                retire = true
                if (artwork) {
                    val staged = library.artworkFiles.stage(imageBytes().inputStream())
                    assertFalse(library.setArtwork(ticket, GameArtworkKind.COVER, staged))
                    assertFalse(staged.file.exists())
                    writable.rawQuery("SELECT COUNT(*) FROM game_artwork WHERE file_id='one'", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(0, it.getInt(0))
                    }
                } else {
                    assertFalse(library.saveLookupStatus(ticket, "libretro", "old-owner", "not_found", Long.MAX_VALUE))
                    writable.rawQuery("SELECT COUNT(*) FROM game_metadata_checks WHERE file_id='one'", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(0, it.getInt(0))
                    }
                }
                assertFalse(retire)
            } finally {
                helper.close()
            }
        }
    }

    @Test fun nestedOverrideProjectionIsNotCachedAcrossOuterRollback() {
        seed("one")
        val library = repository()
        val before = library.game("one")!!
        // Use the repository's own SQLite connection so Android nests the transaction
        // on this thread, exactly as editGame and persistGameMetadata do.
        val helper = library.javaClass.getDeclaredField("db").apply { isAccessible = true }
            .get(library) as android.database.sqlite.SQLiteOpenHelper
        val writable = helper.writableDatabase
        val originalSignature = GameLibraryQueryIndex.signature(writable)
        val incoming = GamePortableState("nas", "Games/SNES/one.sfc", title = "Imported", favorite = true)
        writable.beginTransaction()
        try {
            preferences.gameLibraryOverrides = listOf(incoming)
            assertEquals("Imported", library.game("one")!!.title)
            assertNotEquals(originalSignature, GameLibraryQueryIndex.signature(writable))
            // Deliberately omit setTransactionSuccessful: the inner repair is provisional.
        } finally { writable.endTransaction() }
        assertEquals(originalSignature, GameLibraryQueryIndex.signature(writable))
        assertFalse(before.favorite)
        // The preferences survived the aborted SQL write. The next read must repair the
        // projection, not reuse an in-memory marker from the rolled-back inner transaction.
        assertEquals("Imported", library.game("one")!!.title)
        assertTrue(library.game("one")!!.favorite)
        assertNotEquals(originalSignature, GameLibraryQueryIndex.signature(writable))
    }

    @Test fun nestedCommitCannotReuseThePreviousConfigurationAfterPreferenceReversal() {
        seed("one")
        val library = repository()
        val before = library.game("one")!!
        val helper = library.javaClass.getDeclaredField("db").apply { isAccessible = true }
            .get(library) as android.database.sqlite.SQLiteOpenHelper
        val writable = helper.writableDatabase
        writable.beginTransaction()
        try {
            preferences.gameLibraryOverrides = listOf(GamePortableState("nas", "Games/SNES/one.sfc",
                title = "Provisional", favorite = true))
            assertEquals("Provisional", library.game("one")!!.title)
            preferences.gameLibraryOverrides = emptyList()
            writable.setTransactionSuccessful()
        } finally { writable.endTransaction() }
        val restored = library.game("one")!!
        assertEquals(before.title, restored.title)
        assertEquals(before.favorite, restored.favorite)
    }

    @Test fun structuralRepairCannotDeleteArtworkInsideAnUncommittedOuterWrite() {
        seed("one")
        val library = repository()
        assertTrue(library.setArtwork(library.metadataTicket("one")!!, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()), pinned = true))
        val cover = File(library.artworkPath("one", GameArtworkKind.COVER)!!)
        val helper = library.javaClass.getDeclaredField("db").apply { isAccessible = true }
            .get(library) as android.database.sqlite.SQLiteOpenHelper
        val writable = helper.writableDatabase
        writable.beginTransaction()
        try {
            preferences.gameLibraryFolders = emptyList()
            assertThrows(java.io.IOException::class.java) { library.reconcile() }
            assertTrue(cover.exists())
        } finally { writable.endTransaction() }
        preferences.gameLibraryFolders = listOf(root, child)
        assertNotNull(library.game("one"))
        assertTrue(cover.exists())
        assertEquals(cover.absolutePath, library.artworkPath("one", GameArtworkKind.COVER))
        // At the actual top-level removal, ordinary cleanup still releases the copy.
        preferences.gameLibraryFolders = emptyList()
        library.reconcile()
        assertNull(library.game("one"))
        assertFalse(cover.exists())
    }

    @Test fun versionTwelveAddsMissingLookupIndexesWithoutRebuildingTheProjection() =
        verifyVersionTwelveLookupMigration(alreadyIndexed = false)

    @Test fun versionTwelveRetiresRedundantSourceIndexWithoutRebuildingTheProjection() =
        verifyVersionTwelveLookupMigration(alreadyIndexed = true)

    private fun verifyVersionTwelveLookupMigration(alreadyIndexed: Boolean) {
        seed("shared", folder = "root", favorite = true)
        seed("shared", folder = "snes", favorite = true)
        seed("second")
        val before = repository().games()
        val signature = raw().use { db ->
            val saved = GameLibraryQueryIndex.signature(db)
            if (!alreadyIndexed) {
                db.execSQL("DROP INDEX game_entries_file")
                db.execSQL("DROP INDEX game_entries_source_path")
            }
            db.execSQL("CREATE INDEX game_entries_source ON game_entries(source_id)")
            db.version = 12
            saved
        }
        val library = repository()
        assertEquals(before, library.games())
        raw().use { db ->
            assertEquals(14, db.version)
            assertEquals(signature, GameLibraryQueryIndex.signature(db))
            val indexes = db.rawQuery("PRAGMA index_list(game_entries)", null).use { rows ->
                buildSet { while (rows.moveToNext()) add(rows.getString(1)) }
            }
            assertTrue("game_entries_file" in indexes)
            assertTrue("game_entries_source_path" in indexes)
            assertFalse("game_entries_source" in indexes)
            fun plan(sql: String, args: Array<String>) =
                db.rawQuery("EXPLAIN QUERY PLAN $sql", args).use { rows ->
                    buildList { while (rows.moveToNext()) add(rows.getString(3)) }.joinToString(" ")
                }
            assertTrue(plan("SELECT folder_id FROM game_entries WHERE file_id=?",
                arrayOf("shared")).contains("game_entries_file"))
            assertTrue(plan("SELECT DISTINCT file_id FROM game_entries WHERE source_id=? AND path=?",
                arrayOf("nas", "Games/SNES/shared.sfc")).contains("game_entries_source_path"))
            db.rawQuery("SELECT folder_id FROM game_entries WHERE file_id=? ORDER BY folder_id",
                arrayOf("shared")).use { rows ->
                val memberships = buildList { while (rows.moveToNext()) add(rows.getString(0)) }
                assertEquals(listOf("root", "snes"), memberships)
            }
        }
        library.setFavorite("shared", false)
        raw().use { db ->
            db.rawQuery("SELECT favorite FROM game_entries WHERE file_id=?",
                arrayOf("shared")).use { rows ->
                assertEquals(2, rows.count)
                while (rows.moveToNext()) assertEquals(0, rows.getInt(0))
            }
        }
    }

    @Test fun duplicateFolderShowsExistingAssignmentInsteadOfSuggestingRetry() {
        val library = repository()
        val error = runCatching { library.addFolder(files.sources().single(), root.path, root.systemId) }
            .exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(context.getString(R.string.game_error_folder_assigned),
            gameOperationError(context, error!!, R.string.game_error_update))
        assertEquals(listOf(root, child), library.folders())
    }

    @Test fun folderSystemChangePreservesIdentityAndRejectsAnOldMetadataTicket() {
        seed("one", favorite = true, played = 42, manual = "My game")
        val library = repository()
        val before = library.folders().first { it.id == "snes" }
        val ticket = library.metadataTicket("one")!!
        val changed = library.changeFolderSystem(before.id, "auto")
        assertEquals(before.copy(systemId = "auto"), changed)
        assertFalse(library.saveMetadata(ticket, GameMetadata(title = "Stale")))
        val game = library.game("one")!!
        assertEquals("My game", game.title)
        assertTrue(game.favorite)
        assertEquals(42L, game.lastPlayed)
        assertEquals(changed, repository().folders().first { it.id == before.id })
    }

    @Test fun individualSystemChoiceSurvivesFavouriteEditAndCanBeReset() = runBlocking {
        seed("one", folder = "root", favorite = true, manual = "My game", verified = "Old name")
        val library = repository()
        assertTrue(library.gameSystemChoices("one").any { it.id == "snes" })
        assertTrue(library.changeGameSystem("one", "snes"))
        assertEquals("snes", preferences.gameLibraryOverrides.single { it.path.endsWith("one.sfc") }.systemId)
        library.setFavorite("one", false)
        assertEquals("snes", preferences.gameLibraryOverrides.single { it.path.endsWith("one.sfc") }.systemId)
        assertEquals("My game", repository().game("one")!!.title)
        assertTrue(library.changeGameSystem("one", null))
        assertNull(preferences.gameLibraryOverrides.single { it.path.endsWith("one.sfc") }.systemId)
    }

    @Test fun systemChoiceDuringAFolderScanIsRefusedImmediatelyAndLeavesTheGameUnchanged() = runBlocking {
        seed("one", folder = "root")
        val library = repository()
        library.activeFolderScans.incrementAndGet()
        try {
            val error = runCatching { withTimeout(1_000) { library.changeGameSystem("one", "snes") } }.exceptionOrNull()
            assertTrue(error is GameLibraryScanRunningException)
            assertTrue(preferences.gameLibraryOverrides.none { it.path.endsWith("one.sfc") && it.systemId != null })
        } finally { library.activeFolderScans.decrementAndGet() }
        assertTrue(library.changeGameSystem("one", "snes"))
    }

    @Test fun folderLimitExplainsThatAnAssignmentMustBeRemoved() {
        preferences.gameLibraryFolders = (0 until 200).map { index ->
            root.copy(id = "folder-$index", path = "Games/$index")
        }
        val library = repository()
        val error = runCatching { library.addFolder(files.sources().single(), "Another", "auto") }
            .exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(context.getString(R.string.game_error_folder_limit),
            gameOperationError(context, error!!, R.string.game_error_update))
        assertEquals(200, library.folders().size)
    }

    @Test fun migrationPreservesMetadataAndDeduplicatesBeforeSectionAndFavoriteFiltering() {
        seed("same", folder = "root", system = "gba", filename = "Game.gba", title = "Parent", favorite = true)
        seed("same", filename = "Game.sfc", title = "Child")
        seed("other", folder = "root", system = "gba", filename = "Other.gba")
        seed("foreign", filename = "Wrong.gba")
        seed("orphan", folder = "removed")
        seed("old-source", source = "unconfigured")
        val library = repository()
        assertEquals(listOf("same", "other"), library.games().map { it.fileId })
        assertEquals("snes", library.game("same")!!.folderId)
        assertEquals(listOf("other"), library.games(GameLibraryQuery(section = "gba")).map { it.fileId })
        assertTrue(library.games(GameLibraryQuery(section = "favorites")).isEmpty())
        raw().use { db ->
            assertEquals(14, db.version)
            db.rawQuery("SELECT revision FROM game_dat_versions WHERE system_id='snes'", null).use {
                assertTrue(it.moveToFirst()); assertEquals(7L, it.getLong(0))
            }
            db.rawQuery("SELECT archive_crc,probe_version FROM game_entries WHERE folder_id='snes' AND file_id='same'", null).use {
                assertTrue(it.moveToFirst()); assertEquals("12345678", it.getString(0)); assertEquals(2, it.getInt(1))
            }
        }
    }

    @Test fun largeBrowseSnapshotPreservesAllPositionsAndHydratesOnlyBoundedWindows() = runBlocking {
        raw().use { database ->
            database.beginTransaction()
            try {
                repeat(620) { n ->
                    val id = "rom-${n.toString().padStart(4, '0')}"
                    val filename = "Game ${n % 37} (${if (n % 2 == 0) "Japan" else "USA"}).sfc"
                    database.execSQL("""INSERT INTO game_entries(folder_id,file_id,source_id,path,filename,system_id,
                        internal_title,file_size,modified,favorite,last_played,manual_title,verified_title,probe_version,
                        dat_version,archive_crc,dat_checked) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                        arrayOf<Any?>(child.id, id, "nas", "Games/SNES/$id/$filename", filename, "snes",
                            "Name ${n % 37}", 100, 123, if (n % 3 == 0) 1 else 0, (n % 7).toLong(),
                            null, null, 2, 7, "12345678", 1))
                }
                database.setTransactionSuccessful()
            } finally { database.endTransaction() }
        }
        val library = repository()
        val preferred = listOf("rom-0619", "rom-0500", "removed", "rom-0619")
        for (style in listOf("auto", "internal", "filename")) {
            library.setTitleStyle(style)
            for (sort in listOf("name", "system", "recent")) for (descending in listOf(false, true)) {
                val query = GameLibraryQuery(sort = sort, descending = descending)
                val full = library.browseCards(query)
                val snapshot = library.browseSnapshot(query, preferred)
                val index = checkNotNull(snapshot.index)
                assertNull(snapshot.cards)
                assertEquals(full.map { it.fileId }, index.map { it.fileId })
                assertTrue(index.zip(full).all { (entry, card) -> entry.matches(card) })
                assertEquals(GAME_BROWSE_WINDOW_LIMIT, snapshot.initialCards.size)
                assertTrue(snapshot.initialCards.any { it.fileId == "rom-0619" })
                assertTrue(snapshot.initialCards.any { it.fileId == "rom-0500" })
                val ids = index.drop(450).take(GAME_BROWSE_QUERY_BATCH).map { it.fileId }
                val before = library.readQueryCount
                val window = checkNotNull(library.browseWindowCards(ids, snapshot.revision, snapshot.titleStyle))
                assertEquals(before + 1, library.readQueryCount)
                assertEquals(full.filter { it.fileId in ids }.toSet(), window.toSet())
            }
        }
        val smallSelection = library.browseSnapshot(GameLibraryQuery(search = "Game 36"))
        assertTrue(smallSelection.entries.isNotEmpty())
        assertNotNull(smallSelection.cards)
        assertNull(smallSelection.index)
        val old = library.browseSnapshot(GameLibraryQuery())
        library.setFavorite("rom-0001", true)
        assertNull(library.browseWindowCards(listOf("rom-0001"), old.revision, old.titleStyle))
    }

    @Test fun compactBrowseCardsMatchFullRecordsForEveryOrderAndFilter() = runBlocking {
        seed("a", filename = "Mario (Japan).sfc", title = "Same", favorite = true, played = 80, manual = "Älpha")
        seed("b", filename = "Mario (USA).sfc", title = "Same", played = 80, manual = "älpha")
        seed("c", filename = "100%_Zelda.sfc", title = "Other", favorite = true, played = 10)
        seed("d", filename = "Tetris.sfc", title = "Σigma")
        seed("d", folder = "root", filename = "Tetris.sfc", title = "Overlapping")
        seed("e", folder = "root", system = "gba", filename = "Game.gba", title = "Game")
        val library = repository()
        for (style in listOf("auto", "internal", "filename")) {
            library.setTitleStyle(style)
            for (section in listOf("all", "favorites", "recent", "snes", "gba")) {
                for (sort in listOf("name", "recent", "system")) for (descending in listOf(false, true)) {
                    for (search in listOf("", "mario", "%_", "Ä", "σ", "no result")) {
                        val query = GameLibraryQuery(section = section, sort = sort,
                            descending = descending, search = search)
                        val full = library.games(query)
                        val cards = library.browseCards(query)
                        assertEquals(full.map { it.fileId }, cards.map { it.fileId })
                        assertEquals(full.map { game -> GameLibraryBrowseCard(
                            game.fileId, game.systemId, game.title, game.filename, game.favorite,
                            game.metadataYear, game.coverPath, game.backdropPath, game.metadataRegion,
                            game.coverAspectRatio,
                        ) }, cards)
                    }
                }
            }
        }
        assertEquals(library.game("a"), library.browseGame("a"))
        assertNull(library.browseGame("missing"))
    }

    @Test fun migrationMakesExistingDatTitlesSearchableWithoutSourceAccess() {
        val library = repository()
        assertEquals(listOf("Verified DAT name"), library.searchDatTitles("snes", "verified_datname"))
        assertTrue(library.searchDatTitles("gba", "verified").isEmpty())
        raw().use { db ->
            assertEquals(14, db.version)
            db.rawQuery("SELECT search_title FROM game_dat_entries", null).use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals("verifieddatname", rows.getString(0))
            }
        }
    }

    @Test fun importedNamesSearchBySpacingPunctuationAndAccentsWithBoundedDistinctResults() = runBlocking {
        val library = repository()
        val dat = """<datafile>
            <game name="Super Mario World (USA)"><rom crc="11111111"/></game>
            <game name="Super Mario World (USA)"><rom crc="11111112"/></game>
            <game name="Super Mario World (Europe)"><rom crc="22222222"/></game>
            <game name="Super Mario World 2 - Yoshi’s Island (USA)"><rom crc="33333333"/></game>
            <game name="Pokémon (World)"><rom crc="44444444"/></game>
            </datafile>"""
        library.importDat("snes", dat.byteInputStream())
        assertEquals(listOf("Super Mario World (Europe)", "Super Mario World (USA)"),
            library.searchDatTitles("snes", "SUPER MARIOWORLD", 2))
        assertEquals(3, library.searchDatTitles("snes", "super_mario-world").size)
        assertEquals(listOf("Pokémon (World)"), library.searchDatTitles("snes", "pokemon"))
        assertEquals(listOf("Pokémon (World)"), library.searchDatTitlePrefixes("snes", "pokemon"))
        assertTrue(library.searchDatTitlePrefixes("snes", "world").isEmpty())
        assertTrue(library.searchDatTitles("gba", "Mario").isEmpty())
        assertTrue(library.searchDatTitles("snes", "_%").isEmpty())
        assertTrue(library.searchDatTitles("snes", "Mario", 0).isEmpty())
    }

    @Test fun cancellingBlockedDatImportRestoresPreviousCatalog() = runBlocking {
        val library = repository()
        val entered = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val input = object : java.io.FilterInputStream(
            "game ( name \"Replacement\" rom ( crc 12345678 ) )".byteInputStream()
        ) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n >= 0) return n
                entered.complete(Unit)
                try {
                    Thread.sleep(30_000)
                    return -1
                } finally { released.complete(Unit) }
            }
        }
        val job = launch { library.importDat("snes", input) }
        try {
            withTimeout(5_000) { entered.await() }
            withTimeout(5_000) { job.cancelAndJoin(); released.await() }
            assertEquals(listOf("Verified DAT name"), library.searchDatTitles("snes", "verified"))
            assertTrue(library.searchDatTitles("snes", "replacement").isEmpty())
        } finally { job.cancelAndJoin() }
    }

    @Test fun engineDatSharedResourcesKeepAllSearchNamesButNeverCertifyAnEdition() = runBlocking {
        seed("shared", folder = "root", system = "doom", filename = "shared.wad")
        seed("unique", folder = "root", system = "doom", filename = "unique.wad")
        val library = repository()
        library.games()
        raw().use { db ->
            db.execSQL("UPDATE game_entries SET archive_crc='AABBCCDD' WHERE file_id='unique'")
        }
        val dat = """game ( name "Doom Edition A" rom ( name shared.wad crc 12345678 ) )
            game ( name "Doom Edition B" rom ( name shared.wad crc 12345678 ) )
            game ( name "Unique Doom" rom ( name unique.wad crc AABBCCDD ) )
            game ( name "Unique Doom" rom ( name unique.wad crc AABBCCDD ) )"""
        assertEquals(4, library.importDat("doom", dat.byteInputStream()))
        assertNull(library.game("shared")!!.verifiedTitle)
        assertEquals("Unique Doom", library.game("unique")!!.verifiedTitle)
        assertEquals(listOf("Doom Edition A", "Doom Edition B"), library.searchDatTitlePrefixes("doom", "Doom Edition"))
        assertEquals(listOf("Doom Edition A", "Doom Edition B"), library.searchDatTitles("doom", "edition"))
        assertEquals(2, library.datCatalogSizes()["doom"])
        raw().use { db ->
            db.rawQuery("SELECT title FROM game_dat_entries WHERE system_id='doom'", null).use { rows ->
                assertEquals(1, rows.count)
                assertTrue(rows.moveToFirst())
                assertEquals("Unique Doom", rows.getString(0))
            }
        }
        // Failure after a valid record must roll back both tables and the old revision.
        assertTrue(runCatching { library.importDat("doom", (dat + " game ( name \"unfinished").byteInputStream()) }.isFailure)
        assertEquals(listOf("Doom Edition A", "Doom Edition B"), library.searchDatTitles("doom", "edition"))
        assertEquals("Unique Doom", library.game("unique")!!.verifiedTitle)
        library.removeDat("doom")
        assertTrue(library.searchDatTitles("doom", "doom").isEmpty())
        assertNull(library.datCatalogSizes()["doom"])
        assertNull(library.game("unique")!!.verifiedTitle)
    }

    @Test fun importingDatImmediatelyMatchesCachedRawAndHeaderlessCrcWithoutReplacingUserEdits() = runBlocking {
        seed("raw", verified = "Obsolete catalog title")
        seed("headered", title = "SUPER MARIOWORLD")
        seed("manual", manual = "My title")
        seed("unknown", verified = "Obsolete guess")
        val library = repository()
        library.games() // Finish schema migration before adding the new cached checksum.
        raw().use { db ->
            db.execSQL("UPDATE game_entries SET archive_crc='DEADBEEF',dat_crc='AABBCCDD' WHERE file_id='headered'")
            db.execSQL("UPDATE game_entries SET archive_crc=NULL WHERE file_id='unknown'")
        }
        val locked = GameMetadata(title = "Locked title", summary = "My notes", lockedFields = setOf("title", "summary"))
        assertTrue(library.saveMetadata(library.metadataTicket("manual")!!, locked, manual = true))
        val dat = """<datafile>
            <game name="Raw catalog title"><rom crc="12345678"/></game>
            <game name="Super Mario World (Europe)"><rom crc="AABBCCDD"/></game>
            </datafile>"""
        library.importDat("snes", dat.byteInputStream())
        assertEquals("Raw catalog title", library.game("raw")!!.title)
        assertEquals(8L, library.game("raw")!!.datVersion)
        assertEquals("Super Mario World", library.game("headered")!!.title)
        assertEquals("My title", library.game("manual")!!.title)
        assertEquals("Locked title", library.metadata("manual")!!.title)
        assertEquals("My notes", library.metadata("manual")!!.summary)
        assertEquals(setOf("title", "summary"), library.metadata("manual")!!.lockedFields)
        assertNull(library.game("unknown")!!.verifiedTitle)
        raw().use { db ->
            db.rawQuery("SELECT archive_crc,dat_crc,dat_checked,dat_version FROM game_entries WHERE file_id='headered'", null).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("DEADBEEF", row.getString(0))
                assertEquals("AABBCCDD", row.getString(1))
                assertEquals(1, row.getInt(2))
                assertEquals(8L, row.getLong(3))
            }
        }
    }

    @Test fun removingCatalogPreservesGamesAndBlocksAutomaticReloadAcrossReopen() = runBlocking {
        seed("manual", favorite = true, played = 321L, manual = "My title", verified = "Verified DAT name")
        val library = repository()
        val locked = GameMetadata(title = "Manual metadata", provider = "libretro", matchLocked = true)
        assertTrue(library.saveMetadata(library.metadataTicket("manual")!!, locked, manual = true))
        val before = library.metadata("manual")
        assertEquals(1, library.datCatalogSizes()["snes"])
        library.removeDat("snes")
        assertTrue(library.datCatalogSizes().isEmpty())
        assertTrue(library.searchDatTitles("snes", "Verified").isEmpty())
        assertEquals(setOf("snes"), library.blockedNameCatalogs())
        val game = library.game("manual")!!
        assertEquals("My title", game.title)
        assertTrue(game.favorite)
        assertEquals(321L, game.lastPlayed)
        assertNull(game.verifiedTitle)
        assertEquals(before, library.metadata("manual"))
        val reopened = repository()
        assertEquals(setOf("snes"), reopened.blockedNameCatalogs())
        val metadata = metadataRepository(reopened, okhttp3.Interceptor {
            throw AssertionError("A removed catalog must not download automatically")
        })
        try {
            assertTrue(metadata.loadNameDatabases(listOf("snes"), onlyMissing = true).systemIds.isEmpty())
        } finally { metadata.closeForTests() }
        reopened.importDat("snes", """<datafile><game name="New name"><rom crc="12345678"/></game></datafile>""".byteInputStream())
        assertTrue(reopened.blockedNameCatalogs().isEmpty())
        assertEquals(1, reopened.datCatalogSizes()["snes"])
    }

    @Test fun clearingDownloadedGameMediaPreservesManualChoicesAndRejectsLateWrites() = runBlocking {
        seed("automatic", favorite = true)
        seed("manual", manual = "Manual title")
        val library = repository()
        val automatic = library.metadataTicket("automatic")!!
        val manual = library.metadataTicket("manual")!!
        assertTrue(library.saveMetadata(automatic, GameMetadata(title = "Online", provider = "libretro")))
        assertTrue(library.saveMetadata(manual, GameMetadata(title = "My match", provider = "thegamesdb", matchLocked = true), manual = true))
        assertTrue(library.setArtwork(automatic, GameArtworkKind.COVER, library.artworkFiles.stage(imageBytes().inputStream())))
        assertTrue(library.setArtwork(manual, GameArtworkKind.COVER, library.artworkFiles.stage(imageBytes().inputStream()), pinned = true))
        val oldPath = library.artworkPath("automatic", GameArtworkKind.COVER)!!
        val pinnedPath = library.artworkPath("manual", GameArtworkKind.COVER)!!
        assertEquals(2, library.mediaStorage().artwork)
        assertEquals(1, library.clearDownloadedArtwork())
        assertFalse(File(oldPath).exists())
        assertTrue(File(pinnedPath).exists())
        assertNull(library.game("automatic")!!.coverPath)
        assertFalse(library.setArtwork(automatic, GameArtworkKind.COVER, library.artworkFiles.stage(imageBytes().inputStream())))
        val fresh = library.metadataTicket("automatic")!!
        assertEquals(1, library.resetAutomaticMetadata())
        assertNull(library.metadata("automatic"))
        assertTrue(library.game("automatic")!!.favorite)
        assertFalse(library.saveMetadata(fresh, GameMetadata(title = "Late", provider = "libretro")))
        assertEquals("My match", library.metadata("manual")!!.title)
        assertEquals("Manual title", library.game("manual")!!.title)
        assertEquals(pinnedPath, library.artworkPath("manual", GameArtworkKind.COVER))
        assertEquals(1, library.mediaStorage().metadata)
    }

    @Test fun nameDatabaseProviderNeverPublishesPartialHttpCatalogs() = runBlocking {
        val settings = GameMetadataSettings(preferences, TokenStore(prefs, preferences))
        val providers = GameMetadataProviders(settings,
            Json { ignoreUnknownKeys = true }, okhttp3.ConnectionPool(), okhttp3.Dispatcher(), context)
        val status = java.util.concurrent.atomic.AtomicInteger(206)
        val range = java.util.concurrent.atomic.AtomicBoolean(true)
        val content = """game ( name "Complete" rom ( crc 12345678 ) )"""
        val field = providers.javaClass.getDeclaredField("databaseClient").apply { isAccessible = true }
        val http = (field.get(providers) as okhttp3.OkHttpClient).newBuilder()
            .addInterceptor { chain ->
                okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(status.get()).message("Mock catalog").body(content.toResponseBody())
                    .apply { if (range.get()) header("Content-Range", "bytes 0-40/100") }.build()
            }.build()
        field.set(providers, http)
        val directory = java.nio.file.Files.createTempDirectory("game-dat-http").toFile()
        try {
            val target = File(directory, "catalog.dat").apply { writeText("old") }
            val path = "metadat/no-intro/Nintendo - Super Nintendo Entertainment System.dat"
            for ((code, contentRange) in listOf(206 to true, 206 to false, 200 to true, 201 to false)) {
                status.set(code)
                range.set(contentRange)
                val failure = runCatching { providers.downloadNameDatabase(path, target) }.exceptionOrNull()
                assertEquals(GameMetadataFailure.INVALID_RESPONSE, (failure as? GameMetadataProviderException)?.kind)
                assertEquals("old", target.readText())
                assertEquals(listOf("catalog.dat"), directory.list()!!.toList())
            }
            status.set(200)
            range.set(false)
            assertTrue(providers.downloadNameDatabase(path, target))
            assertEquals(content, target.readText())
            assertEquals(listOf("catalog.dat"), directory.list()!!.toList())
            status.set(404)
            assertFalse(providers.downloadNameDatabase(path, target))
            assertFalse(target.exists())
            assertTrue(directory.list()!!.isEmpty())
        } finally {
            directory.deleteRecursively()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test fun combinedDatImportRollsBackWhenAnySuppliedPartIsEmptyOrMalformed() = runBlocking {
        val library = repository()
        val directory = java.nio.file.Files.createTempDirectory("game-dat-parts").toFile()
        try {
            val good = java.io.File(directory, "good.dat").apply {
                writeText("""game ( rom ( crc 12345678 ) name "Replacement Name" )""")
            }
            val bad = java.io.File(directory, "bad.dat")
            for (bytes in listOf(
                "<datafile/>".toByteArray(),
                "game ( name Broken rom ( crc AABBCCDD )".toByteArray(),
                byteArrayOf(0xFF.toByte()),
            )) {
                bad.writeBytes(bytes)
                for (files in listOf(listOf(good, bad), listOf(bad, good))) {
                    assertTrue(runCatching { library.importDats("snes", files) }.isFailure)
                    assertEquals(listOf("Verified DAT name"), library.searchDatTitles("snes", "Verified"))
                    assertTrue(library.searchDatTitles("snes", "Replacement").isEmpty())
                    assertEquals(1, library.datCatalogSizes()["snes"])
                }
            }
            bad.writeText("""game ( name "Second Name" rom ( crc AABBCCDD ) )""")
            assertEquals(2, library.importDats("snes", listOf(good, bad)))
            assertEquals(listOf("Replacement Name"), library.searchDatTitles("snes", "Replacement"))
            assertEquals(listOf("Second Name"), library.searchDatTitles("snes", "Second"))
            assertEquals(2, library.datCatalogSizes()["snes"])
        } finally { directory.deleteRecursively() }
    }

    @Test fun invalidReplacementDatPreservesExistingNamesAndSearchKeys() = runBlocking {
        val library = repository()
        assertTrue(runCatching { library.importDat("snes", "<datafile/>".byteInputStream()) }.isFailure)
        assertEquals(listOf("Verified DAT name"), library.searchDatTitles("snes", "Verified"))
        assertEquals(1, library.datCatalogSizes()["snes"])
    }

    @Test fun importedDatCorrectsOnlyAutomaticLibretroDisplayTitlesEvenWhenOnlineMetadataIsOff() = runBlocking {
        preferences.gameMetadataOptions = preferences.gameMetadataOptions.copy(automatic = false)
        for (id in listOf("automatic", "matched", "locked", "gamesdb", "custom")) seed(id)
        val library = repository()
        val automatic = GameMetadata(title = "INTERNAL NAME", canonicalTitle = "INTERNAL NAME", provider = "libretro",
            providerGameId = "Nintendo - Super Nintendo Entertainment System|INTERNAL NAME", updatedAt = 123L)
        for (id in listOf("automatic", "matched", "locked", "gamesdb", "custom")) {
            val value = when (id) {
                "matched" -> automatic.copy(matchLocked = true)
                "locked" -> automatic.copy(lockedFields = setOf("title"))
                "gamesdb" -> automatic.copy(provider = "thegamesdb")
                else -> automatic
            }
            assertTrue(library.saveMetadata(library.metadataTicket(id)!!, value))
        }
        library.setCustomTitle("custom", "My custom name")
        val storedAutomatic = library.metadata("automatic")!!
        library.importDat("snes", """<datafile><game name="Super Mario World (USA)"><rom crc="12345678"/></game></datafile>""".byteInputStream())
        assertEquals("Super Mario World", library.game("automatic")!!.title)
        assertEquals("Super Mario World (USA)", library.game("automatic")!!.metadataTitle)
        assertEquals(storedAutomatic.copy(title = "Super Mario World (USA)"), library.metadata("automatic"))
        for (id in listOf("matched", "locked", "gamesdb")) {
            assertEquals("INTERNAL NAME", library.game(id)!!.title)
            assertEquals("INTERNAL NAME", library.metadata(id)!!.title)
        }
        assertEquals("My custom name", library.game("custom")!!.title)
        assertEquals("INTERNAL NAME", library.metadata("custom")!!.title)
    }

    @Test fun openingAnExistingV8CatalogRepairsStaleAutomaticNamesOnlyOnceWithoutSourceAccess() {
        preferences.gameMetadataOptions = preferences.gameMetadataOptions.copy(automatic = false)
        val ids = listOf("automatic", "matched", "locked", "gamesdb", "custom")
        for (id in ids) seed(id, title = "INTERNAL NAME", verified = "Super Mario World (USA)")
        val oldLibrary = repository()
        val automatic = GameMetadata(title = "INTERNAL NAME", canonicalTitle = "INTERNAL NAME", provider = "libretro",
            providerGameId = "Nintendo - Super Nintendo Entertainment System|INTERNAL NAME")
        for (id in ids) {
            val value = when (id) {
                "matched" -> automatic.copy(matchLocked = true)
                "locked" -> automatic.copy(lockedFields = setOf("title"))
                "gamesdb" -> automatic.copy(provider = "thegamesdb")
                else -> automatic
            }
            assertTrue(oldLibrary.saveMetadata(oldLibrary.metadataTicket(id)!!, value))
        }
        oldLibrary.setCustomTitle("custom", "My custom name")
        val storedAutomatic = oldLibrary.metadata("automatic")!!
        assertEquals("Super Mario World (USA)", oldLibrary.game("automatic")!!.verifiedTitle)
        assertEquals("INTERNAL NAME", oldLibrary.game("automatic")!!.title)
        raw().use { db ->
            assertEquals(14, db.version)
            // Reproduce the persisted display policy from the release before this repair.
            GameLibraryQueryIndex.signature(db, gameQueryDigest(listOf("3",
                prefs.getString("game_library_folders", "[]").orEmpty(),
                prefs.getString("game_library_overrides", "[]").orEmpty(),
                prefs.getString("file_playback_scopes", "{}").orEmpty()) + files.sources().map { it.id }.sorted()))
        }

        val reopened = repository()
        assertEquals("Super Mario World", reopened.game("automatic")!!.title)
        assertEquals("Super Mario World (USA)", reopened.game("automatic")!!.metadataTitle)
        // Preserve the old lookup identity/freshness so artwork can resolve for the corrected name.
        assertEquals(storedAutomatic.copy(title = "Super Mario World (USA)"), reopened.metadata("automatic"))
        for (id in listOf("matched", "locked", "gamesdb")) {
            assertEquals("INTERNAL NAME", reopened.game(id)!!.title)
            assertEquals("INTERNAL NAME", reopened.metadata(id)!!.title)
        }
        assertEquals("My custom name", reopened.game("custom")!!.title)
        assertEquals("INTERNAL NAME", reopened.metadata("custom")!!.title)
        reopened.setTitleStyle("internal")
        assertEquals("INTERNAL NAME", reopened.game("automatic")!!.title)
        reopened.setTitleStyle("filename")
        assertEquals("automatic", reopened.game("automatic")!!.title)
        reopened.setTitleStyle("auto")

        raw().use { db ->
            db.execSQL("CREATE TABLE repair_writes(count INTEGER NOT NULL)")
            db.execSQL("INSERT INTO repair_writes VALUES(0)")
            db.execSQL("CREATE TRIGGER watch_repaired_projection AFTER INSERT ON game_query BEGIN UPDATE repair_writes SET count=count+1; END")
            db.execSQL("CREATE TRIGGER watch_repaired_metadata AFTER INSERT ON game_metadata BEGIN UPDATE repair_writes SET count=count+1; END")
        }
        val stable = repository()
        repeat(3) { assertEquals("Super Mario World", stable.game("automatic")!!.title) }
        raw().use { db -> db.rawQuery("SELECT count FROM repair_writes", null).use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        } }
    }

    @Test fun openingPolicyFiveCleansLanguageTagsOnceWithoutChangingMetadataIdentity() {
        preferences.gameMetadataOptions = preferences.gameMetadataOptions.copy(automatic = false)
        val canonical = "Super Mario World (USA) (En,de,fr) (Rev 1)"
        val oldDisplay = "Super Mario World (En,de,fr) (Rev 1)"
        seed("one", title = "Internal (Japan) (En,Ja)", filename = "opaque.sfc", verified = canonical)
        val oldLibrary = repository()
        val metadata = GameMetadata(title = canonical, canonicalTitle = canonical, provider = "libretro",
            providerGameId = "Nintendo - Super Nintendo Entertainment System|$canonical", region = "us",
            coverUrl = "https://raw.githubusercontent.com/libretro-thumbnails/Nintendo_-_Super_Nintendo_Entertainment_System/master/Named_Boxarts/Super%20Mario%20World%20(USA)%20(En,de,fr)%20(Rev%201).png")
        assertTrue(oldLibrary.saveMetadata(oldLibrary.metadataTicket("one")!!, metadata))
        val stored = oldLibrary.metadata("one")!!
        raw().use { db ->
            // Model the previous display policy, which removed regions but kept language tags.
            db.execSQL("UPDATE game_query SET title_auto=?,sort_auto=?,search_auto=? WHERE file_id='one'",
                arrayOf(oldDisplay, gameSortKey(oldDisplay), gameSearchKey("$oldDisplay\n$canonical")))
            GameLibraryQueryIndex.signature(db, gameQueryDigest(listOf("5",
                prefs.getString("game_library_folders", "[]").orEmpty(),
                prefs.getString("game_library_overrides", "[]").orEmpty(),
                prefs.getString("file_playback_scopes", "{}").orEmpty()) + files.sources().map { it.id }.sorted()))
            db.execSQL("CREATE TABLE display_writes(projection_count INTEGER NOT NULL,metadata_count INTEGER NOT NULL)")
            db.execSQL("INSERT INTO display_writes VALUES(0,0)")
            db.execSQL("CREATE TRIGGER watch_display_projection AFTER INSERT ON game_query BEGIN UPDATE display_writes SET projection_count=projection_count+1; END")
            db.execSQL("CREATE TRIGGER watch_display_metadata AFTER INSERT ON game_metadata BEGIN UPDATE display_writes SET metadata_count=metadata_count+1; END")
        }
        val before = oldLibrary.game("one")!!
        assertEquals(oldDisplay, before.title)
        val beforeQuery = gameMetadataQuery(before, stored, "en", "us", "12345678", provider = "libretro")

        val reopened = repository()
        val displayed = reopened.game("one")!!
        assertEquals("Super Mario World (Rev 1)", displayed.title)
        assertEquals(canonical, displayed.verifiedTitle)
        assertEquals(canonical, displayed.metadataTitle)
        assertEquals("Internal (Japan) (En,Ja)", displayed.internalTitle)
        assertEquals("opaque.sfc", displayed.filename)
        assertEquals(stored, reopened.metadata("one"))
        val afterQuery = gameMetadataQuery(displayed, reopened.metadata("one"), "en", "us", "12345678", provider = "libretro")
        assertEquals(beforeQuery, afterQuery)
        assertEquals(gameMetadataFingerprint(before, beforeQuery), gameMetadataFingerprint(displayed, afterQuery))
        assertEquals(listOf("one"), reopened.games(GameLibraryQuery(search = "USA")).map { it.fileId })
        assertEquals(listOf("one"), reopened.games(GameLibraryQuery(search = "En,de,fr")).map { it.fileId })
        assertEquals(listOf("one"), reopened.games(GameLibraryQuery(search = "Super Mario World (Rev 1)")).map { it.fileId })

        val stable = repository()
        repeat(3) { assertEquals(displayed.title, stable.game("one")!!.title) }
        raw().use { db -> db.rawQuery("SELECT projection_count,metadata_count FROM display_writes", null).use {
            assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)); assertEquals(0, it.getInt(1))
        } }
    }

    @Test fun partialLibretroSearchReturnsLoadedCatalogNamesWithoutAnArtworkRequest() = runBlocking {
        seed("one", title = "INTERNAL NAME")
        val library = repository()
        library.importDat("snes", """<datafile><game name="Super Mario World (Europe)"><rom crc="AABBCCDD"/></game></datafile>""".byteInputStream())
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val metadata = metadataRepository(library, okhttp3.Interceptor {
            requests.incrementAndGet()
            throw AssertionError("A local DAT search must not request artwork")
        })
        try {
            val found = withTimeout(3_000) { metadata.search(library.game("one")!!, "Mario World", "libretro") }
            assertEquals(listOf("Super Mario World (Europe)"), found.map { it.metadata.title })
            assertTrue(found.single().catalogMatch)
            assertEquals(0, requests.get())
        } finally { metadata.closeForTests() }
    }

    @Test fun automaticArtworkBudgetAdaptsToDiskSpaceAndExplicitLimits() {
        val mib = 1024L * 1024L
        assertEquals(2048 * mib, com.ambient.tv.games.metadata.gameArtworkBudgetBytes(0, 8192 * mib, 0))
        assertEquals(256 * mib, com.ambient.tv.games.metadata.gameArtworkBudgetBytes(256, 8192 * mib, 0))
        assertEquals(64 * mib, com.ambient.tv.games.metadata.gameArtworkBudgetBytes(2048, 192 * mib, 0))
    }

    @Test fun importingDatPublishesFilenameMatchesBeforeAnyEnrichment() = runBlocking {
        seed("a", filename = "[Release] First Game (Europe).sfc", title = "INTERNAL FIRST")
        seed("z", filename = "[Release] Last Game (Europe).sfc", title = "INTERNAL LAST")
        val library = repository()
        library.importDat("snes", """<datafile>
            <game name="First Game (Europe)"><rom crc="AABBCCDD"/></game>
            <game name="Last Game (Europe)"><rom crc="AABBCCEE"/></game>
            </datafile>""".byteInputStream())
        assertEquals("First Game (Europe)", library.metadata("a")?.title)
        assertEquals("Last Game (Europe)", library.metadata("z")?.title)
        assertNull(library.game("a")?.verifiedTitle)
    }

    @Test fun entireFolderGetsLocalCatalogNamesWithoutArtworkOrRomReads() = runBlocking {
        seed("a", filename = "[Release] First Game (Europe).sfc", title = "INTERNAL FIRST")
        seed("z", filename = "[Release] Last Game (Europe).sfc", title = "INTERNAL LAST")
        val library = repository()
        library.importDat("snes", """<datafile>
            <game name="First Game (Europe)"><rom crc="AABBCCDD"/></game>
            <game name="Last Game (Europe)"><rom crc="AABBCCEE"/></game>
            </datafile>""".byteInputStream())
        val metadata = metadataRepository(library, okhttp3.Interceptor {
            throw AssertionError("Local catalog resolution must not request artwork")
        })
        try {
            metadata.resolveFolderCatalogNames("snes")
            assertEquals("First Game (Europe)", library.metadata("a")?.title)
            assertEquals("Last Game (Europe)", library.metadata("z")?.title)
        } finally { metadata.closeForTests() }
    }

    @Test fun automaticCatalogNameUpdatesBrowseAndSurvivesMissingArtworkAndReopen() = runBlocking {
        seed("one", filename = "[Release] Super Mario World (Europe) [!].sfc", title = "INTERNAL NAME")
        val library = repository()
        library.importDat("snes", """<datafile><game name="Super Mario World (Europe)"><rom crc="AABBCCDD"/></game></datafile>""".byteInputStream())
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(404).message("Not Found").body(byteArrayOf().toResponseBody()).build()
        })
        try {
            withTimeout(15_000) { metadata.refresh(library.game("one")!!) }
            assertEquals("Super Mario World", library.games(GameLibraryQuery(section = "snes")).single().title)
            assertEquals("Super Mario World (Europe)", library.metadata("one")!!.canonicalTitle)
            assertFalse(library.metadata("one")!!.matchLocked)
            assertNull(library.game("one")!!.verifiedTitle)
            assertNull(library.game("one")!!.coverPath)
            assertEquals("Super Mario World", repository().game("one")!!.title)
        } finally { metadata.closeForTests() }
    }

    @Test fun automaticMissingCoverDoesNotRepeatNetworkProbesOnEveryScan() = runBlocking {
        seed("one", filename = "[Release] Super Mario World (Europe).sfc", title = "INTERNAL NAME")
        val library = repository()
        library.importDat("snes", """<datafile><game name="Super Mario World (Europe)"><rom crc="AABBCCDD"/></game></datafile>""".byteInputStream())
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            okhttp3.Response.Builder().request(chain.request().also { requests.incrementAndGet() }).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(404).message("Not Found").body(byteArrayOf().toResponseBody()).build()
        })
        try {
            withTimeout(15_000) { metadata.refresh(library.game("one")!!) }
            val first = requests.get()
            assertTrue(first > 0)
            withTimeout(15_000) { metadata.refresh(library.game("one")!!) }
            assertEquals(first, requests.get())
            assertEquals("Super Mario World", library.game("one")!!.title)
        } finally { metadata.closeForTests() }
    }

    @Test fun missingPreferredProviderFallsBackToConfiguredExactMatchAndCachesBothResults() = runBlocking {
        val title = "Fallback Game (Europe)"
        seed("fallback", filename = "opaque.sfc", title = "INTERNAL NAME", verified = title)
        val library = repository()
        val settings = GameMetadataSettings(preferences, TokenStore(prefs, preferences))
        settings.update(com.ambient.tv.games.metadata.GameMetadataOptions(provider = "libretro"))
        settings.saveCredentials(com.ambient.tv.games.metadata.GameMetadataCredentials(theGamesDbApiKey = "test-key"))
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            val endpoint = request.url.pathSegments.last()
            requests += "$host/$endpoint"
            val json = when {
                host == "api.thegamesdb.net" && endpoint == "Platforms" ->
                    """{"code":200,"data":{"platforms":[{"id":6,"name":"Super Nintendo (SNES)"}]}}"""
                host == "api.thegamesdb.net" && endpoint == "ByGameHash" ->
                    """{"code":200,"data":{"games":[{"id":42,"platform":6,"game_title":"Fallback Game (Europe)","overview":"Fallback details"}]}}"""
                host == "api.thegamesdb.net" && endpoint == "Images" ->
                    """{"code":200,"data":{"base_url":{"large":"https://cdn.thegamesdb.net/images/large/"},"images":{"42":[{"type":"boxart","side":"front","filename":"fallback.png"}]}}}"""
                else -> null
            }
            val image = host == "cdn.thegamesdb.net"
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (json != null || image) 200 else 404)
                .message(if (json != null || image) "OK" else "Not Found")
                .body(when {
                    json != null -> json.toResponseBody("application/json".toMediaType())
                    image -> imageBytes().toResponseBody("image/png".toMediaType())
                    else -> byteArrayOf().toResponseBody()
                }).build()
        })
        try {
            assertTrue(withTimeout(15_000) { metadata.refresh(library.game("fallback")!!) })
            val stored = library.metadata("fallback")!!
            assertEquals("thegamesdb", stored.provider)
            assertEquals("42", stored.providerGameId)
            assertEquals("Fallback details", stored.summary)
            assertEquals("Fallback Game", library.game("fallback")!!.title)
            assertEquals(library.game("fallback")!!.title,
                library.games(GameLibraryQuery(section = "snes")).single().title)
            assertNotNull(library.artworkPath("fallback", GameArtworkKind.COVER))
            assertTrue(requests.first().startsWith("thumbnails.libretro.com/"))
            assertTrue(requests.any { it == "api.thegamesdb.net/ByGameHash" })
            assertFalse(requests.any { it.startsWith("api.screenscraper.fr/") })
            val count = requests.size
            assertTrue(withTimeout(15_000) { metadata.refresh(library.game("fallback")!!) })
            assertEquals("A cached miss must not block a cached fallback success or repeat network work", count, requests.size)
        } finally { metadata.closeForTests() }
    }

    @Test fun unavailablePreferredProviderFallsBackAndAnOutageAloneStaysRetryable() = runBlocking {
        val title = "Outage Game (Europe)"
        seed("outage", filename = "opaque.sfc", title = "INTERNAL NAME", verified = title)
        seed("outage-only", filename = "other.sfc", title = "OTHER", verified = "Missing Game (Europe)")
        val library = repository()
        val settings = GameMetadataSettings(preferences, TokenStore(prefs, preferences))
        settings.update(com.ambient.tv.games.metadata.GameMetadataOptions(provider = "thegamesdb"))
        settings.saveCredentials(com.ambient.tv.games.metadata.GameMetadataCredentials(theGamesDbApiKey = "test-key"))
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            requests += host
            val image = host == "thumbnails.libretro.com"
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                // The preferred service is down for every request.
                .code(if (host == "api.thegamesdb.net") 503 else if (image) 200 else 404)
                .message(if (image) "OK" else "Unavailable")
                .body(if (image) imageBytes().toResponseBody("image/png".toMediaType()) else byteArrayOf().toResponseBody())
                .build()
        })
        try {
            assertTrue(withTimeout(15_000) { metadata.refresh(library.game("outage")!!) })
            assertEquals("libretro", library.metadata("outage")!!.provider)
            assertTrue(requests.any { it == "api.thegamesdb.net" })
            assertNotNull(library.artworkPath("outage", GameArtworkKind.COVER))
        } finally { metadata.closeForTests() }

        val second = metadataRepository(library, okhttp3.Interceptor { chain ->
            val request = chain.request()
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (request.url.host == "api.thegamesdb.net") 503 else 404).message("Unavailable")
                .body(byteArrayOf().toResponseBody()).build()
        })
        try {
            // The other service had no image; the outage, not a miss, is what the user sees.
            val failure = runCatching { withTimeout(15_000) { second.refresh(library.game("outage-only")!!) } }
                .exceptionOrNull()
            assertTrue(failure is com.ambient.tv.games.metadata.GameMetadataProviderException)
        } finally { second.closeForTests() }
    }

    @Test fun onlyAutomaticLookupsSkipAnUnavailableProvider() {
        val kinds = com.ambient.tv.games.metadata.GameMetadataFailure.entries
        for (kind in kinds) {
            assertFalse(com.ambient.tv.games.metadata.gameMetadataFailureAllowsFallback(true, kind))
            assertEquals(kind != com.ambient.tv.games.metadata.GameMetadataFailure.UNSUPPORTED,
                com.ambient.tv.games.metadata.gameMetadataFailureAllowsFallback(false, kind))
        }
    }

    @Test fun manuallyLockedProviderDoesNotSwitchToOtherConfiguredServices() = runBlocking {
        val title = "Locked Game (Europe)"
        seed("locked", verified = title)
        val library = repository()
        val settings = GameMetadataSettings(preferences, TokenStore(prefs, preferences))
        settings.saveCredentials(com.ambient.tv.games.metadata.GameMetadataCredentials(theGamesDbApiKey = "test-key"))
        val ticket = library.metadataTicket("locked")!!
        assertTrue(library.saveMetadata(ticket, GameMetadata(title = title, canonicalTitle = title,
            provider = "libretro", providerGameId = "Nintendo - Super Nintendo Entertainment System|$title",
            matchLocked = true), manual = true))
        val hosts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            hosts += chain.request().url.host
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(404).message("Not Found").body(byteArrayOf().toResponseBody()).build()
        })
        try {
            withTimeout(15_000) { metadata.refresh(library.game("locked")!!, force = true) }
            assertTrue(library.metadata("locked")!!.matchLocked)
            assertEquals("libretro", library.metadata("locked")!!.provider)
            assertFalse(hosts.any { it == "api.thegamesdb.net" })
        } finally { metadata.closeForTests() }
    }

    @Test fun manuallySelectingACatalogNamePersistsItWhenAllArtworkReturnsNotFound() = runBlocking {
        seed("one", title = "INTERNAL NAME")
        val library = repository()
        library.importDat("snes", """<datafile><game name="Super Mario World (Europe)"><rom crc="AABBCCDD"/></game></datafile>""".byteInputStream())
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            requests.incrementAndGet()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(404).message("Not Found").body(byteArrayOf().toResponseBody()).build()
        })
        try {
            val game = library.game("one")!!
            val found = metadata.search(game, "Mario World", "libretro").single()
            assertTrue("An artwork-only search must hide catalog entries whose image is missing",
                metadata.search(game, "Mario World", "libretro", GameArtworkKind.COVER).isEmpty())
            assertTrue(withTimeout(5_000) { metadata.applyMatch(game, found) })
            assertEquals("Super Mario World", library.game("one")!!.title)
            assertEquals("Super Mario World (Europe)", library.metadata("one")!!.canonicalTitle)
            assertTrue(library.metadata("one")!!.matchLocked)
            assertTrue(requests.get() > 0)
            assertNull(library.artworkPath("one", GameArtworkKind.COVER))
        } finally { metadata.closeForTests() }
    }

    @Test fun catalogOnlyCombinedSystemMatchRetriesLaterNamespaceDespiteRecentEditAndCachedMiss() = runBlocking {
        seed("color", folder = "root", system = "gb", filename = "opaque.zip", title = "INTERNAL NAME")
        val library = repository()
        library.importDat("gb", """<datafile><game name="Color Game (World)"><rom crc="12345678"/></game></datafile>""".byteInputStream())
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val artworkAvailable = java.util.concurrent.atomic.AtomicBoolean(false)
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            requests.incrementAndGet()
            val found = artworkAvailable.get() && chain.request().url.pathSegments.firstOrNull() == "Nintendo - Game Boy Color"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (found) 200 else 404).message(if (found) "OK" else "Not Found")
                .body(if (found) imageBytes().toResponseBody("image/png".toMediaType()) else byteArrayOf().toResponseBody())
                .build()
        })
        try {
            val game = library.game("color")!!
            assertFalse(withTimeout(5_000) { metadata.refresh(game) }) // Cache a genuine artwork miss.
            val candidate = metadata.search(game, "Color Game", "libretro").single()
            assertTrue(withTimeout(5_000) { metadata.applyMatch(game, candidate) })
            val selected = library.metadata("color")!!
            assertTrue(selected.matchLocked)
            assertEquals("", selected.providerGameId)
            assertNull(selected.coverUrl)
            val before = requests.get()
            artworkAvailable.set(true)
            assertTrue(withTimeout(5_000) { metadata.refresh(library.game("color")!!, force = false) })
            assertTrue("Unresolved platform must retry despite the fresh text edit and previous miss", requests.get() > before)
            val resolved = library.metadata("color")!!
            assertEquals("Nintendo - Game Boy Color|Color Game (World)", resolved.providerGameId)
            assertTrue(resolved.matchLocked)
            assertNotNull(library.artworkPath("color", GameArtworkKind.COVER))
        } finally { metadata.closeForTests() }
    }

    @Test fun automaticDatMatchNeverAdoptsArtworkForADifferentFilenameWhenVerifiedArtworkIsMissing() = runBlocking {
        seed("one", filename = "Misleading filename.sfc", title = "INTERNAL NAME")
        val library = repository()
        val verified = "Verified Game (Europe)"
        library.importDat("snes", """<datafile><game name="$verified"><rom crc="12345678"/></game></datafile>""".byteInputStream())
        val requestedNames = mutableListOf<String>()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            val name = chain.request().url.pathSegments.last()
            requestedNames += name
            val found = name == "Misleading filename.png"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (found) 200 else 404).message(if (found) "OK" else "Not Found")
                .body(if (found) imageBytes().toResponseBody("image/png".toMediaType()) else byteArrayOf().toResponseBody())
                .build()
        })
        try {
            assertFalse(withTimeout(5_000) { metadata.refresh(library.game("one")!!) })
            assertTrue(requestedNames.isNotEmpty())
            assertTrue("A checksum identity must not fall through to a guessed filename", requestedNames.all { it == "$verified.png" })
            assertEquals("Verified Game", library.game("one")!!.title)
            assertEquals(verified, library.game("one")!!.verifiedTitle)
            assertNull(library.metadata("one"))
            assertNull(library.artworkPath("one", GameArtworkKind.COVER))
        } finally { metadata.closeForTests() }
    }

    @Test fun cachedFoundWithAnExistingCoverStillRematchesAStaleLibretroIdentityToTheVerifiedName() = runBlocking {
        val verified = "Verified Game (Europe)"
        seed("one", filename = "Misleading filename.sfc", title = "INTERNAL NAME", verified = verified)
        val library = repository()
        val ticket = library.metadataTicket("one")!!
        val platform = "Nintendo - Super Nintendo Entertainment System"
        val stale = GameMetadata(title = verified, canonicalTitle = "Misleading filename", provider = "libretro",
            providerGameId = "$platform|Misleading filename",
            coverUrl = "https://thumbnails.libretro.com/old-cover.png")
        assertTrue(library.saveMetadata(ticket, stale))
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream())))
        val game = library.game("one")!!
        assertTrue(File(game.coverPath!!).isFile)
        val settings = GameMetadataSettings(preferences, TokenStore(prefs, preferences))
        val query = gameMetadataQuery(game, library.metadata("one"), settings.language(),
            settings.options().region, ticket.crc32, provider = "libretro")
        val fingerprint = gameMetadataLookupFingerprint("libretro", gameMetadataFingerprint(game, query))
        assertTrue(library.saveLookupStatus(ticket, "libretro", fingerprint, "found", Long.MAX_VALUE))
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            requests.incrementAndGet()
            val found = chain.request().url.pathSegments.last() == "$verified.png"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (found) 200 else 404).message(if (found) "OK" else "Not Found")
                .body(if (found) imageBytes().toResponseBody("image/png".toMediaType()) else byteArrayOf().toResponseBody())
                .build()
        })
        try {
            assertTrue(withTimeout(5_000) { metadata.refresh(game, force = false) })
            assertTrue("Cached success and a local cover must not conceal a stale identity", requests.get() > 0)
            val corrected = library.metadata("one")!!
            assertEquals(verified, corrected.canonicalTitle)
            assertEquals("$platform|$verified", corrected.providerGameId)
            assertEquals("Verified Game", library.game("one")!!.title)
            assertEquals("$verified.png", corrected.coverUrl!!.toHttpUrl().pathSegments.last())
            assertNotNull(library.artworkPath("one", GameArtworkKind.COVER))
        } finally { metadata.closeForTests() }
    }

    @Test fun primaryOnlyLibretroQueryMissDoesNotSuppressTheNewOfficialMirror() = runBlocking {
        val verified = "Verified Game (Europe)"
        seed("one", verified = verified)
        val library = repository()
        val game = library.game("one")!!
        val ticket = library.metadataTicket("one")!!
        val settings = GameMetadataSettings(preferences, TokenStore(prefs, preferences))
        val query = gameMetadataQuery(game, null, settings.language(), settings.options().region,
            ticket.crc32, provider = "libretro")
        val legacyFingerprint = gameMetadataFingerprint(game, query)
        assertTrue(library.saveLookupStatus(ticket, "libretro", legacyFingerprint, "not_found", Long.MAX_VALUE))
        val requestedHosts = mutableListOf<String>()
        val metadata = metadataRepository(library, backdrops = false, interceptor = okhttp3.Interceptor { chain ->
            val host = chain.request().url.host
            requestedHosts += host
            val found = host == "raw.githubusercontent.com"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (found) 200 else 404).message(if (found) "OK" else "Not Found")
                .body(if (found) imageBytes().toResponseBody("image/png".toMediaType()) else byteArrayOf().toResponseBody())
                .build()
        })
        try {
            assertTrue(withTimeout(5_000) { metadata.refresh(game, force = false) })
            assertEquals(listOf("thumbnails.libretro.com", "raw.githubusercontent.com"), requestedHosts)
            assertEquals(verified, library.metadata("one")!!.canonicalTitle)
            assertEquals("thumbnails.libretro.com", library.metadata("one")!!.coverUrl!!.toHttpUrl().host)
            assertNotNull(library.artworkPath("one", GameArtworkKind.COVER))
            assertTrue(withTimeout(5_000) { metadata.refresh(library.game("one")!!, force = false) })
            assertEquals("The new cache still avoids repeated downloads", 2, requestedHosts.size)
        } finally { metadata.closeForTests() }
    }

    @Test fun primaryOnlyArtworkMissRetriesTheMirrorAndKeepsAManuallyLockedReference() = runBlocking {
        val verified = "Verified Game (Europe)"
        seed("one", verified = verified)
        val library = repository()
        val ticket = library.metadataTicket("one")!!
        val platform = "Nintendo - Super Nintendo Entertainment System"
        val reference = "https://thumbnails.libretro.com/$platform/Named_Boxarts/$verified.png".toHttpUrl().toString()
        val selected = GameMetadata(title = verified, canonicalTitle = verified, provider = "libretro",
            providerGameId = "$platform|$verified", coverUrl = reference,
            matchLocked = true, lockedFields = setOf("cover"))
        assertTrue(library.saveMetadata(ticket, selected, manual = true))
        val stored = library.metadata("one")!!
        val legacyFingerprint = gameMetadataDigest("image:cover:libretro:$reference")
        assertTrue(library.saveLookupStatus(ticket, "libretro", legacyFingerprint, "not_found", Long.MAX_VALUE))
        val requestedHosts = mutableListOf<String>()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            val host = chain.request().url.host
            requestedHosts += host
            val found = host == "raw.githubusercontent.com"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(if (found) 200 else 404).message(if (found) "OK" else "Not Found")
                .body(if (found) imageBytes().toResponseBody("image/png".toMediaType()) else byteArrayOf().toResponseBody())
                .build()
        })
        try {
            assertTrue(withTimeout(5_000) { metadata.ensureArtwork(library.game("one")!!, GameArtworkKind.COVER) })
            assertEquals(listOf("thumbnails.libretro.com", "raw.githubusercontent.com"), requestedHosts)
            assertEquals(stored, library.metadata("one"))
            assertNotNull(library.artworkPath("one", GameArtworkKind.COVER))
            assertTrue(library.artworkPinned("one", GameArtworkKind.COVER))
        } finally { metadata.closeForTests() }
    }

    @Test fun malformedLibretroCoverCanUseAValidSnapshotAndContinueTheMetadataBatch() = runBlocking {
        seed("a", title = "INTERNAL FIRST", verified = "First Game (Europe)")
        seed("b", title = "INTERNAL SECOND", verified = "Second Game (Europe)")
        val library = repository()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            val path = chain.request().url.pathSegments
            val invalidCover = path.last() == "First Game (Europe).png" && "Named_Boxarts" in path
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(if (invalidCover)
                    "<html>Not an image</html>".toResponseBody("text/html".toMediaType())
                    else imageBytes().toResponseBody("image/png".toMediaType())).build()
        })
        val progress = mutableListOf<Pair<Int, Int>>()
        try {
            withTimeout(5_000) { metadata.enrichFolder("snes", automatic = true) { done, total -> progress += done to total } }
            assertEquals(2 to 2, progress.last())
            assertEquals("First Game (Europe)", library.metadata("a")!!.canonicalTitle)
            assertTrue("Named_Boxarts" in library.metadata("a")!!.coverUrl!!.toHttpUrl().pathSegments)
            assertTrue("Named_Snaps" in library.metadata("a")!!.backdropUrl!!.toHttpUrl().pathSegments)
            assertEquals("Second Game (Europe)", library.metadata("b")!!.canonicalTitle)
            assertNull(library.artworkPath("a", GameArtworkKind.COVER))
            assertNotNull(library.artworkPath("a", GameArtworkKind.BACKDROP))
            assertNotNull(library.artworkPath("b", GameArtworkKind.COVER))
        } finally { metadata.closeForTests() }
    }

    @Test fun activeMetadataBatchPromotesFarFocusAndReordersTheNextRequestWithoutDoubleCounting() = runBlocking {
        val ids = (0 until 70).map { it.toString().padStart(3, '0') }
        ids.forEach { seed(it, verified = "Game $it (Europe)") }
        seed("foreign", folder = "root", system = "gba", filename = "foreign.gba", verified = "Foreign Game (USA)")
        val library = repository()
        val priorities = java.util.concurrent.atomic.AtomicReference(listOf("foreign", "069", "068"))
        val requested = mutableListOf<String>()
        val metadata = metadataRepository(library, backdrops = false, interceptor = okhttp3.Interceptor { chain ->
            val name = chain.request().url.pathSegments.last()
            requested += name
            if (name == "Game 069 (Europe).png") priorities.set(listOf("067", "068"))
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(imageBytes().toResponseBody("image/png".toMediaType())).build()
        })
        val progress = mutableListOf<Pair<Int, Int>>()
        try {
            withTimeout(15_000) {
                metadata.enrichFolder("snes", prioritizedFileIds = priorities::get) { done, total ->
                    progress += done to total
                }
            }
            assertEquals(listOf("069", "067", "068", "000").map { "Game $it (Europe).png" }, requested.take(4))
            assertEquals(ids.map { "Game $it (Europe).png" }.toSet(), requested.toSet())
            assertEquals("The sequential cursor must not download promoted cards again", ids.size, requested.size)
            assertEquals(0 to 70, progress.first())
            assertEquals(70 to 70, progress.last())
            assertNull("A visible game in another folder is never enriched by this batch", library.metadata("foreign"))
        } finally { metadata.closeForTests() }
    }

    @Test fun promotedFolderLookupUsesMembershipEvenWhenAChildOwnsTheDisplayRow() {
        seed("overlap", folder = "root")
        seed("overlap", folder = "snes")
        seed("child-only", folder = "snes")
        val library = repository()
        assertEquals("snes", library.folderGame("root", "overlap")!!.folderId)
        assertEquals("snes", library.folderGame("snes", "overlap")!!.folderId)
        assertNull(library.folderGame("root", "child-only"))
        assertNull(library.folderGame("snes", "overlap", afterFileId = "overlap"))
        assertNull(library.folderGame("removed", "overlap"))
    }

    @Test fun invalidMetadataForOneRomReportsAPartialBatchAndContinuesTheOtherRoms() = runBlocking {
        val brokenName = "Broken Game (Europe)"
        val validName = "Valid Game (Europe)"
        seed("99-broken", title = "INTERNAL BROKEN", verified = brokenName)
        seed("01-valid", title = "INTERNAL VALID", verified = validName)
        val library = repository()
        val requestedNames = mutableListOf<String>()
        var brokenAttemptsBeforeValid = 0
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            val name = chain.request().url.pathSegments.last()
            if (name == "$validName.png") brokenAttemptsBeforeValid = requestedNames.count { it == "$brokenName.png" }
            requestedNames += name
            val bytes = if (name == "$brokenName.png") "invalid PNG".toByteArray() else imageBytes()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(bytes.toResponseBody("image/png".toMediaType())).build()
        })
        val progress = mutableListOf<Pair<Int, Int>>()
        try {
            val error = runCatching { withTimeout(5_000) {
                metadata.enrichFolder("snes", automatic = true,
                    prioritizedFileIds = { listOf("99-broken") }) { done, total -> progress += done to total }
            } }.exceptionOrNull()
            assertTrue(error is GameMetadataBatchException)
            val partial = error as GameMetadataBatchException
            assertEquals(1, partial.failedGames)
            assertEquals(2, partial.processedGames)
            assertTrue(partial.firstFailure is GameArtworkValidationException)
            assertEquals(2 to 2, progress.last())
            assertEquals("$brokenName.png", requestedNames.first())
            assertTrue(brokenAttemptsBeforeValid > 0)
            assertEquals("The promoted failure is not retried when its normal cursor row arrives",
                brokenAttemptsBeforeValid, requestedNames.count { it == "$brokenName.png" })
            assertEquals("Broken Game", library.game("99-broken")!!.title)
            assertNull(library.metadata("99-broken"))
            assertNull(library.artworkPath("99-broken", GameArtworkKind.COVER))
            assertEquals(validName, library.metadata("01-valid")!!.canonicalTitle)
            assertNotNull(library.artworkPath("01-valid", GameArtworkKind.COVER))
            val previousRequests = requestedNames.size
            val retry = runCatching { withTimeout(5_000) {
                metadata.refresh(library.game("99-broken")!!, force = false)
            } }.exceptionOrNull()
            assertTrue(retry is GameArtworkValidationException)
            assertTrue("A failed ROM remains retryable instead of being cached as missing", requestedNames.size > previousRequests)
        } finally { metadata.closeForTests() }
    }

    @Test fun metadataBatchStillStopsImmediatelyForProviderRateLimits() = runBlocking {
        val firstName = "First Game (Europe)"
        seed("00-first", verified = firstName)
        seed("01-second", verified = "Second Game (Europe)")
        val library = repository()
        val requestedNames = mutableListOf<String>()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            requestedNames += chain.request().url.pathSegments.last()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(429).message("Too Many Requests").body(byteArrayOf().toResponseBody()).build()
        })
        try {
            val error = runCatching { withTimeout(5_000) { metadata.enrichFolder("snes", automatic = true) } }
                .exceptionOrNull()
            assertTrue(error is GameMetadataProviderException)
            assertEquals(GameMetadataFailure.RATE_LIMIT, (error as GameMetadataProviderException).kind)
            assertEquals(listOf("$firstName.png"), requestedNames)
            assertNull(library.metadata("01-second"))
        } finally { metadata.closeForTests() }
    }

    @Test fun metadataBatchCancellationKeepsCompletedWorkAndDoesNotAttemptLaterRoms() = runBlocking {
        val firstName = "First Game (Europe)"
        val secondName = "Second Game (Europe)"
        seed("00-first", verified = firstName)
        seed("01-second", verified = secondName)
        seed("02-third", verified = "Third Game (Europe)")
        val library = repository()
        val requestedNames = mutableListOf<String>()
        val pending = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val metadata = metadataRepository(library, backdrops = false, interceptor = okhttp3.Interceptor { chain ->
            val name = chain.request().url.pathSegments.last()
            requestedNames += name
            if (name == "$secondName.png") {
                pending.complete(Unit)
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            }
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(imageBytes().toResponseBody("image/png".toMediaType())).build()
        })
        val task = launch { metadata.enrichFolder("snes", automatic = true) }
        try {
            withTimeout(5_000) { pending.await() }
            task.cancel()
            release.countDown()
            withTimeout(5_000) { task.join() }
            assertTrue(task.isCancelled)
            assertEquals(listOf("$firstName.png", "$secondName.png"), requestedNames)
            assertNotNull(library.metadata("00-first"))
            assertNotNull(library.artworkPath("00-first", GameArtworkKind.COVER))
            assertNull(library.metadata("01-second"))
            assertNull(library.metadata("02-third"))
        } finally { release.countDown(); task.cancelAndJoin(); metadata.closeForTests() }
    }

    @Test fun rejectedImagesInOneCompatibleNamespaceDoNotBlockTheVerifiedNameInAnother() = runBlocking {
        val verified = "Color Game (World)"
        seed("color", folder = "root", system = "gb", filename = "opaque.zip", verified = verified)
        val library = repository()
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val metadata = metadataRepository(library, backdrops = false, interceptor = okhttp3.Interceptor { chain ->
            requests.incrementAndGet()
            val valid = chain.request().url.pathSegments.first() == "Nintendo - Game Boy Color"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(if (valid) imageBytes().toResponseBody("image/png".toMediaType())
                    else "invalid image".toResponseBody("image/png".toMediaType())).build()
        })
        try {
            assertTrue(withTimeout(5_000) { metadata.refresh(library.game("color")!!) })
            assertEquals(4, requests.get())
            assertEquals("Nintendo - Game Boy Color|$verified", library.metadata("color")!!.providerGameId)
            assertEquals("Color Game", library.game("color")!!.title)
            assertNotNull(library.artworkPath("color", GameArtworkKind.COVER))
        } finally { metadata.closeForTests() }
    }

    @Test fun entirelyInvalidArtworkRemainsAnErrorAndIsNeverCachedAsAMissingGame() = runBlocking {
        seed("one", verified = "Verified Game (Europe)")
        val library = repository()
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            requests.incrementAndGet()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body("<html>Not an image</html>".toResponseBody("text/html".toMediaType())).build()
        })
        try {
            repeat(2) { attempt ->
                val error = runCatching { withTimeout(5_000) { metadata.refresh(library.game("one")!!) } }.exceptionOrNull()
                assertTrue(error is GameMetadataProviderException)
                assertEquals(GameMetadataFailure.INVALID_RESPONSE, (error as GameMetadataProviderException).kind)
                assertEquals((attempt + 1) * 6, requests.get())
            }
            assertNull(library.metadata("one"))
            assertNull(library.artworkPath("one", GameArtworkKind.COVER))
            assertEquals("Verified Game", library.game("one")!!.title)
        } finally { metadata.closeForTests() }
    }

    @Test fun artworkRateLimitStillStopsWithoutTryingAlternativeImages() = runBlocking {
        seed("one", verified = "Verified Game (Europe)")
        val library = repository()
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            requests.incrementAndGet()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(429).message("Too Many Requests").body(byteArrayOf().toResponseBody()).build()
        })
        try {
            val error = runCatching { withTimeout(5_000) { metadata.refresh(library.game("one")!!) } }.exceptionOrNull()
            assertTrue(error is GameMetadataProviderException)
            assertEquals(GameMetadataFailure.RATE_LIMIT, (error as GameMetadataProviderException).kind)
            assertEquals(1, requests.get())
            assertNull(library.metadata("one"))
        } finally { metadata.closeForTests() }
    }

    @Test fun rejectedArtworkDimensionsKeepTheirTypedFailureAfterTryingAlternatives() = runBlocking {
        seed("one", verified = "Verified Game (Europe)")
        val library = repository()
        val bitmap = android.graphics.Bitmap.createBitmap(8193, 1, android.graphics.Bitmap.Config.ARGB_8888)
        val image = java.io.ByteArrayOutputStream().use { output ->
            try {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally { bitmap.recycle() }
        }
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            requests.incrementAndGet()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(image.toResponseBody("image/png; charset=binary".toMediaType())).build()
        })
        try {
            val error = runCatching { withTimeout(5_000) { metadata.refresh(library.game("one")!!) } }.exceptionOrNull()
            assertTrue(error is GameArtworkValidationException)
            assertEquals(GameArtworkFailure.DIMENSIONS, (error as GameArtworkValidationException).kind)
            assertEquals(context.getString(R.string.game_error_artwork_dimensions),
                gameOperationError(context, error, R.string.game_error_provider_response))
            assertEquals(3, requests.get())
            assertNull(library.metadata("one"))
            assertTrue(File(context.cacheDir, "game_artwork_staging").listFiles().orEmpty().isEmpty())
        } finally { metadata.closeForTests() }
    }

    @Test fun restoredOverridesBeatDatabaseFavoritesAndKeepTheNewestPlayTime() {
        seed("one", favorite = true, played = 50, manual = "Local title", verified = "DAT title")
        preferences.gameLibraryOverrides = listOf(GamePortableState("nas", "Games/SNES/one.sfc",
            title = "Imported title", favorite = false, lastPlayed = 20))
        val library = repository()
        assertTrue(library.games(GameLibraryQuery(section = "favorites")).isEmpty())
        assertEquals("Imported title", library.game("one")!!.title)
        assertEquals(50L, library.game("one")!!.lastPlayed)
        preferences.gameLibraryOverrides = listOf(GamePortableState("nas", "Games/SNES/one.sfc",
            title = "New imported title", favorite = true, lastPlayed = 70))
        assertEquals("New imported title", library.games(GameLibraryQuery(section = "favorites")).single().title)
        assertEquals(70L, library.game("one")!!.lastPlayed)
        library.setFavorite("one", false)
        assertEquals("New imported title", preferences.gameLibraryOverrides.single().title)
        assertEquals(70L, preferences.gameLibraryOverrides.single().lastPlayed)
        library.setCustomTitle("one", "Renamed")
        assertFalse(library.game("one")!!.favorite)
        assertEquals(70L, library.game("one")!!.lastPlayed)
    }

    @Test fun titleEditsAndRemovingTheDeepestAssignmentRefreshExistingAndReopenedRepositories() {
        seed("same", folder = "root", title = "Parent")
        seed("same", title = "Child")
        val library = repository()
        assertEquals("Child", library.game("same")!!.title)
        library.setCustomTitle("same", "My name")
        library.setFavorite("same", true)
        assertEquals("My name", library.games(GameLibraryQuery(search = "MY NAME")).single().title)
        assertTrue(preferences.gameLibraryOverrides.single().favorite)
        library.removeFolder("snes")
        assertEquals("root", library.game("same")!!.folderId)
        assertEquals("My name", repository().game("same")!!.title)
        assertTrue(repository().games(GameLibraryQuery(section = "favorites")).single().favorite)
    }

    @Test fun warmReopenAndRepeatedQueriesDoNotRebuildOrWriteTheDisplayProjection() {
        seed("one")
        repository().games()
        raw().use { db ->
            db.execSQL("CREATE TABLE projection_writes(count INTEGER NOT NULL)")
            db.execSQL("INSERT INTO projection_writes VALUES(0)")
            db.execSQL("CREATE TRIGGER watch_projection AFTER INSERT ON game_query BEGIN UPDATE projection_writes SET count=count+1; END")
        }
        val reopened = repository()
        repeat(3) {
            assertEquals(1, reopened.games(GameLibraryQuery(section = "snes", search = "one")).size)
        }
        raw().use { db -> db.rawQuery("SELECT count FROM projection_writes", null).use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        } }
    }

    @Test fun legacyUtf8ProjectionSignatureRebuildsOnceWithoutReadingTheRomSource() {
        seed("one", verified = "DAT title", favorite = true)
        val initial = repository()
        initial.setCustomTitle("one", "My title")
        assertEquals("My title", initial.game("one")!!.title)
        val fields = listOf("11", prefs.getString("game_library_folders", "[]").orEmpty(),
            prefs.getString("game_library_overrides", "[]").orEmpty(),
            prefs.getString("file_playback_scopes", "{}").orEmpty()) +
            files.sources().map { it.id }.distinct().sorted()
        val legacyBytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(legacyBytes).use { output ->
            fields.forEach { field ->
                val bytes = field.toByteArray(Charsets.UTF_8)
                output.writeInt(bytes.size)
                output.write(bytes)
            }
        }
        val legacySignature = java.security.MessageDigest.getInstance("SHA-256")
            .digest(legacyBytes.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        val expected = gameQueryDigest(listOf(GameLibraryQueryIndex.POLICY_VERSION.toString()) + fields.drop(1))
        assertNotEquals(legacySignature, expected)
        raw().use { db ->
            GameLibraryQueryIndex.signature(db, legacySignature)
            db.execSQL("UPDATE game_query SET title_auto='Stale projection',projection_stamp='old'")
            db.execSQL("CREATE TABLE projection_writes(count INTEGER NOT NULL)")
            db.execSQL("INSERT INTO projection_writes VALUES(0)")
            db.execSQL("CREATE TRIGGER watch_projection AFTER INSERT ON game_query BEGIN UPDATE projection_writes SET count=count+1; END")
        }
        repeat(2) {
            val reopened = repository()
            val game = reopened.games(GameLibraryQuery(section = "favorites")).single()
            assertEquals("My title", game.title)
            assertTrue(game.favorite)
        }
        raw().use { db ->
            assertEquals(expected, GameLibraryQueryIndex.signature(db))
            db.rawQuery("SELECT count FROM projection_writes", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
            }
        }
    }

    @Test fun importedAssignmentChangesAndRemovedSourcesHideCachedRowsWithoutRescanning() {
        seed("one")
        val library = repository()
        assertEquals(1, library.games().size)
        preferences.gameLibraryFolders = listOf(child.copy(systemId = "gba"))
        assertTrue(library.games().isEmpty())
        preferences.gameLibraryFolders = listOf(child)
        assertEquals(1, library.games().size)
        preferences.fileSources = emptyList()
        assertTrue(library.games().isEmpty())
    }

    @Test fun versionFiveMigrationPreservesCatalogAndAddsMetadataWithoutRequiringAScan() {
        seed("one", verified = "DAT title", favorite = true)
        raw().use { db ->
            db.execSQL("""CREATE TABLE game_query (
                file_id TEXT NOT NULL PRIMARY KEY,folder_id TEXT NOT NULL,system_id TEXT NOT NULL,
                favorite INTEGER NOT NULL,last_played INTEGER NOT NULL,custom_title TEXT,folder_depth INTEGER NOT NULL,
                title_auto TEXT NOT NULL,title_internal TEXT NOT NULL,title_filename TEXT NOT NULL,
                sort_auto BLOB NOT NULL,sort_internal BLOB NOT NULL,sort_filename BLOB NOT NULL,sort_system BLOB NOT NULL,
                search_auto TEXT NOT NULL,search_internal TEXT NOT NULL,search_filename TEXT NOT NULL,
                search_filename_raw TEXT NOT NULL,projection_stamp TEXT NOT NULL)""")
            db.execSQL("CREATE TABLE game_query_metadata(id INTEGER NOT NULL PRIMARY KEY,signature TEXT NOT NULL)")
            db.version = 5
        }
        val library = repository()
        assertEquals("DAT title", library.game("one")!!.title)
        assertTrue(library.game("one")!!.favorite)
        val ticket = library.metadataTicket("one")!!
        assertEquals("12345678", ticket.crc32)
        assertTrue(library.saveMetadata(ticket, GameMetadata(title = "Online title", summary = "Full description", year = 1995)))
        assertEquals("Online title", library.game("one")!!.title)
        assertEquals(1995, library.game("one")!!.metadataYear)
        assertEquals("Full description", library.metadata("one")!!.summary)
        raw().use { assertEquals(14, it.version) }
    }

    @Test fun metadataLocksAndCanonicalIdentitySurviveTitleAndFavoriteEdits() {
        seed("one", verified = "DAT title")
        val library = repository()
        val ticket = library.metadataTicket("one")!!
        val selected = GameMetadata(title = "Selected", summary = "My description", provider = "libretro",
            providerGameId = "snes/Original (Europe)", canonicalTitle = "Original (Europe)",
            coverUrl = "https://example.invalid/selected.png", artworkProviders = mapOf("cover" to "screenscraper"),
            lockedFields = setOf("summary", "cover"))
        assertTrue(library.saveMetadata(ticket, selected, manual = true))
        assertTrue(library.saveMetadata(ticket, selected.copy(title = "New online title", summary = "Replacement",
            coverUrl = "https://example.invalid/automatic.png", artworkProviders = emptyMap(), lockedFields = emptySet())))
        library.setCustomTitle("one", "My short name")
        library.setFavorite("one", true)
        assertEquals("My short name", library.game("one")!!.title)
        assertEquals("My description", library.metadata("one")!!.summary)
        assertEquals("Original (Europe)", library.metadata("one")!!.canonicalTitle)
        assertEquals("https://example.invalid/selected.png", library.metadata("one")!!.coverUrl)
        assertEquals("screenscraper", library.metadata("one")!!.artworkProviders["cover"])
        assertEquals("Original (Europe)", preferences.gameLibraryOverrides.single().metadata!!.canonicalTitle)
    }

    private fun imageBytes(): ByteArray = Base64.getDecoder().decode(
        // Valid 4×3 RGB PNG, independently decoded and checked for all PNG chunk CRCs.
        "iVBORw0KGgoAAAANSUhEUgAAAAQAAAADCAIAAAA7ljmRAAAAFElEQVR4nGPUSljAAANMDEgAhQMAKzgBMKX6+B0AAAAASUVORK5CYII=")

    @Test fun stagedCoverGeometryPersistsAndOverridesRegionalFallbackAcrossReopen() {
        seed("one")
        val library = repository()
        val ticket = library.metadataTicket("one")!!
        assertTrue(library.saveMetadata(ticket, GameMetadata(region = "jp", provider = "libretro",
            providerGameId = "Nintendo - Super Nintendo Entertainment System|Chosen (Japan)")))
        val staged = library.artworkFiles.stage(imageBytes().inputStream())
        assertEquals(4, staged.width)
        assertEquals(3, staged.height)
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER, staged, pinned = true))
        val game = repository().game("one")!!
        assertEquals(4, game.coverWidth)
        assertEquals(3, game.coverHeight)
        assertEquals("jp", game.metadataRegion)
        assertEquals("Nintendo - Super Nintendo Entertainment System", game.metadataPlatform)
        assertEquals(4f / 3f, game.coverAspectRatio, 0f)
        raw().use { db -> db.rawQuery("SELECT geometry_checked FROM game_artwork", null).use {
            assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0))
        } }
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER, null, pinned = true))
        assertNull(library.game("one")!!.coverWidth)
        assertNull(library.game("one")!!.coverHeight)
        assertEquals(0.55f, library.game("one")!!.coverAspectRatio, 0f)
    }

    private fun createVersionSixMetadataSchema(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE game_query (
            file_id TEXT NOT NULL PRIMARY KEY,folder_id TEXT NOT NULL,system_id TEXT NOT NULL,
            favorite INTEGER NOT NULL,last_played INTEGER NOT NULL,custom_title TEXT,folder_depth INTEGER NOT NULL,
            title_auto TEXT NOT NULL,title_internal TEXT NOT NULL,title_filename TEXT NOT NULL,
            sort_auto BLOB NOT NULL,sort_internal BLOB NOT NULL,sort_filename BLOB NOT NULL,sort_system BLOB NOT NULL,
            search_auto TEXT NOT NULL,search_internal TEXT NOT NULL,search_filename TEXT NOT NULL,
            search_filename_raw TEXT NOT NULL,projection_stamp TEXT NOT NULL,
            metadata_title TEXT,metadata_year INTEGER,cover_path TEXT,backdrop_path TEXT)""")
        db.execSQL("CREATE TABLE game_query_metadata(id INTEGER NOT NULL PRIMARY KEY,signature TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE game_metadata(file_id TEXT NOT NULL PRIMARY KEY,title TEXT,year INTEGER,
            payload TEXT NOT NULL,updated_at INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE game_artwork(file_id TEXT NOT NULL,kind TEXT NOT NULL,path TEXT NOT NULL,
            bytes INTEGER NOT NULL,pinned INTEGER NOT NULL DEFAULT 0,updated_at INTEGER NOT NULL,PRIMARY KEY(file_id,kind))""")
        db.execSQL("""CREATE TABLE game_metadata_checks(file_id TEXT NOT NULL,provider TEXT NOT NULL,
            fingerprint TEXT NOT NULL,status TEXT NOT NULL,expires_at INTEGER NOT NULL,PRIMARY KEY(file_id,provider,fingerprint))""")
        db.execSQL("""CREATE TABLE game_metadata_guards(file_id TEXT NOT NULL PRIMARY KEY,
            fingerprint TEXT NOT NULL,epoch TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE game_folder_scopes(folder_id TEXT NOT NULL PRIMARY KEY,source_id TEXT NOT NULL,
            path TEXT NOT NULL,source_scope TEXT NOT NULL)""")
        db.version = 6
    }

    @Test fun versionSixUpgradeBackfillsOnlyLocalImageHeadersAndProjectsExistingMetadataOnce() = runBlocking {
        seed("one", favorite = true, played = 1234)
        val artwork = GameArtworkFiles(context)
        val staged = artwork.stage(imageBytes().inputStream())
        val path = artwork.commit("one", GameArtworkKind.COVER, staged)
        val metadata = GameMetadata(title = "Chosen", region = "jp", provider = "libretro",
            providerGameId = "Nintendo - Super Nintendo Entertainment System|Chosen (Japan)",
            lockedFields = setOf("title", "cover"))
        raw().use { db ->
            createVersionSixMetadataSchema(db)
            db.execSQL("INSERT INTO game_metadata VALUES(?,?,?,?,?)", arrayOf<Any?>("one", metadata.title, null,
                Json.encodeToString(GameMetadata.serializer(), metadata), 1L))
            db.execSQL("INSERT INTO game_artwork VALUES(?,?,?,?,?,?)", arrayOf<Any>("one", "cover", path, staged.bytes, 1, 1L))
        }
        val library = repository()
        assertNull(library.game("one")!!.coverWidth) // Schema opening does not decode a bitmap.
        assertNull(library.game("one")!!.metadataRegion)
        assertEquals(1, library.backfillCoverGeometry())
        val upgraded = library.game("one")!!
        assertEquals(4, upgraded.coverWidth)
        assertEquals(3, upgraded.coverHeight)
        assertEquals("jp", upgraded.metadataRegion)
        assertEquals(4f / 3f, upgraded.coverAspectRatio, 0f)
        assertEquals(1234L, upgraded.lastPlayed)
        assertTrue(upgraded.favorite)
        assertEquals(metadata, library.metadata("one"))
        assertEquals(path, upgraded.coverPath)
        assertTrue(library.artworkPinned("one", GameArtworkKind.COVER))
        val revision = library.revisions.value
        assertEquals(0, library.backfillCoverGeometry { error("An already checked cover must not be reopened") })
        assertEquals(revision, library.revisions.value)
        raw().use { assertEquals(14, it.version) }
    }

    private fun pendingGeometry(fileId: String) = raw().use { db ->
        db.execSQL("UPDATE game_artwork SET image_width=NULL,image_height=NULL,geometry_checked=0 WHERE file_id=?",
            arrayOf(fileId))
    }

    private fun pendingGeometryLibrary(count: Int, withMetadata: Boolean = false): GameLibraryRepository {
        repeat(count) { seed("geometry-$it") }
        val metadata = GameMetadata(region = "jp", provider = "libretro",
            providerGameId = "Nintendo - Super Nintendo Entertainment System|Chosen (Japan)")
        raw().use { db ->
            createVersionSixMetadataSchema(db)
            db.beginTransaction()
            try {
                repeat(count) { index ->
                    val id = "geometry-$index"
                    // These tests supply header bounds through the seam, without bitmap IO.
                    val path = File(context.cacheDir, "$id.png").absolutePath
                    db.execSQL("INSERT INTO game_artwork VALUES(?,?,?,?,?,?)",
                        arrayOf<Any>(id, "cover", path, 1L, 0, 1L))
                    if (withMetadata) db.execSQL("INSERT INTO game_metadata VALUES(?,?,?,?,?)",
                        arrayOf<Any?>(id, null, null,
                            Json.encodeToString(GameMetadata.serializer(), metadata), 1L))
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        return repository().also { assertEquals(count, it.games().size) }
    }

    @Test fun backfillCoalescesMetadataAndGeometryBatchesWithoutSuppressingUserEdits() = runBlocking {
        val library = pendingGeometryLibrary(65, withMetadata = true)
        val revision = library.revisions.value
        var readCount = 0
        assertEquals(65, library.backfillCoverGeometry(monotonicNanos = { 0L }) {
            readCount++
            // All metadata batches, and any previous cover batches, have committed quietly.
            assertEquals(revision + if (readCount > 33) 1 else 0, library.revisions.value)
            if (readCount == 33) {
                assertTrue(library.saveMetadata(library.metadataTicket("geometry-0")!!,
                    GameMetadata(title = "User edit", region = "us")))
                assertEquals(revision + 1, library.revisions.value)
            }
            4 to 3
        })
        assertEquals(65, readCount)
        assertEquals(revision + 2, library.revisions.value) // User edit + final maintenance flush.
        assertEquals("User edit", library.game("geometry-0")!!.metadataTitle)
        assertEquals("jp", library.game("geometry-64")!!.metadataRegion)
        assertTrue(library.games().all { it.coverWidth == 4 && it.coverHeight == 3 })
    }

    @Test fun backfillPublishesAtMostEvery500MillisecondsAndFlushesTheFinalBatch() = runBlocking {
        val library = pendingGeometryLibrary(97)
        val revision = library.revisions.value
        var now = 0L
        var readCount = 0
        assertEquals(97, library.backfillCoverGeometry(monotonicNanos = { now }) {
            readCount++
            when (readCount) {
                33 -> {
                    assertEquals(revision, library.revisions.value)
                    now = 499_999_999L
                }
                65 -> {
                    assertEquals(revision, library.revisions.value)
                    now = 500_000_000L
                }
                97 -> {
                    assertEquals(revision + 1, library.revisions.value)
                    now = 500_000_001L
                }
            }
            4 to 3
        })
        assertEquals(revision + 2, library.revisions.value)
    }

    @Test fun cancellationFlushesPreviouslyCommittedGeometryAndLeavesThePendingBatchForResume() = runBlocking {
        val library = pendingGeometryLibrary(33)
        val revision = library.revisions.value
        val entered = CompletableDeferred<Unit>()
        var readCount = 0
        val task = launch {
            library.backfillCoverGeometry(monotonicNanos = { 0L }) {
                if (++readCount == 33) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                4 to 3
            }
        }
        withTimeout(5_000) { entered.await() }
        assertEquals(revision, library.revisions.value)
        task.cancelAndJoin()
        assertEquals(revision + 1, library.revisions.value)
        assertEquals(32, library.games().count { it.coverWidth == 4 && it.coverHeight == 3 })
        assertEquals(1, library.backfillCoverGeometry(monotonicNanos = { 0L }) { 4 to 3 })
        assertEquals(revision + 2, library.revisions.value)
    }

    @Test fun failedHeaderReadFlushesPreviouslyCommittedGeometryWithoutPublishingAnIncompleteBatch() = runBlocking {
        val library = pendingGeometryLibrary(33)
        val revision = library.revisions.value
        var readCount = 0
        val failure = IllegalStateException("Header reader failed")
        val result = runCatching {
            library.backfillCoverGeometry(monotonicNanos = { 0L }) {
                if (++readCount == 33) throw failure
                4 to 3
            }
        }
        // Coroutine stacktrace recovery may copy the exception across the IO boundary.
        val thrown = result.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
        assertEquals(failure.message, thrown?.message)
        assertEquals(revision + 1, library.revisions.value)
        assertEquals(32, library.games().count { it.coverWidth == 4 && it.coverHeight == 3 })
        assertEquals(1, library.backfillCoverGeometry(monotonicNanos = { 0L }) { 4 to 3 })
        assertEquals(revision + 2, library.revisions.value)
    }

    @Test fun backfillCannotResurrectARemovedGame() = runBlocking {
        seed("remove")
        val library = repository()
        assertTrue(library.setArtwork(library.metadataTicket("remove")!!, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()), pinned = true))
        val oldPath = library.game("remove")!!.coverPath!!
        pendingGeometry("remove")
        assertEquals(0, library.backfillCoverGeometry { path ->
            assertEquals(oldPath, path)
            // Simulate a concurrent source removal; normal reconciliation owns deletion.
            preferences.fileSources = emptyList()
            library.reconcile()
            2 to 8
        })
        assertTrue(library.games().isEmpty())
        assertNull(library.game("remove"))
        assertNull(library.artworkPath("remove", GameArtworkKind.COVER))
        assertFalse(File(oldPath).exists())
        raw().use { db -> db.rawQuery("SELECT COUNT(*) FROM game_artwork", null).use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        } }
    }

    @Test fun replacingOneCoverDuringBackfillKeepsItsNewBoundsAndPath() = runBlocking {
        seed("one")
        val library = repository()
        val ticket = library.metadataTicket("one")!!
        library.setArtwork(ticket, GameArtworkKind.COVER, library.artworkFiles.stage(imageBytes().inputStream()), pinned = true)
        val old = library.game("one")!!.coverPath
        pendingGeometry("one")
        assertEquals(0, library.backfillCoverGeometry {
            library.setArtwork(ticket, GameArtworkKind.COVER, library.artworkFiles.stage(imageBytes().inputStream()), pinned = true)
            2 to 9
        })
        val current = library.game("one")!!
        assertNotEquals(old, current.coverPath)
        assertEquals(4, current.coverWidth)
        assertEquals(3, current.coverHeight)
    }

    @Test fun cancellationDoesNotMarkUnmeasuredImagesAndNextMaintenanceResumes() = runBlocking {
        seed("one")
        val library = repository()
        library.setArtwork(library.metadataTicket("one")!!, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()))
        pendingGeometry("one")
        val entered = CompletableDeferred<Unit>()
        val task = launch { library.backfillCoverGeometry { entered.complete(Unit); awaitCancellation() } }
        withTimeout(5_000) { entered.await() }
        task.cancelAndJoin()
        raw().use { db -> db.rawQuery("SELECT geometry_checked FROM game_artwork", null).use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        } }
        assertEquals(1, library.backfillCoverGeometry())
        assertEquals(4f / 3f, library.game("one")!!.coverAspectRatio, 0f)
    }

    @Test fun missingOrCorruptLegacyImagesAreCheckedOnlyOnceAndUseAStableFallback() = runBlocking {
        seed("missing")
        seed("corrupt")
        val library = repository()
        for (id in listOf("missing", "corrupt")) {
            library.setArtwork(library.metadataTicket(id)!!, GameArtworkKind.COVER,
                library.artworkFiles.stage(imageBytes().inputStream()))
            val image = File(library.game(id)!!.coverPath!!)
            if (id == "missing") image.delete() else image.writeText("invalid image")
            pendingGeometry(id)
        }
        assertEquals(2, library.backfillCoverGeometry())
        for (id in listOf("missing", "corrupt")) {
            assertNull(library.game(id)!!.coverWidth)
            assertNull(library.game(id)!!.coverHeight)
            assertEquals(1.4f, library.game(id)!!.coverAspectRatio, 0f)
        }
        assertEquals(0, library.backfillCoverGeometry { error("Failed images are not retried per query") })
    }

    @Test fun portableMetadataProjectsRegionAndGroupedPlatformWithoutReadingArtwork() {
        seed("color", folder = "root", system = "gb", filename = "Game.zip")
        preferences.gameLibraryOverrides = listOf(GamePortableState("nas", "Games/SNES/Game.zip",
            metadata = GameMetadata(title = "Color game", region = "jp", provider = "libretro",
                providerGameId = "Nintendo - Game Boy Color|Color game (Japan)")))
        val game = repository().game("color")!!
        assertEquals("jp", game.metadataRegion)
        assertEquals("Nintendo - Game Boy Color", game.metadataPlatform)
        assertEquals("gbc", GameCoverFormats.platformId(game.systemId, game.filename, game.metadataPlatform))
        assertNull(game.coverWidth)
        assertEquals(0.8f, game.coverAspectRatio, 0f)
    }

    @Test fun nativeArtworkDecoderReadsMimeBoundsAndPixelsFromTheValidatedFixture() {
        // Artwork staging uses a .part suffix, so detection must inspect the actual bytes.
        val file = File(context.cacheDir, "native-artwork-fixture.part").apply { writeBytes(imageBytes()) }
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            assertNull(BitmapFactory.decodeFile(file.absolutePath, bounds))
            assertEquals("image/png", bounds.outMimeType)
            assertEquals(4, bounds.outWidth)
            assertEquals(3, bounds.outHeight)
            val decoded = BitmapFactory.decodeFile(file.absolutePath)
            assertNotNull(decoded)
            try {
                assertEquals(4, decoded!!.width)
                assertEquals(3, decoded.height)
                assertEquals(0xff2a60a0.toInt(), decoded.getPixel(0, 0))
            } finally { decoded?.recycle() }
        } finally { file.delete() }
    }

    @Test fun removingOneOverlapPreservesTheOtherButTheLastRemovalPurgesAllOwnedData() {
        seed("same", folder = "root")
        seed("same")
        val library = repository()
        val ticket = library.metadataTicket("same")!!
        assertTrue(library.saveMetadata(ticket, GameMetadata(title = "Chosen"), manual = true))
        assertTrue(library.saveLookupStatus(ticket, "libretro", "query", "found", Long.MAX_VALUE))
        val original = File(context.cacheDir, "original-cover.png").apply { writeBytes(imageBytes()) }
        val staged = original.inputStream().use(library.artworkFiles::stage)
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER, staged, pinned = true))
        val owned = File(library.game("same")!!.coverPath!!)
        assertTrue(owned.isFile)

        library.removeFolder("snes")
        assertEquals("root", library.game("same")!!.folderId)
        assertEquals("Chosen", library.metadata("same")!!.title)
        assertTrue(owned.isFile)
        assertFalse(library.saveMetadata(ticket, GameMetadata(title = "Late removed-folder result")))

        library.removeFolder("root")
        assertNull(library.game("same"))
        assertNull(library.metadata("same"))
        assertFalse(owned.exists())
        assertTrue(original.isFile)
        assertTrue(preferences.gameLibraryOverrides.isEmpty())
        for (table in listOf("game_entries", "game_query", "game_metadata", "game_artwork", "game_metadata_checks", "game_metadata_guards")) {
            raw().use { db -> db.rawQuery("SELECT COUNT(*) FROM $table", null).use { rows ->
                assertTrue(rows.moveToFirst()); assertEquals(table, 0, rows.getInt(0))
            } }
        }
    }

    @Test fun failedIndexRepairKeepsPreviousSqlRevisionAndRetiresObservedRemoval() {
        seed("shared", folder = "root")
        seed("shared")
        seed("child-only")
        val library = repository()
        val before = library.games()
        val signature = raw().use { GameLibraryQueryIndex.signature(it) }
        val origin = library.folderToken("snes")!!
        raw().use {
            it.execSQL("""CREATE TRIGGER reject_query_rebuild BEFORE INSERT ON game_query
                BEGIN SELECT RAISE(ABORT, 'test rebuild failure'); END""")
        }
        try {
            preferences.gameLibraryFolders = listOf(root)
            assertThrows(android.database.sqlite.SQLiteException::class.java) { library.reconcile() }
            raw().use { db ->
                assertEquals(signature, GameLibraryQueryIndex.signature(db))
                db.rawQuery("SELECT COUNT(*) FROM game_entries", null).use {
                    assertTrue(it.moveToFirst()); assertEquals(3, it.getInt(0))
                }
                db.rawQuery("SELECT COUNT(*) FROM game_query", null).use {
                    assertTrue(it.moveToFirst()); assertEquals(2, it.getInt(0))
                }
            }
        } finally {
            raw().use { it.execSQL("DROP TRIGGER reject_query_rebuild") }
        }
        preferences.gameLibraryFolders = listOf(root, child)
        assertEquals(before, library.games())
        assertNotEquals(origin, library.folderToken("snes"))
        preferences.gameLibraryFolders = listOf(root)
        library.reconcile()
        assertEquals(listOf("shared"), library.games().map { it.fileId })
        assertEquals("root", library.game("shared")!!.folderId)
    }

    @Test fun removedThenReaddedFolderRejectsAnOldResultEvenWithTheSameRomVersion() {
        seed("one")
        val library = repository()
        val old = library.metadataTicket("one")!!
        val origin = library.folderToken("snes")!!
        library.removeFolder("snes")
        preferences.gameLibraryFolders = listOf(child)
        seed("one")
        assertNotNull(library.game("one"))
        assertNull(library.metadataTicket("one", "snes", origin))
        assertFalse(library.saveMetadata(old, GameMetadata(title = "Stale")))
        assertFalse(library.saveLookupStatus(old, "libretro", "q", "not_found", Long.MAX_VALUE))
        val staged = library.artworkFiles.stage(imageBytes().inputStream())
        assertFalse(library.setArtwork(old, GameArtworkKind.COVER, staged))
        assertTrue(library.saveMetadata(library.metadataTicket("one")!!, GameMetadata(title = "Fresh")))
        assertEquals("Fresh", library.game("one")!!.title)
    }

    @Test fun removingAnUnscannedFolderPurgesImportedChoicesOnlyAfterItsLastAssignment() {
        preferences.gameLibraryOverrides = listOf(
            GamePortableState("nas", "Games/SNES/unscanned.sfc", metadata = GameMetadata(title = "Imported")),
            GamePortableState("nas", "Games/SNES-Extras/keep.sfc", title = "Sibling"),
        )
        val library = repository()
        library.removeFolder("snes")
        assertEquals(2, preferences.gameLibraryOverrides.size)
        library.removeFolder("root")
        assertTrue(preferences.gameLibraryOverrides.isEmpty())
    }

    @Test fun replacedRomAndChangedSourceLocationsInvalidatePendingMetadata() {
        seed("one")
        val library = repository()
        val old = library.metadataTicket("one")!!
        raw().use { it.execSQL("UPDATE game_entries SET modified=456 WHERE file_id='one'") }
        assertFalse(library.saveMetadata(old, GameMetadata(title = "Previous ROM")))
        val changedRom = library.metadataTicket("one")!!
        assertTrue(library.saveMetadata(changedRom, GameMetadata(title = "Current ROM")))
        preferences.fileSources = listOf(preferences.fileSources.single().copy(share = "Different-ROMs"))
        // A full restore can reuse folder and source IDs. Source scopes still differ.
        preferences.gameLibraryFolders = listOf(root, child)
        library.reconcile()
        assertNull(library.game("one"))
        assertNull(library.metadata("one"))
        assertFalse(library.saveMetadata(changedRom, GameMetadata(title = "Wrong source")))
    }

    @Test fun replacedSourceRetiresOldRowsButPreservesNewPortableChoicesBeforeScan() {
        seed("one")
        val library = repository()
        val old = library.metadataTicket("one")!!
        val source = preferences.fileSources.single()
        preferences.fileSources = listOf(source.copy(username = "another-account"))
        preferences.gameLibraryFolders = listOf(root, child)
        val incoming = GamePortableState("nas", "Games/SNES/one.sfc",
            title = "Restored title", favorite = true, lastPlayed = 123L,
            metadata = GameMetadata(title = "Restored metadata"))
        preferences.gameLibraryOverrides = listOf(incoming)
        library.reconcile()
        assertNull(library.game("one"))
        assertFalse(library.saveMetadata(old, GameMetadata(title = "Retired account")))
        assertEquals(listOf(incoming), preferences.gameLibraryOverrides)
        assertTrue(repository().games().isEmpty())
        assertEquals(listOf(incoming), preferences.gameLibraryOverrides)
    }

    @Test fun pinsAreProtectedAndNegativeLookupsAreFingerprintAndExpiryScoped() {
        seed("one")
        val library = repository()
        val ticket = library.metadataTicket("one")!!
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()), pinned = true))
        val original = library.artworkPath("one", GameArtworkKind.COVER)
        assertFalse(library.setArtwork(ticket, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream())))
        assertEquals(original, library.artworkPath("one", GameArtworkKind.COVER))
        val now = System.currentTimeMillis()
        assertTrue(library.saveLookupStatus(ticket, "libretro", "q1", "not_found", now + 10_000))
        assertEquals("not_found", library.lookupStatus("one", "libretro", "q1", now))
        assertNull(library.lookupStatus("one", "libretro", "q2", now))
        assertNull(library.lookupStatus("one", "libretro", "q1", now + 10_001))
        assertTrue(library.saveLookupStatus(ticket, "libretro", "query", "found", Long.MAX_VALUE))
        assertTrue(library.saveLookupStatus(ticket, "libretro", "cover", "not_found", Long.MAX_VALUE))
        assertEquals("found", library.lookupStatus("one", "libretro", "query"))
        assertEquals("not_found", library.lookupStatus("one", "libretro", "cover"))
        assertEquals("not_found", library.lookupStatus("one", "libretro", "q1", now))
        for (index in 1..40) library.saveLookupStatus(ticket, "libretro", "variant-$index", "not_found", now + 20_000 + index)
        raw().use { db -> db.rawQuery("SELECT COUNT(*) FROM game_metadata_checks WHERE file_id='one'", null).use {
            assertTrue(it.moveToFirst()); assertEquals(32, it.getInt(0))
        } }
        assertTrue(library.saveLookupStatus(ticket, "libretro", "expired", "not_found", now - 1))
        assertNull(library.lookupStatus("one", "libretro", "expired", now))
        assertThrows(IllegalArgumentException::class.java) {
            library.saveLookupStatus(ticket, "libretro", "q1", "network_error", 200)
        }
    }

    @Test fun localSidecarArtworkPublishesItsLockWithoutOverwritingManualChoices() {
        seed("local")
        seed("pinned")
        seed("locked")
        val library = repository()
        val local = library.metadataTicket("local")!!
        val pinned = library.metadataTicket("pinned")!!
        val locked = library.metadataTicket("locked")!!
        val remote = "https://example.com/cover.png"
        assertTrue(library.saveMetadata(local, GameMetadata(title = "Existing", coverUrl = remote,
            backdropUrl = "https://example.com/bg.png", lockedFields = setOf("title"))))
        assertTrue(library.setArtwork(local, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream())))
        val automaticPath = library.artworkPath("local", GameArtworkKind.COVER)!!
        assertTrue(library.setLocalArtwork(local, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()), "Fallback"))
        val localPath = library.artworkPath("local", GameArtworkKind.COVER)!!
        assertNotEquals(automaticPath, localPath)
        assertFalse(java.io.File(automaticPath).exists())
        assertTrue(java.io.File(localPath).isFile)
        assertTrue(library.artworkPinned("local", GameArtworkKind.COVER))
        val saved = library.metadata("local")!!
        assertEquals("Existing", saved.title)
        assertNull(saved.coverUrl)
        assertEquals("https://example.com/bg.png", saved.backdropUrl)
        assertEquals(setOf("title", "cover"), saved.lockedFields)

        // The import ticket was acquired before the manual image was pinned.
        assertTrue(library.setArtwork(pinned, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()), pinned = true))
        val manualPath = library.artworkPath("pinned", GameArtworkKind.COVER)
        val rejected = library.artworkFiles.stage(imageBytes().inputStream())
        assertFalse(library.setLocalArtwork(pinned, GameArtworkKind.COVER, rejected, "Fallback"))
        assertFalse(rejected.file.exists())
        assertEquals(manualPath, library.artworkPath("pinned", GameArtworkKind.COVER))

        // A locked reference also has priority when its image is not cached yet.
        assertTrue(library.saveMetadata(locked, GameMetadata(title = "Manual", coverUrl = remote,
            lockedFields = setOf("cover")), manual = true))
        assertFalse(library.setLocalArtwork(locked, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()), "Fallback"))
        assertNull(library.artworkPath("locked", GameArtworkKind.COVER))
        assertEquals(remote, library.metadata("locked")!!.coverUrl)

        // Explicit user replacement must still be permitted.
        assertTrue(library.setArtwork(local, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()), pinned = true))
        assertNotEquals(localPath, library.artworkPath("local", GameArtworkKind.COVER))
    }

    @Test fun failedLocalArtworkMetadataWriteRollsBackImageRowAndKeepsPreviousFile() {
        seed("local")
        val library = repository()
        val ticket = library.metadataTicket("local")!!
        val original = GameMetadata(title = "Existing", coverUrl = "https://example.com/cover.png")
        assertTrue(library.saveMetadata(ticket, original))
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream())))
        val path = library.artworkPath("local", GameArtworkKind.COVER)!!
        val previous = java.io.File(path)
        val before = previous.parentFile!!.list()!!.toSet()
        raw().use { db ->
            db.execSQL("""CREATE TRIGGER reject_local_artwork_metadata BEFORE INSERT ON game_metadata
                WHEN NEW.file_id='local' BEGIN SELECT RAISE(ABORT, 'test metadata failure'); END""")
        }
        try {
            val staged = library.artworkFiles.stage(imageBytes().inputStream())
            assertThrows(android.database.sqlite.SQLiteException::class.java) {
                library.setLocalArtwork(ticket, GameArtworkKind.COVER, staged, "Fallback")
            }
            assertFalse(staged.file.exists())
            assertEquals(path, library.artworkPath("local", GameArtworkKind.COVER))
            assertTrue(previous.isFile)
            assertFalse(library.artworkPinned("local", GameArtworkKind.COVER))
            assertEquals(original.coverUrl, library.metadata("local")!!.coverUrl)
            assertFalse("cover" in library.metadata("local")!!.lockedFields)
            assertEquals(before, previous.parentFile!!.list()!!.toSet())
        } finally {
            raw().use { it.execSQL("DROP TRIGGER reject_local_artwork_metadata") }
        }
    }

    @Test fun folderPagesAreStableAndIncludeMembershipHiddenByTheDeeperDisplayAssignment() {
        for (id in listOf("a", "b", "c")) { seed(id, folder = "root"); seed(id) }
        seed("outside", folder = "root", system = "gba", filename = "Outside.gba")
        val library = repository()
        assertEquals(4, library.folderGameCount("root"))
        assertEquals(3, library.folderGameCount("root", "snes"))
        assertEquals(1, library.folderGameCount("root", "gba"))
        assertEquals(listOf("outside"), library.folderGames("root", systemId = "gba").map { it.fileId })
        assertNull(library.folderGame("root", "outside", systemId = "snes"))
        assertEquals(3, library.folderGameCount("snes"))
        assertEquals(listOf("a", "b"), library.folderGames("snes", limit = 2).map { it.fileId })
        assertEquals(listOf("c"), library.folderGames("snes", afterFileId = "b", limit = 2).map { it.fileId })
        assertFalse(gameLibrarySql(GameLibraryQuery(folderId = "snes", limit = 2), "auto").sql.contains("payload"))
        preferences.gameLibraryFolders = listOf(root, child.copy(systemId = "gba"))
        assertEquals(0, library.folderGameCount("snes"))
        assertTrue(library.folderGames("snes").isEmpty())
        assertEquals(4, library.folderGameCount("root"))
    }

    @Test fun localMetadataMergesCurrentProviderIdentityAndManualLocksAtCommit() {
        seed("local")
        val library = repository()
        val ticket = library.metadataTicket("local")!!
        val manual = GameMetadata(title = "Manual", provider = "screenscraper", providerGameId = "42",
            canonicalTitle = "", matchLocked = true, language = "de", lockedFields = setOf("title"))
        assertTrue(library.saveMetadata(ticket, manual, manual = true))
        assertTrue(library.saveLocalMetadata(ticket, GameMetadata(title = "Sidecar", summary = "Curated",
            provider = "local", canonicalTitle = "Wrong identity")))
        val merged = library.metadata("local")!!
        assertEquals("Manual", merged.title)
        assertEquals("Curated", merged.summary)
        assertEquals("screenscraper", merged.provider)
        assertEquals("42", merged.providerGameId)
        assertEquals("", merged.canonicalTitle)
        assertEquals("de", merged.language)
        assertTrue(merged.matchLocked)
        assertEquals(setOf("title", "summary"), merged.lockedFields)
    }

    @Test fun removedOverlappingFolderMembershipRejectsOldTextAndArtworkTickets() {
        seed("same", folder = "root")
        seed("same", folder = "snes")
        val library = repository()
        val old = library.metadataTicket("same", "root", library.folderToken("root"))!!
        raw().use { it.execSQL("DELETE FROM game_entries WHERE folder_id='root' AND file_id='same'") }
        assertNotNull(library.game("same"))
        assertFalse(library.saveLocalMetadata(old, GameMetadata(title = "Stale")))
        val staged = library.artworkFiles.stage(imageBytes().inputStream())
        assertFalse(library.setLocalArtwork(old, GameArtworkKind.COVER, staged, "Stale"))
        assertFalse(staged.file.exists())
        assertNull(library.artworkPath("same", GameArtworkKind.COVER))
        val current = library.metadataTicket("same", "snes", library.folderToken("snes"))!!
        assertTrue(library.saveLocalMetadata(current, GameMetadata(title = "Current")))
        assertEquals("Current", library.metadata("same")!!.title)
    }

    @Test fun sidecarPointLookupsRequireExactPathsAndUniqueFilenames() {
        seed("us", filename = "Game.sfc")
        seed("eu", filename = "Game.sfc")
        seed("only", filename = "Only.sfc")
        raw().use {
            it.execSQL("UPDATE game_entries SET path='Games/SNES/US/Game.sfc' WHERE file_id='us'")
            it.execSQL("UPDATE game_entries SET path='Games/SNES/EU/Game.sfc' WHERE file_id='eu'")
        }
        val library = repository()
        assertEquals("eu", library.folderGameByPath("snes", "Games/SNES/EU/Game.sfc")!!.fileId)
        assertNull(library.folderGameByPath("snes", "Games/SNES/JP/Game.sfc"))
        assertNull(library.folderGameByUniqueFilename("snes", "Game.sfc"))
        assertEquals("only", library.folderGameByUniqueFilename("snes", "Only.sfc")!!.fileId)
        assertNull(library.folderGameByUniqueFilename("unknown", "Only.sfc"))
    }

    @Test fun manualUnlockKeepsTheCurrentImageButAllowsItsNextAutomaticReplacement() {
        seed("one")
        val library = repository()
        val ticket = library.metadataTicket("one")!!
        assertTrue(library.saveMetadata(ticket, GameMetadata(lockedFields = setOf("cover")), manual = true))
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()), pinned = true))
        val original = library.artworkPath("one", GameArtworkKind.COVER)!!
        assertTrue(library.artworkPinned("one", GameArtworkKind.COVER))
        assertTrue(library.saveMetadata(ticket, GameMetadata(), manual = true))
        assertFalse(library.artworkPinned("one", GameArtworkKind.COVER))
        assertEquals(original, library.artworkPath("one", GameArtworkKind.COVER))
        assertTrue(File(original).exists())
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream())))
        assertNotEquals(original, library.artworkPath("one", GameArtworkKind.COVER))
        assertFalse(File(original).exists())
    }

    @Test fun metadataBatchesCoalesceOnlyMetadataChangesAndUnchangedContentDoesNotWrite() {
        seed("one")
        seed("two")
        val library = repository()
        val first = library.metadataTicket("one")!!
        val second = library.metadataTicket("two")!!
        val value = GameMetadata(title = "Provider title", summary = "Description")
        val before = library.revisions.value
        library.beginMetadataBatch()
        library.beginMetadataBatch()
        assertTrue(library.saveMetadata(first, value))
        assertTrue(library.saveMetadata(second, value))
        assertEquals(before, library.revisions.value)
        library.endMetadataBatch()
        assertEquals(before, library.revisions.value)
        library.setFavorite("one", true)
        assertEquals(before + 1, library.revisions.value)
        library.flushMetadataBatch()
        assertEquals(before + 2, library.revisions.value)
        library.endMetadataBatch()
        assertEquals(before + 2, library.revisions.value)
        val stored = library.metadata("one")!!
        assertTrue(library.saveMetadata(first, value.copy(updatedAt = stored.updatedAt + 100)))
        assertEquals(stored, library.metadata("one"))
        assertEquals(before + 2, library.revisions.value)
        library.beginMetadataBatch()
        assertTrue(library.saveMetadata(first, stored.copy(summary = "Explicit edit"), manual = true))
        assertEquals(before + 3, library.revisions.value)
        library.endMetadataBatch()
        assertEquals(before + 3, library.revisions.value)
    }

    @Test fun invalidAndOversizedArtworkLeavesNoStagedFiles() {
        val library = repository()
        assertThrows(java.io.IOException::class.java) {
            library.artworkFiles.stage("not an image".byteInputStream())
        }
        assertThrows(java.io.IOException::class.java) {
            library.artworkFiles.stage(ByteArray((com.ambient.tv.games.metadata.GameArtworkFiles.MAX_IMAGE_BYTES + 1).toInt()).inputStream())
        }
        assertTrue(File(context.cacheDir, "game_artwork_staging").listFiles().orEmpty().isEmpty())
    }

    @Test fun automaticArtworkBudgetEvictsOldCopiesAndRetainsPins() {
        for (id in listOf("pin", "old", "new")) seed(id)
        val library = repository()
        fun image(id: String, pinned: Boolean = false) = library.setArtwork(library.metadataTicket(id)!!,
            GameArtworkKind.COVER, library.artworkFiles.stage(imageBytes().inputStream()), pinned)
        assertTrue(image("pin", pinned = true))
        assertTrue(image("old"))
        val pin = library.artworkPath("pin", GameArtworkKind.COVER)!!
        val old = library.artworkPath("old", GameArtworkKind.COVER)!!
        // Exercise retention without allocating 128 MiB just to represent cache accounting.
        raw().use { it.execSQL("UPDATE game_artwork SET bytes=?,updated_at=0 WHERE file_id='old'",
            arrayOf<Any>(com.ambient.tv.games.metadata.GameArtworkFiles.CACHE_BYTES + 1)) }
        assertTrue(image("new"))
        assertTrue(File(pin).exists())
        assertTrue(library.artworkPinned("pin", GameArtworkKind.COVER))
        assertNull(library.artworkPath("old", GameArtworkKind.COVER))
        assertNull(library.game("old")!!.coverPath)
        assertFalse(File(old).exists())
        assertNotNull(library.artworkPath("new", GameArtworkKind.COVER))
    }

    @Test fun storedCoverIsImmediatelyAvailableAfterReopeningTheCatalog() {
        seed("one")
        val library = repository()
        val ticket = library.metadataTicket("one")!!
        assertTrue(library.saveMetadata(ticket, GameMetadata(title = "Stored name",
            provider = "libretro", coverUrl = "https://thumbnails.libretro.com/stored.png")))
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream())))
        val path = library.game("one")!!.coverPath!!
        val stored = library.metadata("one")

        val reopened = repository()
        reopened.reconcile()
        assertEquals(path, reopened.game("one")!!.coverPath)
        assertEquals(path, reopened.games(GameLibraryQuery(section = "snes")).single().coverPath)
        assertEquals(path, reopened.folderGames("snes").single().coverPath)
        assertEquals(stored, reopened.metadata("one"))
        assertArrayEquals(imageBytes(), File(path).readBytes())
    }

    @Test fun reopenedLibraryRestoresOnlyVisibleEvictedCoversWithoutMatchingOrRomReads() = runBlocking {
        for (id in listOf("old", "new", "offscreen", "unidentified")) seed(id)
        preferences.gameMetadataOptions = preferences.gameMetadataOptions.copy(automatic = false)
        val library = repository()
        val reference = "https://thumbnails.libretro.com/stored.png"
        for (id in listOf("old", "offscreen")) {
            assertTrue(library.saveMetadata(library.metadataTicket(id)!!, GameMetadata(
                title = "Identified $id", canonicalTitle = "Confirmed $id (Europe)", provider = "libretro",
                providerGameId = "Nintendo - Super Nintendo Entertainment System|Confirmed $id (Europe)",
                coverUrl = reference)))
        }
        assertTrue(library.setArtwork(library.metadataTicket("old")!!, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream())))
        val evicted = library.game("old")!!.coverPath!!
        raw().use { it.execSQL("UPDATE game_artwork SET bytes=?,updated_at=0 WHERE file_id='old'",
            arrayOf<Any>(GameArtworkFiles.CACHE_BYTES + 1)) }
        assertTrue(library.setArtwork(library.metadataTicket("new")!!, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream())))
        assertNull(library.game("old")!!.coverPath)
        assertFalse(File(evicted).exists())
        val stored = library.metadata("old")
        val retained = library.game("new")!!.coverPath
        val reopened = repository()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val metadata = metadataRepository(reopened, okhttp3.Interceptor { chain ->
            val url = chain.request().url.toString()
            requests += url
            check(url == reference) { "Recovery must fetch only the stored image, never search for a game" }
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(imageBytes().toResponseBody("image/png".toMediaType())).build()
        })
        val priority = GameArtworkPriority()
        priority.update(Any(), "new", visible = true, focused = false)
        priority.update(Any(), "offscreen", visible = false, focused = false)
        priority.update(Any(), "unidentified", visible = true, focused = false)
        priority.update(Any(), "old", visible = true, focused = true)
        try {
            metadata.startCoverRecovery(priority)
            withTimeout(10_000) { reopened.revisions.first {
                reopened.game("old")!!.coverPath?.let { File(it).isFile } == true
            } }
            assertEquals(listOf(reference), requests.toList())
            assertEquals(stored, reopened.metadata("old"))
            assertEquals(retained, reopened.game("new")!!.coverPath)
            assertNull(reopened.game("offscreen")!!.coverPath)
            assertNull(reopened.metadata("unidentified"))
            assertArrayEquals(imageBytes(), File(reopened.game("old")!!.coverPath!!).readBytes())
        } finally { metadata.closeForTests() }
    }

    @Test fun reopenedLibraryRepairsAMissingPinnedFileFromItsExistingCoverChoice() = runBlocking {
        seed("one")
        val library = repository()
        val ticket = library.metadataTicket("one")!!
        val reference = "https://thumbnails.libretro.com/chosen.png"
        assertTrue(library.saveMetadata(ticket, GameMetadata(title = "My chosen game", provider = "libretro",
            coverUrl = reference, lockedFields = setOf("title", "cover"), matchLocked = true)))
        assertTrue(library.setArtwork(ticket, GameArtworkKind.COVER,
            library.artworkFiles.stage(imageBytes().inputStream()), pinned = true))
        val missing = library.game("one")!!.coverPath!!
        val stored = library.metadata("one")
        assertTrue(File(missing).delete())
        val reopened = repository()
        assertEquals(missing, reopened.game("one")!!.coverPath)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val metadata = metadataRepository(reopened, okhttp3.Interceptor { chain ->
            requests += chain.request().url.toString()
            check(chain.request().url.toString() == reference)
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(imageBytes().toResponseBody("image/png".toMediaType())).build()
        })
        val priority = GameArtworkPriority().apply {
            update(Any(), "one", visible = true, focused = true)
        }
        try {
            metadata.startCoverRecovery(priority)
            withTimeout(10_000) { reopened.revisions.first {
                reopened.game("one")!!.coverPath?.let { File(it).isFile } == true
            } }
            val restored = reopened.game("one")!!.coverPath!!
            assertNotEquals(missing, restored)
            assertEquals(listOf(reference), requests.toList())
            assertEquals(stored, reopened.metadata("one"))
            assertTrue(reopened.artworkPinned("one", GameArtworkKind.COVER))
            assertArrayEquals(imageBytes(), File(restored).readBytes())
        } finally { metadata.closeForTests() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun recreatedViewRestoresAMissingCoverWithinTheSameAppSession() = runBlocking {
        seed("one")
        preferences.gameMetadataOptions = preferences.gameMetadataOptions.copy(automatic = false)
        val library = repository()
        val reference = "https://thumbnails.libretro.com/known-view-cover.png"
        assertTrue(library.saveMetadata(library.metadataTicket("one")!!, GameMetadata(
            title = "Known game", provider = "libretro", coverUrl = reference)))
        val stored = library.metadata("one")
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            val url = chain.request().url.toString()
            requests += url
            check(url == reference) { "Reopening a view must not identify the game again" }
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body(imageBytes().toResponseBody("image/png".toMediaType())).build()
        })
        val firstOwner = ViewModelStore()
        val secondOwner = ViewModelStore()
        val priority = GameArtworkPriority()
        val firstCard = Any()
        val secondCard = Any()
        fun model() = GameLibraryViewModel(library, files, access, WakeMachines(preferences, DlnaStore(prefs)),
            preferences, context, metadata)
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            metadata.startCoverRecovery(priority)
            val first = model().also { firstOwner.put("games", it); it.section("snes") }
            priority.update(firstCard, "one", visible = true, focused = true)
            val displayed = withTimeout(10_000) { first.state.first { state ->
                state.localBrowseCards.orEmpty().singleOrNull()?.coverPath?.let { File(it).isFile } == true
            } }.localBrowseCards.orEmpty().single()
            val previousPath = displayed.coverPath!!
            assertEquals("Known game", displayed.title)
            assertEquals(listOf(reference), requests.toList())
            // The app-scoped catalog and worker survive the view. Recreate the visible
            // card immediately, as a same-frame navigation/layout change can do.
            assertTrue(File(previousPath).delete())
            firstOwner.clear()
            priority.remove(firstCard)
            priority.update(secondCard, "one", visible = true, focused = true)
            val second = model().also { secondOwner.put("games", it); it.section("snes") }
            val restored = withTimeout(10_000) { second.state.first { state ->
                state.localBrowseCards.orEmpty().singleOrNull()?.coverPath?.let { it != previousPath && File(it).isFile } == true
            } }.localBrowseCards.orEmpty().single()
            assertEquals(listOf(reference, reference), requests.toList())
            assertEquals("Known game", restored.title)
            assertEquals(stored, library.metadata("one"))
            assertArrayEquals(imageBytes(), File(restored.coverPath!!).readBytes())
        } finally {
            priority.remove(firstCard)
            priority.remove(secondCard)
            firstOwner.clear()
            secondOwner.clear()
            metadata.closeForTests()
            Dispatchers.resetMain()
        }
    }

    @Test fun playbackPreferenceWritesAndViewOnlyChangesDoNotInvalidateCatalogReads() {
        seed("one")
        val library = repository()
        val before = library.revisionSnapshot()
        prefs.edit().putString("file_history", "[]").putString("dlna_progress", "[]")
            .putString("youtube_local_progress", "[]").putInt("unrelated_video_option", 4).commit()
        assertEquals(before, library.revisionSnapshot())
        library.setGridColumns(6)
        library.setViewStyle("list")
        assertEquals(before, library.revisionSnapshot())
        preferences.gameLibraryOverrides = listOf(GamePortableState("nas", "Games/SNES/one.sfc", favorite = true))
        assertNotEquals(before, library.revisionSnapshot())
        assertEquals(before.copy(overrides = ""), library.revisionSnapshot(includeOverrides = false))
        val imported = library.revisionSnapshot()
        library.setFavorite("one", false)
        assertNotEquals(imported, library.revisionSnapshot())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun cachedDetailReloadsFavoriteAndRemovalWithoutOpeningOrWakingTheRomSource() = runBlocking {
        seed("one")
        val library = repository()
        assertTrue(library.saveMetadata(library.metadataTicket("one")!!,
            GameMetadata(title = "Cached title", summary = "Cached description", year = 1993)))
        val owner = ViewModelStore()
        val metadata = metadataRepository(library)
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val model = GameDetailViewModel(SavedStateHandle(mapOf("fileId" to "one")),
                library, metadata, files, context)
            owner.put("details", model)
            val loaded = withTimeout(10_000) { model.state.first { !it.loading } }
            assertNull(loaded.error)
            assertEquals("Cached title", loaded.game!!.title)
            assertEquals("Cached description", loaded.metadata.summary)
            assertEquals(1993, loaded.metadata.year)
            model.favorite()
            withTimeout(10_000) { model.state.first { it.game?.favorite == true && !it.busy } }
            library.removeFolder("snes")
            val removed = withTimeout(10_000) { model.state.first { it.game == null } }
            assertFalse(removed.loading)
            assertNull(removed.error)
            assertNull(library.metadata("one"))
        } finally {
            owner.clear()
            metadata.closeForTests()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun metadataPartialWarningSurvivesCatalogReloadAndClearsForTheNextSuccessfulOperation() = runBlocking {
        val brokenName = "Broken Game (Europe)"
        seed("00-broken", verified = brokenName)
        seed("01-valid", verified = "Valid Game (Europe)")
        val library = repository()
        val owner = ViewModelStore()
        val invalid = java.util.concurrent.atomic.AtomicBoolean(true)
        val metadata = metadataRepository(library, okhttp3.Interceptor { chain ->
            val bad = invalid.get() && chain.request().url.pathSegments.last() == "$brokenName.png"
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").body((if (bad) "invalid PNG".toByteArray() else imageBytes())
                    .toResponseBody("image/png".toMediaType())).build()
        })
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val model = GameLibraryViewModel(library, files, access, WakeMachines(preferences, DlnaStore(prefs)),
                preferences, context, metadata)
            owner.put("games", model)
            model.section("snes")
            withTimeout(10_000) { model.state.first { it.ready } }
            model.enrichFolder(child)
            val partial = withTimeout(10_000) { model.state.first { !it.busy && it.scanProcessed == 2 && it.error != null } }
            val warning = context.getString(R.string.game_metadata_partial_failure, 1,
                context.getString(R.string.game_error_artwork_format))
            assertEquals(warning, partial.error)
            assertFalse(partial.enriching)
            assertNotNull(library.artworkPath("01-valid", GameArtworkKind.COVER))

            model.favorite(library.game("01-valid")!!)
            val reloaded = withTimeout(10_000) { model.state.first { state ->
                state.localBrowseCards.orEmpty().any { it.fileId == "01-valid" && it.favorite }
            } }
            assertEquals(warning, reloaded.error)

            invalid.set(false)
            model.enrichFolder(child)
            val complete = withTimeout(10_000) { model.state.first { !it.busy && it.scanProcessed == 2 && it.error == null } }
            assertFalse(complete.enriching)
            assertNotNull(library.artworkPath("00-broken", GameArtworkKind.COVER))
        } finally {
            owner.clear()
            metadata.closeForTests()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun freshViewModelLoadsWithoutAPreferenceWriteAndProgressDoesNotRepeatItsSqlQuery() = runBlocking {
        seed("one")
        val library = repository()
        val owner = ViewModelStore()
        val metadata = metadataRepository(library)
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val model = GameLibraryViewModel(library, files, access, WakeMachines(preferences, DlnaStore(prefs)),
                preferences, context, metadata)
            owner.put("games", model)
            model.section("snes")
            val loaded = withTimeout(10_000) { model.state.first { it.ready } }
            assertNull(loaded.error)
            assertEquals(listOf("one"), loaded.localBrowseCards.orEmpty().map { it.fileId })
            val reads = library.readQueryCount
            assertEquals(1L, reads)

            files.record(FileEntry("nas", "Music/song.mp3", "song.mp3", false, 100, 123, "audio/mpeg"),
                position = 1000, duration = 10_000)
            prefs.edit().putInt("unrelated_video_option", 7).commit()
            // A relevant UI-only event is the processing barrier: once it is visible, the
            // preceding progress/preferences signals cannot trigger an unnoticed later read.
            model.view("list")
            withTimeout(10_000) { model.state.first { it.view == "list" } }
            assertEquals(reads, library.readQueryCount)

            model.query("missing")
            val searched = withTimeout(10_000) { model.state.first { it.query == "missing" && it.localBrowseCards.orEmpty().isEmpty() } }
            assertNull(searched.error)
            assertEquals(reads + 1, library.readQueryCount)
        } finally {
            owner.clear()
            metadata.closeForTests()
            Dispatchers.resetMain()
        }
    }
}

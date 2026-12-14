package com.ambient.tv.data.local

import android.app.Application
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class AppStorageTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        AppStorage.resetForTest()
        context.getSharedPreferences("app_storage", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() = AppStorage.resetForTest()

    @Test fun internalByDefaultKeepsPlainDatabaseNamesAndWal() {
        AppStorage.init(context)
        assertEquals(AppStorage.INTERNAL, AppStorage.activeLocation)
        assertFalse(AppStorage.externalMissing)
        // Movable database: still a plain name (resolved against the internal databases dir).
        assertEquals("game_library.db", AppStorage.database(context, "game_library.db"))
        assertTrue(AppStorage.writeAheadLogging(context, "game_library.db"))
        // Cache folders stay under the internal cache dir.
        assertEquals(File(context.cacheDir, "image_cache"), AppStorage.cacheDir(context, "image_cache"))
        assertEquals(context.cacheDir, AppStorage.gameCacheParent(context))
    }

    @Test fun anUnmovedDatabaseNameIsNeverRewritten() {
        AppStorage.init(context)
        // local_playback.db is not in a movable group: it must stay internal even with a drive.
        assertEquals("local_playback.db", AppStorage.database(context, "local_playback.db"))
    }

    @Test fun theChoiceIsStoredAndReadBack() {
        AppStorage.choose(context, AppStorage.Choice("vol-123", setOf(StorageGroup.GAMES), adoptExisting = true))
        val choice = AppStorage.choice(context)
        assertEquals("vol-123", choice.location)
        assertEquals(setOf(StorageGroup.GAMES), choice.groups)
        assertTrue(choice.adoptExisting)
    }

    @Test fun aChosenDriveThatIsNotMountedFallsBackToInternalForTheSession() {
        // No external volume is mounted under Robolectric, so a drive choice cannot resolve.
        AppStorage.choose(context, AppStorage.Choice("missing-vol", setOf(StorageGroup.CACHES)))
        AppStorage.init(context)
        assertTrue(AppStorage.externalMissing)
        assertEquals(AppStorage.INTERNAL, AppStorage.activeLocation)
        // The data on the (absent) drive is untouched: nothing was moved, names stay internal.
        assertEquals("audio-tags-v1.db", AppStorage.database(context, "audio-tags-v1.db"))
    }

    @Test fun groupParsingIgnoresUnknownKeys() {
        assertEquals(setOf(StorageGroup.CACHES), StorageGroup.parse(listOf("caches", "nope")))
        assertEquals(emptySet<StorageGroup>(), StorageGroup.parse(emptyList()))
    }

    @Test fun locationsAlwaysOfferInternalFirst() {
        val locations = AppStorage.locations(context)
        assertTrue(locations.isNotEmpty())
        assertTrue(locations.first().internal)
        assertEquals(AppStorage.INTERNAL, locations.first().id)
    }

    @Test fun restartIsNotPendingWhenInternalMatchesTheSavedChoice() {
        AppStorage.init(context)
        assertFalse(AppStorage.restartPending(context))
    }

    @Test fun unchangedInternalStartLeavesStoragePreferencesUntouched() {
        val prefs = context.getSharedPreferences("app_storage", android.content.Context.MODE_PRIVATE)
        val before = prefs.all
        AppStorage.init(context)
        assertEquals(before, prefs.all)
    }

    @Test fun migrationCopiesTheDatabaseAndWalBeforePublishingTheNewRoot() {
        val target = context.filesDir.resolve("external-test").apply { mkdirs() }
        val source = context.getDatabasePath("game_library.db")
        source.parentFile?.mkdirs()
        source.writeText("database")
        File(source.path + "-wal").writeText("write-ahead log")
        AppStorage.choose(context, AppStorage.Choice("test-drive", setOf(StorageGroup.GAMES)))
        AppStorage.init(context) { _, _ -> target }

        assertEquals(target, AppStorage.activeRoot)
        val moved = File(AppStorage.database(context, "game_library.db"))
        assertEquals("database", moved.readText())
        assertEquals("write-ahead log", File(moved.path + "-wal").readText())
        assertFalse(source.exists())
        assertFalse(AppStorage.writeAheadLogging(context, "game_library.db"))
    }

    @Test fun failedCopyPreservesTheOriginalAndKeepsTheSwitchPending() {
        val target = context.filesDir.resolve("external-test").apply { mkdirs() }
        target.resolve("databases").writeText("unwritable parent")
        val source = context.getDatabasePath("game_library.db")
        source.parentFile?.mkdirs()
        source.writeText("database")
        AppStorage.choose(context, AppStorage.Choice("test-drive", setOf(StorageGroup.GAMES)))
        AppStorage.init(context) { _, _ -> target }

        assertEquals("database", source.readText())
        assertEquals(AppStorage.INTERNAL, AppStorage.activeLocation)
        assertTrue(AppStorage.restartPending(context))
    }

    @Test fun aReadOnlySourceDriveCanStillBeLeft() {
        val drive = context.filesDir.resolve("read-only-drive").apply { mkdirs() }
        val database = drive.resolve("databases/game_library.db").apply { parentFile?.mkdirs(); writeText("database") }
        context.getSharedPreferences("app_storage", android.content.Context.MODE_PRIVATE).edit()
            .putString("active_root", drive.absolutePath)
            .putStringSet("active_groups", setOf(StorageGroup.GAMES.key))
            .commit()
        AppStorage.choose(context, AppStorage.Choice(AppStorage.INTERNAL, emptySet()))
        listOf(drive, database.parentFile!!).forEach { it.setWritable(false) }
        try {
            AppStorage.init(context) { _, _ -> null }
        } finally {
            listOf(drive, database.parentFile!!).forEach { it.setWritable(true) }
        }

        assertFalse(AppStorage.externalMissing)
        assertEquals(AppStorage.INTERNAL, AppStorage.activeLocation)
        assertEquals("game_library.db", AppStorage.database(context, "game_library.db"))
        assertEquals("database", context.getDatabasePath("game_library.db").readText())
        assertFalse(AppStorage.restartPending(context))
    }

    @Test fun startupOutcomeIsReportedOnceForTheLaterLogTree() {
        AppStorage.choose(context, AppStorage.Choice("missing-drive", setOf(StorageGroup.GAMES)))
        AppStorage.init(context) { _, _ -> null }

        val notes = AppStorage.drainStartupNotes()
        assertEquals(listOf(android.util.Log.WARN), notes.map { it.first })
        assertTrue(notes.single().second.contains("not mounted"))
        assertTrue(AppStorage.drainStartupNotes().isEmpty())
    }
}

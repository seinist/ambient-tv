package com.ambient.tv.data.local

import org.junit.Assert.*
import org.junit.Test

class NextUpSettingsBackupTest {
    private fun manager(preferences: AppPreferences) =
        SettingsBackupManager(preferences, TokenStore(memoryPreferences(), preferences))

    @Test fun minimalLayoutIsOptInAndRoundTripsWithoutChangingAutoplay() {
        val storage = memoryPreferences()
        val source = AppPreferences(storage).apply {
            nextUpAutoplayEpisodes = true
            nextUpLeadSeconds = 60
        }
        assertFalse(source.nextUpMinimalEnabled)
        val target = AppPreferences(memoryPreferences())
        for (minimal in listOf(true, false)) {
            source.nextUpMinimalEnabled = minimal
            assertEquals(minimal, AppPreferences(storage).nextUpMinimalEnabled)
            manager(target).importJson(manager(source).exportJson())
            assertEquals(minimal, target.nextUpMinimalEnabled)
            assertTrue(target.nextUpAutoplayEpisodes)
            assertEquals(60, target.nextUpLeadSeconds)
        }
    }

    @Test fun legacyValuesAreSeededOnceAndSourcesThenStayIndependent() {
        val storage = memoryPreferences()
        storage.edit().putBoolean(AppPreferences.KEY_NEXT_UP_MINIMAL_ENABLED, true)
            .putInt(AppPreferences.KEY_NEXT_UP_LEAD_SECONDS, 60)
            .putBoolean(AppPreferences.KEY_NEXT_UP_AUTOPLAY_COLLECTIONS, true)
            .putInt(AppPreferences.KEY_NEXT_UP_STILL_WATCHING, 5).apply()
        val preferences = AppPreferences(storage)
        assertTrue(preferences.smartTubeNextUp.minimalEnabled)
        assertEquals(60, preferences.monogramNextUp.presentation.leadSeconds)
        assertTrue(preferences.monogramNextUp.autoplay)
        assertEquals(5, preferences.monogramNextUp.stillWatchingEvery)
        preferences.nextUpMinimalEnabled = false
        preferences.nextUpLeadSeconds = 10
        preferences.nextUpAutoplayCollections = false
        preferences.smartTubeNextUp = preferences.smartTubeNextUp.copy(leadSeconds = 20)
        val reopened = AppPreferences(storage)
        assertFalse(reopened.nextUpMinimalForSource("plex"))
        assertTrue(reopened.nextUpMinimalForSource("youtube"))
        assertTrue(reopened.nextUpMinimalForSource("telegram"))
        assertEquals(20, reopened.smartTubeNextUp.leadSeconds)
        assertEquals(60, reopened.monogramNextUp.presentation.leadSeconds)
        assertTrue(reopened.monogramNextUp.autoplay)
    }

    @Test fun independentSourceOptionsRoundTripAndLegacyBackupsDoNotOverwriteThem() {
        val source = AppPreferences(memoryPreferences()).apply {
            smartTubeNextUp = SourceNextUpSettings(minimalEnabled = true, leadSeconds = 10, confirmationTimeoutSeconds = 0)
            youtubeAutoplayNextEnabled = true
            youtubeNextUpStillWatching = 2
            monogramNextUp = MonogramNextUpSettings(SourceNextUpSettings(enabled = false, overlayEnabled = false, leadSeconds = 60), true, 5)
            nextUpLeadSeconds = 20
        }
        val target = AppPreferences(memoryPreferences())
        manager(target).importJson(manager(source).exportJson())
        assertEquals(source.smartTubeNextUp, target.smartTubeNextUp)
        assertEquals(source.monogramNextUp, target.monogramNextUp)
        assertEquals(20, target.nextUpLeadSeconds)
        assertTrue(target.youtubeAutoplayNextEnabled)
        assertEquals(2, target.youtubeNextUpStillWatching)
        manager(target).importJson("""{"schemaVersion":79,"exportedAtEpochMs":0}""")
        assertEquals(source.smartTubeNextUp, target.smartTubeNextUp)
        assertEquals(source.monogramNextUp, target.monogramNextUp)
    }

    @Test fun olderAndPartialBackupsKeepTheExistingLayoutChoice() {
        val preferences = AppPreferences(memoryPreferences())
        val backups = manager(preferences)
        val legacy = """{"schemaVersion":79,"exportedAtEpochMs":0}"""
        backups.importJson(legacy)
        assertFalse(preferences.nextUpMinimalEnabled)
        preferences.nextUpMinimalEnabled = true
        backups.importJson(legacy)
        assertTrue(preferences.nextUpMinimalEnabled)
        backups.importJson("""{"schemaVersion":84,"exportedAtEpochMs":0,
            "extras":{"portable":{"lyricsVisible":false}}}""")
        assertTrue(preferences.nextUpMinimalEnabled)
        assertFalse(preferences.lyricsVisible)
    }
}

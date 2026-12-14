package com.ambient.tv.ui.settings

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.memoryPreferences
import com.ambient.tv.ui.common.SettingsLevel
import com.ambient.tv.ui.common.videoSectionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLevelTest {
    @Test fun existingInstallationsSeeEverythingAndNewOnesStartSimple() {
        val existing = AppPreferences(memoryPreferences())
        assertEquals("expert", existing.settingsLevelKey)
        val fresh = AppPreferences(memoryPreferences())
        fresh.initialSetupCompleted = true
        assertEquals("simple", fresh.settingsLevelKey)
        // A stored choice survives a repeated setup flag.
        fresh.settingsLevelKey = "advanced"
        fresh.initialSetupCompleted = true
        assertEquals("advanced", fresh.settingsLevelKey)
    }

    @Test fun simpleShowsWhatPlaybackNeedsAndExpertEverything() {
        assertTrue(SettingsLevel.SIMPLE.shows(SettingsCategory.LANGUAGE.level))
        assertTrue(SettingsLevel.SIMPLE.shows(SettingsCategory.SUBTITLES.level))
        // Everyday pages are listed for Simple; their rows carry their own level.
        listOf(SettingsCategory.PLAYBACK, SettingsCategory.WIREGUARD, SettingsCategory.STORAGE, SettingsCategory.BACKUP)
            .forEach { assertTrue(it.name, SettingsLevel.SIMPLE.shows(it.level)) }
        assertFalse(SettingsLevel.SIMPLE.shows(SettingsCategory.IMAGE.level))
        assertTrue(SettingsLevel.ADVANCED.shows(SettingsCategory.DIAGNOSTICS.level))
        assertFalse(SettingsLevel.ADVANCED.shows(SettingsCategory.ADVANCED.level))
        SettingsCategory.entries.forEach { assertTrue(it.name, SettingsLevel.EXPERT.shows(it.level)) }
        assertEquals(SettingsArea.entries.toList(), settingsAreasFor(SettingsLevel.EXPERT))
        // Every area has at least one page for Simple; the source areas always stay.
        assertEquals(SettingsArea.entries.toList(), settingsAreasFor(SettingsLevel.SIMPLE))
    }

    @Test fun videoPanelAreasFollowTheLevel() {
        assertEquals(SettingsLevel.SIMPLE, videoSectionLevel("scaling"))
        assertEquals(SettingsLevel.ADVANCED, videoSectionLevel("filters"))
        assertEquals(SettingsLevel.ADVANCED, videoSectionLevel("output"))
        assertEquals(SettingsLevel.EXPERT, SettingsLevel.fromKey("unknown"))
    }

    @Test
    fun playerPageRowsStayReachableAndEverydayRowsStaySimple() {
        com.ambient.tv.ui.common.playbackLeveledRows.forEach { row ->
            val level = com.ambient.tv.ui.common.playbackRowLevel(row)
            assertFalse(row, SettingsLevel.SIMPLE.shows(level))
            assertTrue(row, SettingsLevel.EXPERT.shows(level))
        }
        listOf("back", "performance", "saved", "display-adjustment", "osd", "anything-new").forEach { row ->
            assertEquals(row, SettingsLevel.SIMPLE, com.ambient.tv.ui.common.playbackRowLevel(row))
        }
    }

    @Test
    fun leveledRowsStayReachableAndUnlistedRowsAreSimple() {
        com.ambient.tv.ui.common.settingRowLevels.forEach { (row, level) ->
            assertFalse(row, SettingsLevel.SIMPLE.shows(level))
            assertTrue(row, SettingsLevel.EXPERT.shows(com.ambient.tv.ui.common.settingRowLevel(row)))
        }
        listOf("next-up:enabled", "seek:jump", "page:new-row").forEach { row ->
            assertEquals(row, SettingsLevel.SIMPLE, com.ambient.tv.ui.common.settingRowLevel(row))
        }
    }

    @Test
    fun searchHitNamesTheLevelOfTheRowItPointsAt() {
        assertEquals(SettingsLevel.EXPERT, settingsSearchLevel(SettingsCategory.PLAYBACK, "prüfdauer"))
        assertEquals(SettingsLevel.ADVANCED, settingsSearchLevel(SettingsCategory.PLAYBACK, "mpv"))
        assertEquals(SettingsLevel.SIMPLE, settingsSearchLevel(SettingsCategory.PLAYBACK, "zurück"))
        assertEquals(SettingsLevel.EXPERT, settingsSearchLevel(SettingsCategory.ADVANCED, "anything"))
        assertEquals(SettingsLevel.ADVANCED, settingsSearchLevel(SettingsCategory.PHOTOS, "visualisierung"))
        assertEquals(SettingsLevel.SIMPLE, settingsSearchLevel(SettingsCategory.PHOTOS, "diashow"))
    }

    @Test
    fun pageNamesTheNextLevelWhileRowsAreHidden() {
        assertEquals(SettingsLevel.ADVANCED, SettingsCategory.PLAYBACK.hiddenRowsLevel(SettingsLevel.SIMPLE))
        assertEquals(SettingsLevel.EXPERT, SettingsCategory.PLAYBACK.hiddenRowsLevel(SettingsLevel.ADVANCED))
        assertEquals(SettingsLevel.ADVANCED, SettingsCategory.AUDIO.hiddenRowsLevel(SettingsLevel.SIMPLE))
        assertEquals(null, SettingsCategory.AUDIO.hiddenRowsLevel(SettingsLevel.ADVANCED))
        assertEquals(null, SettingsCategory.LANGUAGE.hiddenRowsLevel(SettingsLevel.SIMPLE))
        SettingsCategory.entries.forEach { assertEquals(it.name, null, it.hiddenRowsLevel(SettingsLevel.EXPERT)) }
    }
}

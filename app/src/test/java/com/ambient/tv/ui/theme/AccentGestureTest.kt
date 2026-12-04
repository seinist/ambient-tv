package com.ambient.tv.ui.theme

import com.ambient.tv.companion.CompanionBackupPolicy
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.SettingsBackup
import com.ambient.tv.data.local.SettingsBackupManager
import com.ambient.tv.data.local.SettingsBackupExtras
import com.ambient.tv.data.local.PortableSettingsExtras
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.data.local.memoryPreferences
import com.ambient.tv.ui.settings.SettingsUiState
import com.ambient.tv.ui.settings.accentGestureKey
import com.ambient.tv.ui.settings.accentMotionKey
import com.ambient.tv.ui.settings.accentStyleKey
import com.ambient.tv.ui.settings.displayThemeModeKey
import com.ambient.tv.ui.settings.mergeStoredSettings
import com.ambient.tv.ui.settings.sortedByLabel
import com.ambient.tv.ui.settings.viewTransitionStyleKey
import com.ambient.tv.ui.settings.withAccentGestureKey
import com.ambient.tv.ui.settings.withAccentMotionKey
import com.ambient.tv.ui.settings.withAccentStyleKey
import com.ambient.tv.ui.settings.withThemeModeKey
import com.ambient.tv.ui.settings.withViewTransitionStyleKey
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Collator
import java.util.Locale

class AccentGestureTest {
    @Test fun everyMaterialKeepsItsOwnDistinctGestureByDefault() {
        val gestures = AccentStyle.entries.map { it.gesture }
        assertEquals(AccentStyle.entries.size, gestures.toSet().size)
        assertEquals(AccentGesture.entries.toSet(), gestures.toSet())
        for (style in AccentStyle.entries) {
            assertEquals(style.gesture, AccentGesture.resolve(AccentGesture.MATCH_MATERIAL, style))
            assertEquals(style.gesture, AccentGesture.resolve(null, style))
            assertEquals(style.gesture, AccentGesture.resolve("unknown", style))
            assertEquals(AccentGesture.SPARK, AccentGesture.resolve("spark", style))
        }
    }

    @Test fun keysAreStableAndUnknownChoicesMatchTheMaterial() {
        assertEquals(
            listOf("breath", "sheen", "glint", "flash", "halo", "iridescence", "lamp", "sparkle",
                "smoke", "gloss", "engraving", "nap", "spark", "brushed"),
            AccentGesture.entries.map { it.key },
        )
        assertNull(AccentGesture.choiceFromKey(AccentGesture.MATCH_MATERIAL))
        assertEquals(AccentGesture.MATCH_MATERIAL, AccentGesture.normalizedKey(null))
        assertEquals(AccentGesture.MATCH_MATERIAL, AccentGesture.normalizedKey("future"))
        AccentGesture.entries.forEach { assertEquals(it.key, AccentGesture.normalizedKey(it.key)) }
    }

    @Test fun legacyAccessorsFollowTheMaterialsGesture() {
        for (style in AccentStyle.entries) {
            assertEquals(accentMotionDurationMs(style.gesture), accentMotionDurationMs(style))
            for (stroke in listOf(false, true)) {
                assertEquals(accentMotionPeakAlpha(style.gesture, stroke), accentMotionPeakAlpha(style, stroke), 0f)
            }
            assertEquals(accentMotionFrame(style.gesture, 400L), accentMotionFrame(style, 400L))
        }
    }

    @Test fun everyGestureIsFiniteAndLeavesALongAmbientRest() {
        for (gesture in AccentGesture.entries) {
            val duration = accentMotionDurationMs(gesture)
            assertTrue("$gesture", duration in 300L..5_000L)
            assertTrue("$gesture", accentMotionPeriodMs(gesture) > duration * 2)
            assertEquals(AccentMotionFrame.Rest, accentMotionFrame(gesture, duration))
            assertEquals(1f, accentMotionFrame(gesture, duration / 2).strength, .0001f)
            for (stroke in listOf(false, true)) {
                val peak = accentMotionPeakAlpha(gesture, stroke)
                assertTrue("$gesture $stroke", peak in 0f..1f)
            }
        }
    }

    @Test fun controlSurfaceMotionNeverExceedsTheMaterialsReservation() {
        for (style in AccentStyle.entries) for (gesture in AccentGesture.entries) {
            val drawn = controlAccentMotionEmphasis(style, gesture) * accentMotionPeakAlpha(gesture, stroke = false)
            assertTrue("$style / $gesture: $drawn", drawn <= controlAccentMotionMaxOpacity(style) + 1e-6f)
        }
        // The material's own gesture keeps the historic emphasis.
        for (style in AccentStyle.entries.filter { it.gesture != AccentGesture.HALO }) {
            assertEquals(CONTROL_ACCENT_MOTION_EMPHASIS, controlAccentMotionEmphasis(style, style.gesture), 0f)
        }
    }

    @Test fun haloBreathesOnAnyMaterialAndGlowKeepsItsStaticHalo() {
        assertTrue(accentHaloDrawn(AccentStyle.GLOW, AccentGesture.SPARK))
        assertTrue(accentHaloDrawn(AccentStyle.SATIN, AccentGesture.HALO))
        assertTrue(!accentHaloDrawn(AccentStyle.SATIN, AccentGesture.SHEEN))
        // Glow with its own gesture: unchanged historic values.
        assertEquals(.12f, accentHaloAlpha(AccentStyle.GLOW, AccentGesture.HALO, .12f, .11f, 0f), 1e-6f)
        assertEquals(.23f, accentHaloAlpha(AccentStyle.GLOW, AccentGesture.HALO, .12f, .11f, 1f), 1e-6f)
        // Glow under another gesture: a static halo only.
        assertEquals(.12f, accentHaloAlpha(AccentStyle.GLOW, AccentGesture.SPARK, .12f, .11f, 1f), 1e-6f)
        // Another material: the halo exists only while it breathes, at Glow's peak.
        assertEquals(0f, accentHaloAlpha(AccentStyle.SATIN, AccentGesture.HALO, .12f, .11f, 0f), 0f)
        assertEquals(.23f, accentHaloAlpha(AccentStyle.SATIN, AccentGesture.HALO, .12f, .11f, 1f), 1e-6f)
    }

    @Test fun draftsKeepTheGestureAcrossIndependentAppearanceEdits() {
        val legacy = SettingsUiState(themeModeKey = "oled~chrome~ambient~fade")
        assertEquals(AccentGesture.MATCH_MATERIAL, legacy.accentGestureKey)
        val edited = legacy.withAccentGestureKey("spark").withAccentStyleKey("velvet")
            .withAccentMotionKey("focus").withThemeModeKey("dim").withViewTransitionStyleKey(legacy.viewTransitionStyleKey)
        assertEquals("spark", edited.accentGestureKey)
        assertEquals("velvet", edited.accentStyleKey)
        assertEquals("focus", edited.accentMotionKey)
        assertEquals("dim", edited.displayThemeModeKey)
        assertEquals(AccentGesture.MATCH_MATERIAL, edited.withAccentGestureKey("unknown").accentGestureKey)
    }

    @Test fun storedRefreshKeepsAnEditedGesture() {
        val baseline = SettingsUiState()
        val draft = baseline.withAccentGestureKey("nap")
        val stored = baseline.withAccentStyleKey("lacquer")
        val merged = mergeStoredSettings(draft, baseline, stored)
        assertEquals("nap", merged.accentGestureKey)
        assertEquals("lacquer", merged.accentStyleKey)
    }

    @Test fun preferenceAndBackupRoundTripAndOlderBackupsKeepTheMaterialsGesture() {
        val storage = memoryPreferences()
        val preferences = AppPreferences(storage)
        assertEquals(AccentGesture.MATCH_MATERIAL, preferences.accentGestureKey)
        preferences.accentGestureKey = "unknown"
        assertEquals(AccentGesture.MATCH_MATERIAL, AppPreferences(storage).accentGestureKey)
        val manager = SettingsBackupManager(preferences, TokenStore(memoryPreferences(), preferences))
        for (gesture in listOf("smoke", "engraving", AccentGesture.MATCH_MATERIAL)) {
            preferences.accentGestureKey = gesture
            val exported = manager.exportJson(false)
            preferences.accentGestureKey = "flash"
            manager.importJson(exported)
            assertEquals(gesture, AppPreferences(storage).accentGestureKey)
        }
        preferences.accentGestureKey = "flash"
        manager.importJson("""{"schemaVersion":87,"exportedAtEpochMs":0,"accentStyleKey":"velvet"}""")
        assertEquals("flash", preferences.accentGestureKey)
        assertEquals("velvet", preferences.accentStyleKey)
    }

    @Test fun companionTransfersTheGestureOnlyFromSendersThatHaveIt() {
        val json = Json { ignoreUnknownKeys = true }
        fun backup(gesture: String?, at: Long) = SettingsBackup(
            schemaVersion = SettingsBackupManager.CURRENT_SCHEMA_VERSION, exportedAtEpochMs = at,
            extras = SettingsBackupExtras(portable = PortableSettingsExtras(accentGestureKey = gesture)))
        val target = backup("flash", 2)
        val source = backup("spark", 1)
        val settings = json.decodeFromString<SettingsBackup>(CompanionBackupPolicy.merge(source, target, "settings", true, false))
        assertEquals("spark", settings.extras?.portable?.accentGestureKey)
        val accounts = json.decodeFromString<SettingsBackup>(CompanionBackupPolicy.merge(source, target, "accounts", false, false))
        assertEquals("flash", accounts.extras?.portable?.accentGestureKey)
        val older = json.decodeFromString<SettingsBackup>(CompanionBackupPolicy.merge(backup(null, 1), target, "settings", true, false))
        assertEquals("flash", older.extras?.portable?.accentGestureKey)
    }

    @Test fun optionsSortByVisibleNameIgnoringAccents() {
        val collator = Collator.getInstance(Locale.GERMAN).apply { strength = Collator.PRIMARY }
        val sorted = sortedByLabel(listOf(1 to "Satin", 2 to "Guilloché", 3 to "Eloxal", 4 to "Glas", 5 to "Flach"), collator)
        assertEquals(listOf("Eloxal", "Flach", "Glas", "Guilloché", "Satin"), sorted.map { it.second })
    }
}

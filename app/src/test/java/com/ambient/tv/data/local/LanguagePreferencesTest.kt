package com.ambient.tv.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagePreferencesTest {
    @Test fun uiLanguagesAreIndependentOfMetadataAndPlayback() {
        assertTrue(LanguagePreferences.UI_LANGUAGE_TAGS.containsAll(listOf("de", "en")))
        assertEquals(LanguagePreferences.UI_LANGUAGE_TAGS.size, LanguagePreferences.UI_LANGUAGE_TAGS.distinct().size)
        assertEquals(LanguagePreferences.UI_LANGUAGE_TAGS.toSet() + LanguagePreferences.AUTO, LanguagePreferences.SETTINGS_LANGUAGE_KEYS)
        assertEquals(listOf("de", "en"), LanguagePreferences.METADATA_LANGUAGE_TAGS)
        assertEquals("Deutsch", LanguagePreferences.uiLanguageLabel("de"))
        assertEquals("English", LanguagePreferences.uiLanguageLabel("en"))
        assertTrue(LanguagePreferences.uiLanguageLabel("pt-BR").contains("Brasil"))
        assertEquals("fr", LanguagePreferences.resolvePlayback("fr", "de", "en-US"))
    }

    @Test fun deviceLocalesMapToTheUiLanguageAndroidWouldChoose() {
        fun tag(value: String) = LanguagePreferences.uiLanguageTag(java.util.Locale.forLanguageTag(value))
        assertEquals("fr", tag("fr-CA"))
        assertEquals("de", tag("de-AT"))
        assertEquals("zh-Hans", tag("zh-CN"))
        assertEquals("zh-Hant", tag("zh-TW"))
        assertEquals("zh-Hant", tag("zh-Hant-HK"))
        assertEquals("pt-BR", tag("pt"))
        assertEquals("pt-PT", tag("pt-AO"))
        assertEquals("id", tag("in-ID"))
        assertEquals(null, tag("fi-FI"))
        // German and English are the only UI languages inside the APK.
        assertEquals(listOf("de", "en"), LanguagePreferences.BUILTIN_UI_LANGUAGE_TAGS)
        assertEquals(LanguagePreferences.UI_LANGUAGE_TAGS - setOf("de", "en"), com.ambient.tv.data.l10n.LanguagePackStore.PACK_TAGS)
    }

    @Test fun releasedUiLanguagesHaveNativeNames() {
        assertTrue(LanguagePreferences.UI_LANGUAGE_TAGS.containsAll(listOf("es", "fr", "pt-BR", "pt-PT", "zh-Hans", "zh-Hant", "ar", "id", "cs", "el", "th")))
        assertNotEquals(LanguagePreferences.uiLanguageLabel("pt-BR"), LanguagePreferences.uiLanguageLabel("pt-PT"))
        LanguagePreferences.UI_LANGUAGE_TAGS.forEach { tag ->
            val label = LanguagePreferences.uiLanguageLabel(tag)
            assertFalse(tag, label.equals(tag, ignoreCase = true))
        }
        assertEquals("zh", LanguagePreferences.resolvePlayback(LanguagePreferences.AUTO, "zh-Hant", "en-US"))
    }

    @Test fun playbackAutoFollowsUiAndExplicitPreferenceWins() {
        assertEquals("de", LanguagePreferences.resolvePlayback("auto", "de", "en-US"))
        assertEquals("de", LanguagePreferences.resolvePlayback("ger", "en", "en-US"))
        assertEquals("en", LanguagePreferences.resolvePlayback("en", "de", "de-DE"))
        assertEquals("de", LanguagePreferences.resolvePlayback("auto", "auto", "de-DE"))
        assertEquals(listOf("de", "deu", "ger"), LanguagePreferences.playbackLanguageTags("de-DE"))
    }

    @Test
    fun `normalizes common ISO aliases`() {
        assertEquals("de", LanguagePreferences.baseLanguage("de-DE"))
        assertEquals("de", LanguagePreferences.baseLanguage("deu"))
        assertEquals("de", LanguagePreferences.baseLanguage("ger"))
        assertEquals("en", LanguagePreferences.baseLanguage("en-US"))
        assertEquals("en", LanguagePreferences.baseLanguage("eng"))
    }

    @Test
    fun `matches language aliases without coupling region`() {
        assertTrue(LanguagePreferences.matches("deu", "de-DE"))
        assertTrue(LanguagePreferences.matches("ger", "de"))
        assertTrue(LanguagePreferences.matches("eng", "en-GB"))
        assertFalse(LanguagePreferences.matches("de", "en-US"))
    }

    @Test
    fun `blank preference normalizes to auto`() {
        assertEquals(LanguagePreferences.AUTO, LanguagePreferences.normalizeKey(null))
        assertEquals(LanguagePreferences.AUTO, LanguagePreferences.normalizeKey("  "))
    }
}

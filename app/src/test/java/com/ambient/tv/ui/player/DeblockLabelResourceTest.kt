package com.ambient.tv.ui.player

import android.content.res.Configuration
import com.ambient.tv.R
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** All playback backends share image_deblock; never ship a template expression as its label. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DeblockLabelResourceTest {
    @Test fun deblockLabelIsLocalizedAndContainsNoTemplatePlaceholder() {
        val context = RuntimeEnvironment.getApplication()
        for ((locale, expected) in listOf(
            "de" to "Blockartefakte",
            "en" to "Block artefacts",
            // French is a downloadable language pack; the APK falls back to English.
            "fr" to "Block artefacts",
            "sv" to "Block artefacts", // Default resources are the English fallback.
        )) {
            val config = Configuration(context.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(locale))
            }
            val label = context.createConfigurationContext(config).getString(R.string.image_deblock)
            assertEquals(locale, expected, label)
            assertFalse(locale, label.contains('{') || label.contains('}'))
        }
        // Language packs (localization/packs) carry the same label without template expressions.
        val packs = java.io.File("../localization/packs").takeIf { it.isDirectory } ?: java.io.File("localization/packs")
        val labels = packs.walk().filter { it.extension == "xml" }.flatMap { file ->
            Regex("<string name=\"image_deblock\">([^<]*)</string>").findAll(file.readText()).map { file.parentFile!!.name to it.groupValues[1] }
        }.toList()
        assertEquals(22, labels.size)
        org.junit.Assert.assertTrue(labels.contains("fr" to "Réduction des blocs"))
        labels.forEach { (tag, label) -> assertFalse(tag, label.contains('{') || label.contains('}')) }
    }
}

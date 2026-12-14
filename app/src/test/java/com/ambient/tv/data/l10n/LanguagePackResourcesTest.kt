package com.ambient.tv.data.l10n

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ambient.tv.R
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
// "fi" has no APK resources (not a UI language), so lookups show the English default texts.
@Config(sdk = [33], application = Application::class, qualifiers = "fi")
class LanguagePackResourcesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun pack(strings: Map<String, String> = emptyMap(), plurals: Map<String, Map<String, String>> = emptyMap()) =
        LanguagePack("fr", "0123456789ab", "1", strings, plurals, emptyMap(), 0)

    @Test fun translatedTextsComeFromThePackAndEverythingElseFromTheApk() {
        val english = context.resources.getString(R.string.settings_language_pack_file)
        val resources = LanguagePackResources(context.resources, pack(mapOf("settings_ui_language" to "Langue de l'interface")))
        assertEquals("Langue de l'interface", resources.getString(R.string.settings_ui_language))
        assertEquals(english, resources.getString(R.string.settings_language_pack_file))
        assertEquals("Langue de l'interface", context.createConfigurationContext(context.resources.configuration).let {
            LanguagePackContext(it, resources.pack).getString(R.string.settings_ui_language)
        })
        assertEquals(context.resources.displayMetrics.density, resources.displayMetrics.density, 0f)
    }

    @Test fun pluralsUseTheRulesOfThePackLanguage() {
        val resources = LanguagePackResources(context.resources,
            pack(plurals = mapOf("input_artwork_buttons" to mapOf("one" to "%1\$s · %2\$d bouton", "other" to "%1\$s · %2\$d boutons"))))
        // French counts 0 and 1 as "one".
        assertEquals("Pad · 0 bouton", resources.getQuantityString(R.plurals.input_artwork_buttons, 0, "Pad", 0))
        assertEquals("Pad · 1 bouton", resources.getQuantityString(R.plurals.input_artwork_buttons, 1, "Pad", 1))
        assertEquals("Pad · 4 boutons", resources.getQuantityString(R.plurals.input_artwork_buttons, 4, "Pad", 4))
    }

    @Test fun withoutPackTheContextIsUnchanged() {
        val wrapper = LanguagePackContext(context, null)
        assertSame(context.resources, wrapper.resources)
        assertTrue(LanguagePackResources.namesReadable(context.resources))
    }

    /** lang_packs.py emulates aapt2's string compilation; the packs must hold the same texts. */
    @Test fun pythonDecoderMatchesCompiledEnglishTexts() {
        // Set by app/build.gradle.kts (generateLanguageSourceIndex); missing means the reference is not wired.
        val path = requireNotNull(System.getProperty("ambient.l10n.decodedEnglish")) { "ambient.l10n.decodedEnglish not set" }
        val decoded = Json.parseToJsonElement(File(path).readText()).jsonObject
        var compared = 0
        for ((name, value) in decoded) {
            val id = context.resources.getIdentifier(name, "string", context.packageName)
            if (id == 0) continue
            assertEquals(name, context.resources.getString(id), value.jsonPrimitive.content)
            compared++
        }
        assertTrue("compared $compared", compared > 1000)
    }

    @Test fun sourceIndexShipsInTheApk() {
        val catalog = LanguagePackStore.indexCatalog(context)
        assertTrue(catalog, Regex("[0-9a-f]{12}").matches(catalog))
    }

    @Test fun installVerifiesAndStoresTheCompiledPack() {
        val catalog = LanguagePackStore.indexCatalog(context)
        val crc = context.assets.open(LanguageSourceIndex.ASSET).bufferedReader().useLines { lines ->
            lines.first { it.startsWith("string/settings_ui_language\t") }.substringAfter('\t')
        }
        val payload = """{"app_version":"1","arrays":{},"catalog":"$catalog","commit":"x","format":1,"plurals":{},
            "strings":{"settings_ui_language":["Langue","$crc"]},"tag":"fr"}""".toByteArray()
        val keys = KeyPairGenerator.getInstance("EC").genKeyPair()
        val signature = Signature.getInstance("SHA256withECDSA").run { initSign(keys.private); update(payload); sign() }
        val archive = java.io.ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("pack.json")); zip.write(payload); zip.closeEntry()
                zip.putNextEntry(ZipEntry("pack.json.sig")); zip.write(signature); zip.closeEntry()
            }
        }.toByteArray()
        val trusted = LanguagePackSignature(listOf(keys.public))
        assertThrows(InvalidLanguagePack::class.java) {
            LanguagePackStore.install(context, archive, LanguagePackStore.ORIGIN_FILE, null,
                LanguagePackSignature(listOf(KeyPairGenerator.getInstance("EC").genKeyPair().public)))
        }
        assertThrows(java.io.IOException::class.java) {
            LanguagePackStore.install(context, archive, LanguagePackStore.ORIGIN_GITHUB, "es", trusted)
        }
        val result = LanguagePackStore.install(context, archive, LanguagePackStore.ORIGIN_FILE, null, trusted)
        assertEquals("fr", result.tag)
        assertTrue(result.current)
        val installed = requireNotNull(LanguagePackStore.installed(context, "fr"))
        assertEquals(LanguagePackStore.ORIGIN_FILE, installed.origin)
        assertTrue(installed.current)
        assertEquals("Langue", LanguagePackStore.load(context, "fr")?.strings?.get("settings_ui_language"))
        LanguagePackStore.remove(context, "fr")
        assertEquals(null, LanguagePackStore.load(context, "fr"))
    }
}

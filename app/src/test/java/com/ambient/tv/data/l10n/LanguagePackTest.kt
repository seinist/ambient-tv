package com.ambient.tv.data.l10n

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagePackTest {
    private val index = LanguageSourceIndex.parse(
        "ambient-tv-language-source-index\t1\tabcdef012345\n" +
            "plurals/files\t11111111\nstring/hello\t22222222\nstring/changed\t33333333\nstring-array/days\t44444444\n")

    private val payload = """
        {"app_version":"1.2.3","arrays":{"days":[["lun","mar"],"44444444"]},"catalog":"0123456789ab","commit":"x",
         "format":1,"plurals":{"files":[{"one":"%d fichier","other":"%d fichiers"},"11111111"]},
         "strings":{"changed":["vieux","00000000"],"gone":["parti","55555555"],"hello":["Bonjour","22222222"]},"tag":"fr"}
    """.trimIndent().toByteArray()

    @Test fun keepsOnlyTranslationsOfTheCurrentEnglishTexts() {
        val pack = LanguagePack.fromPayload(payload, index)
        assertEquals("fr", pack.tag)
        assertEquals("0123456789ab", pack.catalog)
        assertEquals(mapOf("hello" to "Bonjour"), pack.strings)
        assertEquals(mapOf("one" to "%d fichier", "other" to "%d fichiers"), pack.plurals["files"])
        assertEquals(listOf("lun", "mar"), pack.arrays["days"])
        // "changed" has another source CRC, "gone" no longer exists: both fall back to English.
        assertEquals(2, pack.outdated)
    }

    @Test fun compiledCacheRoundTripsAndFollowsTheAppTexts() {
        val pack = LanguagePack.fromPayload(payload, index)
        val bytes = ByteArrayOutputStream().also { LanguagePack.write(pack, index.catalog, DataOutputStream(it)) }.toByteArray()
        val read = requireNotNull(LanguagePack.read(DataInputStream(ByteArrayInputStream(bytes)), index.catalog))
        assertEquals(pack.strings, read.strings)
        assertEquals(pack.plurals, read.plurals)
        assertEquals(pack.arrays, read.arrays)
        assertEquals(pack.outdated, read.outdated)
        assertNull(LanguagePack.read(DataInputStream(ByteArrayInputStream(bytes)), "ffffffffffff"))
    }

    @Test fun rejectsUnknownFormatsAndBrokenEntries() {
        assertThrows(InvalidLanguagePack::class.java) {
            LanguagePack.fromPayload(String(payload).replace("\"format\":1", "\"format\":2").toByteArray(), index)
        }
        assertThrows(InvalidLanguagePack::class.java) {
            LanguagePack.fromPayload(String(payload).replace("[\"Bonjour\",\"22222222\"]", "\"Bonjour\"").toByteArray(), index)
        }
        assertThrows(InvalidLanguagePack::class.java) {
            LanguagePack.fromPayload(String(payload).replace("\"one\":", "\"single\":").toByteArray(), index)
        }
        assertThrows(InvalidLanguagePack::class.java) { LanguagePack.fromPayload("not json".toByteArray(), index) }
    }

    @Test fun archiveNeedsExactlyThePackAndItsSignature() {
        val archive = LanguagePackArchive.read(zip("pack.json" to payload, "pack.json.sig" to byteArrayOf(1, 2)))
        assertTrue(archive.payload.contentEquals(payload))
        assertThrows(InvalidLanguagePack::class.java) { LanguagePackArchive.read(zip("pack.json" to payload)) }
        assertThrows(InvalidLanguagePack::class.java) {
            LanguagePackArchive.read(zip("pack.json" to payload, "pack.json.sig" to byteArrayOf(1), "../evil" to byteArrayOf(0)))
        }
        assertThrows(InvalidLanguagePack::class.java) {
            LanguagePackArchive.read(zip("pack.json" to payload, "pack.json.sig" to ByteArray(4096)))
        }
    }

    @Test fun signatureMustComeFromTheAppSigner() {
        for (algorithm in listOf("RSA" to "SHA256withRSA", "EC" to "SHA256withECDSA")) {
            val signer = KeyPairGenerator.getInstance(algorithm.first).genKeyPair()
            val other = KeyPairGenerator.getInstance(algorithm.first).genKeyPair()
            val signature = Signature.getInstance(algorithm.second).run {
                initSign(signer.private); update(payload); sign()
            }
            assertTrue(LanguagePackSignature(listOf(signer.public)).verify(payload, signature))
            assertFalse(LanguagePackSignature(listOf(other.public)).verify(payload, signature))
            assertFalse(LanguagePackSignature(listOf(signer.public)).verify(payload + byteArrayOf(0), signature))
        }
    }

    @Test fun releaseNamesFollowTheCatalog() {
        assertEquals("lang-packs-abcdef012345", LanguagePackChannel.releaseTag(index.catalog))
        assertEquals("https://github.com/o/r/releases/download/lang-packs-abcdef012345/ambient-tv-lang-pt-BR.zip",
            LanguagePackChannel.downloadUrl("o/r", "lang-packs-abcdef012345", "pt-BR"))
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) { zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() }
        }
    }.toByteArray()
}

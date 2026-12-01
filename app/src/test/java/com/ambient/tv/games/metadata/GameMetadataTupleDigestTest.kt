package com.ambient.tv.games.metadata

import com.ambient.tv.games.library.LibraryGame
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class GameMetadataTupleDigestTest {
    private fun reference(domain: String, vararg fields: String?): String {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { stream ->
            fun field(s: String?) {
                stream.writeInt(s?.length ?: -1)
                if (s != null) stream.writeChars(s)
            }
            field(domain)
            stream.writeInt(fields.size)
            fields.forEach(::field)
        }
        return MessageDigest.getInstance("SHA-256").digest(output.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    @Test fun streamingFramingMatchesIndependentEncodingAcrossUnicodeAndChunkBoundaries() {
        val rng = Random(594)
        fun string(n: Int) = buildString { repeat(n) { append(rng.nextInt(65536).toChar()) } }
        repeat(20000) {
            val domain = string(rng.nextInt(16))
            val fields = Array<String?>(rng.nextInt(12)) {
                if (rng.nextInt(5) == 0) null else string(rng.nextInt(80))
            }
            assertEquals(reference(domain, *fields), gameMetadataTupleDigest(domain, *fields))
        }
        for (n in listOf(0, 1, 2047, 2048, 2049, 4095, 4096, 4097, 1000000)) {
            val value = string(n)
            assertEquals(reference("large", value, "tail"), gameMetadataTupleDigest("large", value, "tail"))
        }
    }

    @Test fun separatorsNullMalformedUnicodeAndDomainDoNotAlias() {
        val aliases = listOf(
            arrayOf<String?>("a\u0000b", "c") to arrayOf<String?>("a", "b\u0000c"),
            arrayOf<String?>("a:b", "c") to arrayOf<String?>("a", "b:c"),
            arrayOf<String?>(null) to arrayOf<String?>(""),
            arrayOf<String?>("\ud800") to arrayOf<String?>("?"),
            arrayOf<String?>("\ud800") to arrayOf<String?>("\ud801"),
            arrayOf<String?>("a", "") to arrayOf<String?>("a"))
        for ((a, b) in aliases)
            assertNotEquals(gameMetadataTupleDigest("domain", *a), gameMetadataTupleDigest("domain", *b))
        assertNotEquals(gameMetadataTupleDigest("a", "b"), gameMetadataTupleDigest("b", "a"))
    }

    @Test fun productionLookupIdentityBindsSourcePathAndEveryQueryField() {
        val game = LibraryGame(fileId = "rom", folderId = "folder", sourceId = "nas",
            path = "Games/A.sfc", filename = "A.sfc", systemId = "snes", title = "A",
            internalTitle = null, size = 10, modified = 12, favorite = false, lastPlayed = 0)
        val query = GameMetadataQuery("snes", "A", "A.sfc", 10)
        val key = gameMetadataFingerprint(game, query)
        for (changed in listOf(game.copy(sourceId = "other"), game.copy(path = "Games/B.sfc"),
            game.copy(size = 11), game.copy(modified = 13), game.copy(datVersion = 2),
            game.copy(verifiedTitle = ""), game.copy(internalTitle = ""))) {
            assertNotEquals(key, gameMetadataFingerprint(changed, query))
        }
        for (changed in listOf(query.copy(systemId = "nes"), query.copy(title = "B"),
            query.copy(filename = "B.sfc"), query.copy(size = 11), query.copy(crc32 = ""),
            query.copy(serial = ""), query.copy(language = "de"), query.copy(region = "jp"),
            query.copy(canonicalTitle = ""), query.copy(providerGameId = ""))) {
            assertNotEquals(key, gameMetadataFingerprint(game, changed))
        }
        assertNotEquals(gameMetadataFingerprint(game, query.copy(title = "A\u0000B", filename = "C")),
            gameMetadataFingerprint(game, query.copy(title = "A", filename = "B\u0000C")))
        assertNotEquals(gameMetadataLookupFingerprint("a:b", "c"),
            gameMetadataLookupFingerprint("a", "b:c"))
        assertEquals(key, gameMetadataFingerprint(game.copy(title = "Renamed", favorite = true), query))
    }
}

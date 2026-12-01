package com.ambient.tv.games.metadata

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class GameMetadataUrlPolicyTest {
    @Test fun everyStoredUrlIsSanitizedIncludingArtworkAttributionMaps() {
        val unsafe = "https://api.screenscraper.fr/api2/mediaJeu.php?jeuid=42&devid=app-secret&DEV%50ASSWORD=password-secret&ssid=user-secret&sspassword=account-secret#token-secret"
        val metadata = GameMetadata(coverUrl = unsafe, backdropUrl = unsafe, titleScreenUrl = unsafe, sourceUrl = unsafe,
            artworkSources = mapOf("cover" to unsafe, "backdrop" to unsafe, "title" to unsafe, "unknown" to unsafe)).bounded()
        val safe = "https://api.screenscraper.fr/api2/mediaJeu.php?jeuid=42"
        assertEquals(safe, metadata.coverUrl)
        assertEquals(safe, metadata.backdropUrl)
        assertEquals(safe, metadata.titleScreenUrl)
        assertEquals(safe, metadata.sourceUrl)
        assertEquals(mapOf("cover" to safe, "backdrop" to safe, "title" to safe), metadata.artworkSources)
        assertFalse(Json.encodeToString(metadata).contains("secret"))
        assertEquals(metadata, metadata.bounded())
    }

    @Test fun encodedCaseVariantsAndAlternateQuerySeparatorsCannotHideSecrets() {
        val input = "https://example.org/image?id=7&API%5fKEY=secret;%2573sPassword=secret&x-api-key=secret&access%5Ftoken=secret&filename=public.png"
        assertEquals("https://example.org/image?id=7&filename=public.png", sanitizedGameMetadataUrl(input))
        assertEquals("https://example.org/image", sanitizedGameMetadataUrl("https://example.org/image?password=secret#secret"))
    }

    @Test fun userInfoAndNonWebSchemesAreRejectedAtTheSharedReadWriteBoundary() {
        for (value in listOf("https://user:secret@example.org/img", "https://user%3Asecret@example.org/img",
            "file:///sdcard/private.jpg", "content://private/image", "javascript:alert(1)", "//example.org/img",
            "https://example.org:0/img", "https://example.org:99999/img", "https://example.org/img\n?secret")) {
            assertNull(value, sanitizedGameMetadataUrl(value))
            assertNull(GameMetadata(coverUrl = value, sourceUrl = value).bounded().coverUrl)
        }
    }

    @Test fun publicAttributionUrlsRemainIndependentOfArtworkDownloadHostAllowlists() {
        val source = "http://museum.example/game?id=7&language=de"
        assertEquals(source, GameMetadata(sourceUrl = source).bounded().sourceUrl)
        assertNull(sanitizedGameMetadataUrl("https://example.org/" + "x".repeat(4096)))
        assertNull(sanitizedGameMetadataUrl("https://example.org/image?bad%=secret"))
    }

    @Test fun deeplyEncodedCredentialKeysFailClosedWithoutChangingPublicParameters() {
        fun encoded(value: String, depth: Int): String {
            var key = value.map { "%%%02X".format(it.code) }.joinToString("")
            repeat(depth - 1) { key = key.replace("%", "%25") }
            return key
        }
        for (depth in 1..48) {
            for (name in listOf("password", "API_KEY", "access-token", "sspassword")) {
                val key = encoded(name, depth)
                assertTrue(gameMetadataCredentialParameter(key))
                assertEquals("https://example.org/image?id=7&lang=de",
                    sanitizedGameMetadataUrl("https://example.org/image?id=7&$key=private&lang=de"))
            }
        }
        for (depth in 1..16) {
            val publicKey = encoded("filename", depth)
            assertFalse(gameMetadataCredentialParameter(publicKey))
            val url = "https://example.org/image?$publicKey=public.png"
            assertEquals(url, sanitizedGameMetadataUrl(url))
        }
        assertTrue(gameMetadataCredentialParameter(encoded("filename", 17)))
        assertTrue(gameMetadataCredentialParameter("%2525252500"))
        assertTrue(gameMetadataCredentialParameter("%GG"))
    }

    @Test fun signedObjectAndSessionCredentialsAreNeverPersisted() {
        val names = listOf("Signature", "sig", "Key-Pair-Id", "AWSAccessKeyId", "GoogleAccessId",
            "X-Amz-Credential", "X-Amz-Signature", "X-Amz-Security-Token",
            "X-Goog-Credential", "X-Goog-Signature", "X-Goog-Security-Token",
            "id_token", "bearer_token", "session_token", "session_id", "session_key",
            "security_token", "subscription-key", "Ocp-Apim-Subscription-Key", "X-Auth-Token", "X-Access-Token")
        val expected = "https://example.org/rom%5B1%5D.png?id=7&versionId=42&language=de"
        for (name in names) {
            var key = name
            repeat(21) { depth ->
                assertTrue(key, gameMetadataCredentialParameter(key))
                for (separator in listOf("&", ";")) {
                    val raw = "https://example.org/rom[1].png?id=7${separator}$key=private${separator}versionId=42${separator}language=de#secret"
                    assertEquals(key, expected, sanitizedGameMetadataUrl(raw))
                    val metadata = GameMetadata(coverUrl = raw, sourceUrl = raw).bounded()
                    assertEquals(expected, metadata.coverUrl)
                    assertEquals(expected, metadata.sourceUrl)
                    assertFalse(Json.encodeToString(metadata).contains("private"))
                    assertEquals(metadata, metadata.bounded())
                }
                key = if (depth == 0) name.map { "%%%02X".format(it.code) }.joinToString("")
                    else key.replace("%", "%25")
            }
        }
        for (key in listOf("filename", "versionId", "signatureFormat", "signatures", "sessionCount", "keyframe", "policy")) {
            val url = "https://example.org/img?$key=public"
            assertFalse(key, gameMetadataCredentialParameter(key))
            assertEquals(url, sanitizedGameMetadataUrl(url))
        }
    }

    @Test fun normalizedPathCannotExceedStoredUrlBudget() {
        val prefix = "https://example.org/"
        for (brackets in 0..64) {
            for (delta in -2..2) {
                val raw = prefix + "x".repeat(4096 - prefix.length - brackets * 3 + delta) + "[".repeat(brackets)
                val clean = sanitizedGameMetadataUrl(raw)
                if (raw.length <= 4096 && raw.length + 2 * brackets <= 4096) {
                    assertNotNull(clean)
                    assertTrue(clean!!.length <= 4096)
                    assertEquals(clean, sanitizedGameMetadataUrl(clean))
                } else {
                    assertNull(clean)
                }
            }
        }
        val raw = prefix + "[".repeat(1000) + "?token=" + "x".repeat(2000)
        assertEquals(prefix + "%5B".repeat(1000), sanitizedGameMetadataUrl(raw))
    }
}

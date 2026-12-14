package com.ambient.tv.data.browse

import android.app.Application
import android.content.Context
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class BrowseScopesTest {
    private fun oldHash(provider: String, fields: List<Any?>, language: String): String {
        val identity = fields.joinToString("\u0000") + "\u0000" + language
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        return "$provider:$hash"
    }

    @Test fun exactHistoricalEncodingIncludesNullsDelimitersAndUnicode() {
        val random = Random(642)
        val strings = listOf(null, "", "null", "false", "a\u0000b", "日本語", "ÄÖß", "https://host", "token")
        repeat(500) {
            fun string() = strings.random(random)
            val enabled = random.nextBoolean()
            val profile = string()
            val host = string().orEmpty()
            val port = random.nextInt()
            val https = random.nextBoolean()
            val token = string()
            val path = string().orEmpty()
            val user = string()
            val language = string().orEmpty()
            assertEquals(oldHash("plex", listOf(enabled, profile, host, port, https, token), language),
                browseScopeHash("plex", BrowseScopeInputs.Plex(enabled, profile, host, port, https, token), language))
            for (provider in listOf("jellyfin", "emby")) {
                assertEquals(oldHash(provider, listOf(enabled, profile, host, port, https, path, user, token), language),
                    browseScopeHash(provider, BrowseScopeInputs.MediaBrowser(enabled, profile, host, port, https, path, user, token), language))
            }
            assertEquals(oldHash("spotify", listOf(enabled, profile, user, token), language),
                browseScopeHash("spotify", BrowseScopeInputs.Spotify(enabled, profile, user, token), language))
            assertEquals(oldHash("tvheadend", listOf(host, port, https, user.orEmpty(), token.orEmpty()), language),
                browseScopeHash("tvheadend", BrowseScopeInputs.LiveTv(host, port, https, user.orEmpty(), token.orEmpty()), language))
            assertEquals(oldHash(host, listOf(host), language), browseScopeHash(host, BrowseScopeInputs.Other(host), language))
        }
    }

    @Test fun directWritesAndCapturedTokenChangesNeverReuseAnotherScope() {
        val context = RuntimeEnvironment.getApplication()
        val regular = context.getSharedPreferences("browse-scope-regular", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val credentials = context.getSharedPreferences("browse-scope-credentials", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        val p = AppPreferences(regular, regular)
        val tokens = TokenStore(credentials, p)
        val scopes = BrowseScopes(p, tokens)
        val providers = listOf("plex", "jellyfin", "emby", "spotify", "tvheadend", "files", "youtube")
        fun expected(provider: String, token: String? = null): String = oldHash(provider, when (provider) {
            "plex" -> listOf(p.plexEnabled, p.activeServerId, p.host, p.port, p.plexUseHttps, token)
            "jellyfin" -> listOf(p.jellyfinEnabled, p.activeJellyfinServerId, p.jellyfinHost, p.jellyfinPort, p.jellyfinUseHttps, p.jellyfinBasePath, p.jellyfinUserId, token)
            "emby" -> listOf(p.embyEnabled, p.activeEmbyServerId, p.embyHost, p.embyPort, p.embyUseHttps, p.embyBasePath, p.embyUserId, token)
            "spotify" -> listOf(p.spotifyEnabled, tokens.spotifyAccountName, tokens.spotifyWebClientId, tokens.spotifyWebRefreshToken)
            "tvheadend" -> listOf(p.tvheadendHost.trim().lowercase(), p.tvheadendPort, p.tvheadendUseHttps, p.tvheadendUsername, tokens.tvheadendPassword.orEmpty())
            else -> listOf(provider)
        }, p.metadataLanguageKey)
        fun checkAll() {
            for (provider in providers) {
                val token = when (provider) {
                    "plex" -> tokens.token
                    "jellyfin" -> tokens.jellyfinToken
                    "emby" -> tokens.embyToken
                    else -> null
                }
                val scope = scopes.forProvider(provider)
                assertEquals(expected(provider, token), scope)
                assertSame(scope, scopes.forProvider(provider))
            }
        }
        checkAll()
        p.host = "new.test"; p.port = 32401; p.plexUseHttps = true
        p.activeServerId = "profile-b"
        p.jellyfinHost = "jf.test"; p.jellyfinBasePath = "/jelly"
        p.jellyfinUserId = "user-b"; p.jellyfinEnabled = true
        p.embyHost = "emby.test"; p.embyUserId = "user-c"; p.embyEnabled = true
        p.tvheadendHost = "TVH.TEST"; p.tvheadendPort = 9982
        tokens.tvheadendPassword = "changed"
        tokens.spotifyAccountName = "another-account"
        tokens.spotifyWebClientId = "client-b"
        tokens.spotifyWebRefreshToken = "refresh-b"
        checkAll()
        for (provider in listOf("plex", "jellyfin", "emby")) {
            for (captured in listOf(null, "old-token", "new-token", "old-token", null)) {
                val scope = scopes.forMediaProviderToken(provider, captured)
                assertEquals(expected(provider, captured), scope)
                assertSame(scope, scopes.forMediaProviderToken(provider, captured))
            }
        }
        val before = scopes.forProvider("files")
        p.metadataLanguageKey = "de"
        checkAll()
        assertNotEquals(before, scopes.forProvider("files"))
    }
}

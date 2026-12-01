package com.ambient.tv.data.browse

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BrowseScopes @Inject constructor(private val preferences: AppPreferences, private val tokens: TokenStore) {
    private data class Memo(val inputs: BrowseScopeInputs, val language: String, val scope: String)
    private val memo = mutableMapOf<String, Memo>()

    @Synchronized fun forProvider(provider: String): String {
        val token = when (provider) {
            "plex" -> tokens.token
            "jellyfin" -> tokens.jellyfinToken
            "emby" -> tokens.embyToken
            else -> null
        }
        return scoped(provider, token)
    }

    /** The exact credential selected for a request must also be the one in its cache scope. */
    @Synchronized fun forMediaProviderToken(provider: String, token: String?): String {
        require(provider == "plex" || provider == "jellyfin" || provider == "emby")
        return scoped(provider, token)
    }

    private fun scoped(provider: String, mediaToken: String?): String {
        val p = preferences
        // Read the live fields even on hits. Preference callbacks can lag a credential
        // write, and an explicitly captured token need not be the active account's token.
        val inputs = when (provider) {
            "plex" -> BrowseScopeInputs.Plex(p.plexEnabled, p.activeServerId, p.host, p.port, p.plexUseHttps, mediaToken)
            "jellyfin" -> BrowseScopeInputs.MediaBrowser(p.jellyfinEnabled, p.activeJellyfinServerId, p.jellyfinHost, p.jellyfinPort, p.jellyfinUseHttps, p.jellyfinBasePath, p.jellyfinUserId, mediaToken)
            "emby" -> BrowseScopeInputs.MediaBrowser(p.embyEnabled, p.activeEmbyServerId, p.embyHost, p.embyPort, p.embyUseHttps, p.embyBasePath, p.embyUserId, mediaToken)
            "spotify" -> BrowseScopeInputs.Spotify(p.spotifyEnabled, tokens.spotifyAccountName, tokens.spotifyWebClientId, tokens.spotifyWebRefreshToken)
            // Not the enabled flag: disabling deletes the scope explicitly (TvheadendRepository.clearPersistentCache).
            "tvheadend" -> BrowseScopeInputs.LiveTv(p.tvheadendHost.trim().lowercase(), p.tvheadendPort, p.tvheadendUseHttps, p.tvheadendUsername, tokens.tvheadendPassword.orEmpty())
            else -> BrowseScopeInputs.Other(provider)
        }
        val language = p.metadataLanguageKey
        val cached = memo[provider]
        if (cached != null && cached.language == language && cached.inputs == inputs) return cached.scope
        return browseScopeHash(provider, inputs, language).also { memo[provider] = Memo(inputs, language, it) }
    }
}

/** Typed equality avoids rebuilding historical serialized identities on unchanged reads.
 * Fields and their order must remain identical to existing on-disk scope keys.
 */
internal sealed interface BrowseScopeInputs {
    fun fields(): List<Any?>

    data class Plex(
        val enabled: Boolean, val profile: String?, val host: String, val port: Int,
        val https: Boolean, val token: String?,
    ) : BrowseScopeInputs {
        override fun fields(): List<Any?> = listOf(enabled, profile, host, port, https, token)
    }

    data class MediaBrowser(
        val enabled: Boolean, val profile: String?, val host: String, val port: Int,
        val https: Boolean, val basePath: String, val user: String?, val token: String?,
    ) : BrowseScopeInputs {
        override fun fields(): List<Any?> = listOf(enabled, profile, host, port, https, basePath, user, token)
    }

    data class Spotify(
        val enabled: Boolean, val account: String?, val client: String?, val token: String?,
    ) : BrowseScopeInputs {
        override fun fields(): List<Any?> = listOf(enabled, account, client, token)
    }

    data class LiveTv(
        val host: String, val port: Int, val https: Boolean, val username: String, val password: String,
    ) : BrowseScopeInputs {
        override fun fields(): List<Any?> = listOf(host, port, https, username, password)
    }

    data class Other(val provider: String) : BrowseScopeInputs {
        override fun fields(): List<Any?> = listOf(provider)
    }
}

internal fun browseScopeHash(provider: String, inputs: BrowseScopeInputs, language: String): String {
    val identity = inputs.fields().joinToString("\u0000") + "\u0000" + language
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
    val hex = "0123456789abcdef"
    return buildString(provider.length + 65) {
        append(provider); append(':')
        for (byte in digest) {
            val value = byte.toInt() and 255
            append(hex[value ushr 4]); append(hex[value and 15])
        }
    }
}

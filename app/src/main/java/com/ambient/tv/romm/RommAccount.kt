package com.ambient.tv.romm

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** How requests prove who is asking. */
sealed interface RommAuth {
    fun header(): String

    /** A RomM client or device token. */
    data class Token(val token: String) : RommAuth {
        override fun header() = "Bearer $token"
        override fun toString() = "Token(…)"
    }

    /** User name and password, sent as HTTP Basic (every RomM version accepts it). */
    data class Basic(val username: String, val password: String) : RommAuth {
        override fun header(): String = Credentials.basic(username, password, Charsets.UTF_8)
        override fun toString() = "Basic($username, …)"
    }
}

/**
 * A signed-in RomM server. [serverKey] separates the data of different servers and accounts on
 * this device (game cache, save states, saves, firmware), so changing the server never mixes them.
 */
data class RommAccount(
    val baseUrl: HttpUrl, val auth: RommAuth, val username: String,
    private val legacyNamespaceOwner: String = "",
) {
    val serverKey: String by lazy { RommNamespace.select(baseUrl.toString(), username, legacyNamespaceOwner) }
}

/** Game ids of RomM titles: `romm:<serverKey>:<romId>`. Never a Files key, never a media id. */
object RommKeys {
    const val PREFIX = "romm:"

    fun owns(id: String?): Boolean = id != null && id.startsWith(PREFIX)

    fun fileId(serverKey: String, romId: Long): String = "$PREFIX$serverKey:$romId"

    /** (serverKey, romId) of a RomM game id, or null for any other id. */
    fun parse(id: String?): Pair<String, Long>? {
        if (!owns(id)) return null
        val parts = id!!.split(':')
        if (parts.size != 3 || !validServerKey(parts[1])) return null
        val rom = parts[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
        return parts[1] to rom
    }

    fun serverKey(baseUrl: HttpUrl, username: String): String = RommNamespace.exact(baseUrl.toString(), username)

    fun validServerKey(key: String): Boolean = RommNamespace.valid(key)

    /** Whether two typed addresses lead to the same RomM (scheme, host, port and path). */
    fun sameAddress(a: String, b: String): Boolean {
        val first = normalizeUrl(a) ?: return a.trim() == b.trim()
        val second = normalizeUrl(b) ?: return false
        // HttpUrl canonicalizes scheme, host and default port; the endpoint path is case-sensitive.
        return first == second
    }

    /**
     * The address as typed ("romm.local:8080", "https://games.example/romm/") made into the base of
     * the web interface: scheme added, trailing slash and a pasted "/api" removed.
     */
    fun normalizeUrl(input: String): HttpUrl? = normalizeUrl(input, legacyApiSuffix = false)

    /** Preserve a verified base whose literal final segment is itself "api".
     * The stored address is parsed again when opening an account. */
    internal fun storedEndpoint(baseUrl: HttpUrl): String {
        val base = baseUrl.toString().trimEnd('/')
        return if (baseUrl.pathSegments.lastOrNull() == "api") "$base/api" else base
    }

    /** Only for determining the endpoint actually used before the namespace upgrade. */
    internal fun legacyNormalizedUrl(input: String): HttpUrl? = normalizeUrl(input, legacyApiSuffix = true)

    private fun normalizeUrl(input: String, legacyApiSuffix: Boolean): HttpUrl? {
        val trimmed = input.trim().trimEnd('/')
        if (trimmed.isBlank()) return null
        val withScheme = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(trimmed)) trimmed else "http://$trimmed"
        val url = withScheme.toHttpUrlOrNull() ?: return null
        if (url.scheme != "http" && url.scheme != "https") return null
        val segments = url.pathSegments.filter(String::isNotBlank).toMutableList()
        if (segments.lastOrNull()?.equals("api", ignoreCase = legacyApiSuffix) == true) segments.removeAt(segments.lastIndex)
        return url.newBuilder().query(null).fragment(null).encodedPath("/").apply {
            segments.forEach { addPathSegment(it) }
        }.build()
    }
}

/**
 * Bind the legacy namespace only to the locally configured identity that already
 * has sign-in credentials. Run before the first profile replacement/restore.
 * Other old directories have no trustworthy owner metadata: leave them intact,
 * but never adopt them implicitly when a different account signs in.
 */
internal fun initializeRommLegacyNamespace(preferences: AppPreferences, tokens: TokenStore): String =
    preferences.initializeRommLegacyNamespaceOwner {
        val storedAddress = preferences.rommServerUrl
        val url = RommKeys.legacyNormalizedUrl(storedAddress)
        val name = preferences.rommUsername
        val hasCredentials = when (preferences.rommAuthMode) {
            "token" -> !tokens.rommToken.isNullOrBlank()
            "basic" -> tokens.rommPassword != null
            else -> false
        }
        if (url == null || name.isBlank() || !hasCredentials) "" to null
        else {
            // A pre-upgrade backup could have stored /API even though the old client
            // sent requests to its parent. Do not send that credential to a different
            // case-sensitive path. Preserve the old namespace and require sign-in.
            val endpointToReauthenticate = RommKeys.storedEndpoint(url).takeIf {
                url != RommKeys.normalizeUrl(storedAddress)
            }
            RommKeys.serverKey(url, name) to endpointToReauthenticate
        }
    }

/** Settings of the RomM system; the secret is kept in the encrypted [TokenStore]. */
@Singleton
class RommAccountStore @Inject constructor(
    private val preferences: AppPreferences,
    private val tokens: TokenStore,
) {
    /** Shared with backup restoration; also retires requests when it changes the account. */
    val changes: StateFlow<Long> = preferences.rommIdentityRevision.asStateFlow()

    internal fun captureOwner(): RommCatalogOwner<RommAccount>? =
        captureRommCatalogOwner({ changes.value }, ::account) { it.serverKey }

    internal fun isCurrent(owner: RommCatalogOwner<RommAccount>): Boolean =
        owner.isCurrent({ changes.value }, ::account)

    @Synchronized
    internal fun publishIfCurrent(owner: RommCatalogOwner<RommAccount>, block: () -> Unit): Boolean =
        synchronized(preferences.rommIdentityLock) {
            if (!isCurrent(owner)) false else { block(); true }
        }

    /** The signed-in server, or null while RomM is off, has no address or no sign-in. */
    @Synchronized
    fun account(): RommAccount? = synchronized(preferences.rommIdentityLock) {
        if (!preferences.rommEnabled) null else configuredAccount()
    }

    /** Like [account], but also while the system is switched off (the settings page tests it). */
    @Synchronized
    fun configuredAccount(): RommAccount? = synchronized(preferences.rommIdentityLock) {
        // An unsigned-in device has no legacy identity to bind on an account read.
        // Sign-in and restore still initialize the marker before replacing settings.
        when (preferences.rommAuthMode) {
            "token", "basic" -> Unit
            else -> return@synchronized null
        }
        // The one-time migration can retire credentials and correct the stored endpoint.
        // Read admission and identity only after it commits.
        val legacyOwner = try { initializeRommLegacyNamespace(preferences, tokens) }
        catch (_: java.io.IOException) { return@synchronized null }
        val url = RommKeys.normalizeUrl(preferences.rommServerUrl) ?: return@synchronized null
        val username = preferences.rommUsername.takeIf(String::isNotBlank) ?: return@synchronized null
        val auth = when (preferences.rommAuthMode) {
            "token" -> tokens.rommToken?.takeIf(String::isNotBlank)?.let { RommAuth.Token(it) }
            "basic" -> tokens.rommPassword?.let { password -> RommAuth.Basic(username, password) }
            else -> null
        } ?: return@synchronized null
        RommAccount(url, auth, username, legacyOwner)
    }

    val enabled: Boolean get() = preferences.rommEnabled
    val serverUrl: String get() = preferences.rommServerUrl
    val username: String get() = preferences.rommUsername
    val serverVersion: String get() = preferences.rommServerVersion
    val deviceId: String get() = preferences.rommDeviceId

    @Synchronized
    fun setEnabled(value: Boolean) {
        synchronized(preferences.rommIdentityLock) { preferences.rommEnabled = value }
        preferences.notifyRommIdentityChanged()
    }

    /** Stores a verified sign-in. */
    @Synchronized
    fun signedIn(baseUrl: HttpUrl, auth: RommAuth, username: String, version: String) {
        require(username.isNotBlank()) { "RomM did not return an account name" }
        synchronized(preferences.rommIdentityLock) {
            initializeRommLegacyNamespace(preferences, tokens)
            // Disable the old credential before changing its endpoint or owner.
            preferences.rommAuthMode = ""
            preferences.rommServerUrl = RommKeys.storedEndpoint(baseUrl)
            preferences.rommUsername = username
            preferences.rommServerVersion = version
            when (auth) {
                is RommAuth.Token -> {
                    tokens.rommToken = auth.token
                    tokens.rommPassword = null
                    preferences.rommAuthMode = "token"
                }
                is RommAuth.Basic -> {
                    tokens.rommPassword = auth.password
                    tokens.rommToken = null
                    preferences.rommAuthMode = "basic"
                }
            }
            preferences.rommEnabled = true
        }
        preferences.notifyRommIdentityChanged()
    }

    @Synchronized
    fun signOut() {
        synchronized(preferences.rommIdentityLock) {
            initializeRommLegacyNamespace(preferences, tokens)
            preferences.rommAuthMode = ""
            tokens.rommToken = null
            tokens.rommPassword = null
        }
        preferences.notifyRommIdentityChanged()
    }
}

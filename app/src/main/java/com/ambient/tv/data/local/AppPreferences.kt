package com.ambient.tv.data.local

import com.ambient.tv.games.library.GameLibraryViewModes
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import androidx.core.content.edit
import com.ambient.tv.domain.model.ServerProfile
import com.ambient.tv.domain.model.JellyfinServerProfile
import com.ambient.tv.domain.model.EmbyServerProfile
import com.ambient.tv.network.NetworkEndpoint
import com.ambient.tv.ui.theme.normalizedAccentKey
import com.ambient.tv.vpn.WireGuardProfile
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

@Singleton
class AppPreferences @Inject constructor(
    @RegularPrefs private val prefs: SharedPreferences,
    @TitleSettingsPrefs private val titlePrefs: SharedPreferences = prefs,
) {
    private val json = Json { ignoreUnknownKeys = true }
    /** Optional game catalogue provider; secrets are in TokenStore, never this JSON. */
    var gameMetadataOptions: com.ambient.tv.games.metadata.GameMetadataOptions
        get() = runCatching {
            json.decodeFromString<com.ambient.tv.games.metadata.GameMetadataOptions>(
                prefs.getString("game_metadata_options", "{}") ?: "{}")
        }.getOrDefault(com.ambient.tv.games.metadata.GameMetadataOptions()).normalized()
        set(value) = prefs.edit { putString("game_metadata_options", json.encodeToString(value.normalized())) }
    /** Optional weather module; empty map provider IDs require an explicit user choice. */
    var weatherSettings: com.ambient.tv.data.weather.WeatherSettings
        get() = runCatching {
            json.decodeFromString<com.ambient.tv.data.weather.WeatherSettings>(prefs.getString("weather_settings", "{}")!!)
        }.getOrDefault(com.ambient.tv.data.weather.WeatherSettings()).normalized()
        set(value) = prefs.edit { putString("weather_settings", json.encodeToString(value.normalized())) }

    /** Media servers the "Continue watching · all systems" Home row takes titles from (default: all). */
    var allContinueSystems: Set<String>
        get() = prefs.getStringSet("all_continue_systems", null)?.toSet() ?: ALL_CONTINUE_DEFAULT_SYSTEMS
        set(value) = prefs.edit { putStringSet("all_continue_systems", value.toSet()) }

    /**
     * YouTube "Watch on TV": linked phones may send YouTube videos to this app (off by default).
     * Device-local receiver permission; not transferred by backup or settings sharing.
     */
    var youtubeTvLinkEnabled: Boolean
        get() = prefs.getBoolean("youtube_tv_link_enabled", false)
        set(value) = prefs.edit { putBoolean("youtube_tv_link_enabled", value) }

    /** Show the filter bar on library pages. */
    var filterBarShown: Boolean
        get() = prefs.getBoolean("filter_bar_shown", true)
        set(value) = prefs.edit { putBoolean("filter_bar_shown", value) }

    /** Diagnostic log for release builds (Settings → Diagnostics); off by default, device-local. */
    var diagnosticLogEnabled: Boolean
        get() = prefs.getBoolean("diagnostic_log_enabled", false)
        set(value) = prefs.edit { putBoolean("diagnostic_log_enabled", value) }

    /** Receiver identity is device-local, like its UDN and trusted senders. */
    var dlnaRendererName: String
        get() = prefs.getString("dlna_renderer_name", "").orEmpty()
        set(value) = prefs.edit { putString("dlna_renderer_name", value.trim().take(80)) }

    /**
     * DLNA MediaRenderer: other apps on the LAN may send media to this app (off by default).
     * Device-local receiver permission; not transferred by backup or settings sharing.
     */
    var dlnaRendererEnabled: Boolean
        get() = prefs.getBoolean("dlna_renderer_enabled", false)
        set(value) = prefs.edit { putBoolean("dlna_renderer_enabled", value) }
    /**
     * Ask before playing from a sender not marked "always".
     * Device-local receiver permission; not transferred by backup or settings sharing.
     */
    var dlnaRendererAsk: Boolean
        get() = prefs.getBoolean("dlna_renderer_ask", true)
        set(value) = prefs.edit { putBoolean("dlna_renderer_ask", value) }
    /** Senders (app and address, as the renderer prompt shows them) allowed without asking. */
    var dlnaRendererTrusted: Set<String>
        get() = prefs.getStringSet("dlna_renderer_trusted", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet("dlna_renderer_trusted", value.toSet()) }
    /** Stable UPnP device id, so control points keep recognizing this renderer. */
    val dlnaRendererUdn: String
        @Synchronized get() = prefs.getString("dlna_renderer_udn", null) ?: "uuid:${java.util.UUID.randomUUID()}".also {
            prefs.edit { putString("dlna_renderer_udn", it) }
        }

    /** Watch Next and preview channels on the Android TV home screen. */
    var launcherIntegrationEnabled: Boolean
        get() = prefs.getBoolean("launcher_integration_enabled", true)
        set(value) = prefs.edit { putBoolean("launcher_integration_enabled", value) }

    var trailersEnabled: Boolean
        get() = prefs.getBoolean("trailers_enabled", true)
        set(value) = prefs.edit { putBoolean("trailers_enabled", value) }
    var trailerLanguage: String
        get() = prefs.getString("trailer_language", "auto").orEmpty().takeIf { it in setOf("auto", "de", "en") } ?: "auto"
        set(value) = prefs.edit { putString("trailer_language", value) }

    /** Custom display names per system key; see [SystemNameOverrides]. */
    var systemNames: Map<String, String>
        get() = runCatching { json.decodeFromString<Map<String, String>>(prefs.getString("system_names", "{}")!!) }
            .getOrDefault(emptyMap()).let(SystemNameOverrides::normalized)
        set(value) {
            val names = SystemNameOverrides.normalized(value)
            prefs.edit { putString("system_names", json.encodeToString(names)) }
            SystemNameOverrides.names = names
        }

    init {
        if (!prefs.getBoolean(KEY_SYSTEM_NAMES_LABEL_CLEANUP, false)) {
            val stored = systemNames
            val cleaned = SystemNameOverrides.withoutLegacyLabelCopies(stored)
            if (cleaned != stored) prefs.edit { putString("system_names", json.encodeToString(cleaned)) }
            prefs.edit { putBoolean(KEY_SYSTEM_NAMES_LABEL_CLEANUP, true) }
        }
        SystemNameOverrides.names = systemNames
        if (!prefs.getBoolean(KEY_SECTION_VIEWS_DEFAULT_POSTER, false)) {
            val stored = prefs.all.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap()
            prefs.edit {
                withPosterSectionViews(stored).forEach { (key, value) -> if (stored[key] != value) putString(key, value) }
                putBoolean(KEY_SECTION_VIEWS_DEFAULT_POSTER, true)
            }
        }
    }

    /** Main-menu entries that have a divider below them (menu editor). Missing key = none. */
    var sidebarDividersAfter: Set<String>
        // Ids of systems that no longer exist are dropped on load; keep the global destinations.
        get() = prefs.getString("sidebar_dividers_after", "").orEmpty().split(',')
            .filter { it in SystemNameOverrides.KEYS || it in setOf("search", "home", "weather") }.toSet()
        set(value) = prefs.edit { putString("sidebar_dividers_after", value.filter { it.isNotBlank() }.sorted().joinToString(",")) }

    /**
     * Per-system entry order of the menu (system id -> entry ids, e.g. "plex" -> ["plex:home", …]).
     * Unknown systems are dropped on load; unknown entry ids are ignored when the menu is built.
     */
    var sidebarEntryOrder: Map<String, List<String>>
        get() = decodeLevelMap(prefs.getString("sidebar_entry_order", null))
        set(value) = prefs.edit { putString("sidebar_entry_order", encodeLevelMap(value)) }

    /** Per-system entry ids with a divider below them (same keys as [sidebarEntryOrder]). */
    var sidebarEntryDividers: Map<String, List<String>>
        get() = decodeLevelMap(prefs.getString("sidebar_entry_dividers", null))
        set(value) = prefs.edit { putString("sidebar_entry_dividers", encodeLevelMap(value)) }

    private fun decodeLevelMap(raw: String?): Map<String, List<String>> = raw?.let {
        runCatching { Json.decodeFromString<Map<String, List<String>>>(it) }.getOrNull()
    }.orEmpty().filterKeys { it in SystemNameOverrides.KEYS }
        .mapValues { (_, ids) -> ids.filter { it.isNotBlank() }.distinct() }
        .filterValues { it.isNotEmpty() }

    private fun encodeLevelMap(value: Map<String, List<String>>): String =
        Json.encodeToString<Map<String, List<String>>>(value.filterValues { it.isNotEmpty() }.toSortedMap().toMap(LinkedHashMap()))

    var sidebarSystemOrder: List<String>
        get() {
            val known = SystemNameOverrides.KEYS
            val saved = prefs.getString("sidebar_system_order", "").orEmpty().split(',').filter { it in known }.distinct()
            return saved + known.filterNot { it in saved }
        }
        set(value) = prefs.edit { putString("sidebar_system_order", value.distinct().joinToString(",")) }

    var filesEnabled: Boolean
        get() = prefs.getBoolean("files_enabled", false)
        set(value) = prefs.edit { putBoolean("files_enabled", value) }

    // Photo viewer / slideshow (all systems).
    var photoSlideshowIntervalSeconds: Int
        get() = prefs.getInt("photo_slideshow_interval", 6).coerceIn(3, 60)
        set(value) = prefs.edit { putInt("photo_slideshow_interval", value.coerceIn(3, 60)) }
    /** "fade", "slide", "none" */
    var photoTransitionKey: String
        get() = prefs.getString("photo_transition", "fade").orEmpty().ifBlank { "fade" }
        set(value) = prefs.edit { putString("photo_transition", value) }
    var photoKenBurns: Boolean
        get() = prefs.getBoolean("photo_ken_burns", false)
        set(value) = prefs.edit { putBoolean("photo_ken_burns", value) }
    var photoShuffle: Boolean
        get() = prefs.getBoolean("photo_shuffle", false)
        set(value) = prefs.edit { putBoolean("photo_shuffle", value) }
    var photoIncludeSubfolders: Boolean
        get() = prefs.getBoolean("photo_include_subfolders", false)
        set(value) = prefs.edit { putBoolean("photo_include_subfolders", value) }
    var photoSortKey: String
        get() = prefs.getString("photo_sort", "date_desc").orEmpty().ifBlank { "date_desc" }
        set(value) = prefs.edit { putString("photo_sort", value) }
    var photoShowInfo: Boolean
        get() = prefs.getBoolean("photo_show_info", false)
        set(value) = prefs.edit { putBoolean("photo_show_info", value) }
    /** Album key used by the "photos" screensaver mode; blank = recent photos of all libraries. */
    var screensaverPhotoAlbumKey: String
        get() = prefs.getString("screensaver_photo_album", "").orEmpty()
        set(value) = prefs.edit { putString("screensaver_photo_album", value) }
    var screensaverPhotoAlbumTitle: String
        get() = prefs.getString("screensaver_photo_album_title", "").orEmpty()
        set(value) = prefs.edit { putString("screensaver_photo_album_title", value) }

    internal val fileSourceLock = Any()

    /** Device-local incarnations of file sources; never part of settings backup/TV sync. */
    internal val filePlaybackScopes: Map<String, String>
        get() = runCatching {
            decodeCached("file_playback_scopes", prefs.getString("file_playback_scopes", "{}") ?: "{}") {
                json.decodeFromString<Map<String, String>>(it)
            }
        }.getOrDefault(emptyMap())

    /** Seed old installations without treating their existing sources as newly imported ones. */
    internal fun ensureFilePlaybackScopes(): Map<String, String> = synchronized(fileSourceLock) {
        val existing = filePlaybackScopes
        val next = fileSources.associate { it.id to (existing[it.id]?.takeIf(String::isNotBlank) ?: UUID.randomUUID().toString()) }
        if (next != existing) prefs.edit { putString("file_playback_scopes", json.encodeToString(next)) }
        next
    }

    /**
     * Profiles, Home rows and file sources are JSON lists read on many UI paths. Decoding is
     * reused while the stored string is unchanged; the parsed lists are immutable.
     */
    // Each entry is keyed by the exact stored string, including direct writes and backup imports.
    // Profile/source readers cache normalized, read-only snapshots, not just decoded JSON.
    private val decodedLists = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Any?>>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> decodeCached(key: String, raw: String, decode: (String) -> T): T {
        decodedLists[key]?.let { (cachedRaw, value) -> if (cachedRaw == raw) return value as T }
        return decode(raw).also { decodedLists[key] = raw to it }
    }

    /** Cheap, synchronous invalidation for cached host/WOL routing after any settings write. */
    internal fun connectivityConfigurationKey() = com.ambient.tv.connectivity.EndpointConfigurationKey.read(prefs)

    /**
     * Portable Games view configuration (unlike each device's disk catalog or SAF grants).
     * Keep keys explicit so a malformed/old backup cannot inject arbitrary preferences.
     */
    var gameLibraryOptions: Map<String, String>
        get() = mapOf(
            "view" to (prefs.getString("game_library_view_style", "grid") ?: "grid"),
            "title" to (prefs.getString("game_library_title_style", "auto") ?: "auto"),
            "grid" to prefs.getInt(GameLibraryViewModes.COVER_DENSITY_KEY, 8).toString(),
            "landscapeGrid" to prefs.getInt(GameLibraryViewModes.LANDSCAPE_DENSITY_KEY, 8).toString(),
            "list" to prefs.getInt("game_library_list_rows", 7).toString(),
            "sort" to (prefs.getString("game_library_sort", "name") ?: "name"),
            "descending" to prefs.getBoolean("game_library_descending", false).toString(),
        ) + prefs.all.entries.asSequence().mapNotNull { (key, value) ->
            val section = key.removePrefix("${GameLibraryViewModes.VIEW_KEY}.")
            if (GameLibraryViewModes.scopedKey(section) != key || value !is String || value !in GameLibraryViewModes.values) null
            else "view.$section" to value
        }.take(1000).toMap()
        set(settings) {
            prefs.edit {
                settings["view"]?.takeIf { it in GameLibraryViewModes.values }?.let { putString(GameLibraryViewModes.VIEW_KEY, it) }
                settings.asSequence().filter { it.key.startsWith("view.") }.take(1000).forEach { (key, value) ->
                    val scoped = GameLibraryViewModes.scopedKey(key.removePrefix("view."))
                    if (scoped != null && value in GameLibraryViewModes.values) putString(scoped, value)
                }
                settings["title"]?.takeIf { it in setOf("auto", "internal", "filename") }?.let { putString("game_library_title_style", it) }
                settings["grid"]?.toIntOrNull()?.let { putInt(GameLibraryViewModes.COVER_DENSITY_KEY, it.coerceIn(4, 12)) }
                settings["landscapeGrid"]?.toIntOrNull()?.let { putInt(GameLibraryViewModes.LANDSCAPE_DENSITY_KEY, it.coerceIn(4, 12)) }
                settings["list"]?.toIntOrNull()?.let { putInt("game_library_list_rows", it.coerceIn(4, 10)) }
                settings["sort"]?.takeIf { it in setOf("name", "system", "recent") }?.let { putString("game_library_sort", it) }
                settings["descending"]?.toBooleanStrictOrNull()?.let { putBoolean("game_library_descending", it) }
            }
        }

    /** Portable user changes; scanner metadata and ROM payloads remain on each device. */
    var gameLibraryOverrides: List<com.ambient.tv.games.library.GamePortableState>
        get() = runCatching {
            json.decodeFromString<List<com.ambient.tv.games.library.GamePortableState>>(
                prefs.getString("game_library_overrides", "[]") ?: "[]")
        }.getOrDefault(emptyList()).distinctBy { it.sourceId to it.path }.takeLast(5000)
            .map { it.copy(metadata = it.metadata?.bounded()) }
        set(value) = prefs.edit {
            putString("game_library_overrides", json.encodeToString(
                value.distinctBy { it.sourceId to it.path }.takeLast(5000)
                    .map { it.copy(metadata = it.metadata?.bounded()) }))
        }

    /** Game collections refer to existing FileSource IDs: never duplicate NAS logins/WOL. */
    var gameLibraryFolders: List<com.ambient.tv.games.library.GameLibraryFolder>
        get() = runCatching {
            json.decodeFromString<List<com.ambient.tv.games.library.GameLibraryFolder>>(
                prefs.getString("game_library_folders", "[]") ?: "[]")
        }.getOrDefault(emptyList()).take(200)
        set(value) = prefs.edit { putString("game_library_folders", json.encodeToString(value.take(200))) }

    var fileSources: List<com.ambient.tv.data.files.FileSource>
        get() = runCatching {
            decodeCached("file_sources", prefs.getString("file_sources", "[]")!!) {
                java.util.Collections.unmodifiableList(json.decodeFromString<List<com.ambient.tv.data.files.FileSource>>(it)
                    .mapNotNull { source -> runCatching { source.validated() }.getOrNull() }.distinctBy { source -> source.id }.take(50))
            }
        }.getOrDefault(emptyList())
        set(value) = synchronized(fileSourceLock) {
            val next = value.map { it.validated() }.distinctBy { it.id }.take(50)
            val previous = fileSources.associateBy { it.id }
            val reusable = next.filter { previous[it.id]?.sameLocation(it) == true }.map { it.id }.toSet()
            val oldScopes = filePlaybackScopes
            val scopes = next.associate { source -> source.id to (
                oldScopes[source.id]?.takeIf { source.id in reusable && it.isNotBlank() } ?: UUID.randomUUID().toString()
            ) }
            // A source ID can survive an edit/import while its NAS/share/root changes. Never
            // apply the old path's favorite or playback position to a different filesystem.
            val favorites = if (prefs.contains("file_favorites")) runCatching {
                json.decodeFromString<List<com.ambient.tv.data.files.FileEntry>>(prefs.getString("file_favorites", "[]")!!)
            }.getOrNull()?.filter { it.sourceId in reusable }?.takeLast(300) else null
            val history = if (prefs.contains("file_history")) runCatching {
                json.decodeFromString<List<com.ambient.tv.data.files.FileHistory>>(prefs.getString("file_history", "[]")!!)
            }.getOrNull()?.filter { it.entry.sourceId in reusable }?.take(500) else null
            // ROM directory assignments must not follow an ID to a different NAS/share/root.
            // Full backup imports restore their validated folder links after the source list.
            val retainedGames = gameLibraryFolders.filter { it.sourceId in reusable }
            val retainedGameOverrides = gameLibraryOverrides.filter { it.sourceId in reusable }
            prefs.edit {
                putString("file_sources", json.encodeToString(next))
                // Atomic with the source list: queued row writes carry the old scope and are
                // ineligible even if the same ID is removed and re-added before SQL catches up.
                putString("file_playback_scopes", json.encodeToString(scopes))
                favorites?.let { putString("file_favorites", json.encodeToString(it)) }
                history?.let { putString("file_history", json.encodeToString(it)) }
                // Preserve unreadable originals and their old identities for transactional
                // recovery. A later import/re-add cannot stamp them with a new source scope.
                if (favorites == null && prefs.contains("file_favorites") && !prefs.contains("file_favorites_legacy_scopes"))
                    putString("file_favorites_legacy_scopes", json.encodeToString(oldScopes))
                if (history == null && prefs.contains("file_history") && !prefs.contains("file_history_legacy_scopes"))
                    putString("file_history_legacy_scopes", json.encodeToString(oldScopes))
                putString("game_library_folders", json.encodeToString(retainedGames))
                putString("game_library_overrides", json.encodeToString(retainedGameOverrides))
            }
        }

    var plexEnabled: Boolean
        get() = prefs.getBoolean(KEY_PLEX_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_PLEX_ENABLED, value) }

    var jellyfinEnabled: Boolean
        get() = prefs.getBoolean(KEY_JELLYFIN_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_JELLYFIN_ENABLED, value) }

    var jellyfinHost: String
        get() = prefs.getString(KEY_JELLYFIN_HOST, "") ?: ""
        set(value) = prefs.edit { putString(KEY_JELLYFIN_HOST, NetworkEndpoint.normalizeHost(value)) }

    var jellyfinPort: Int
        get() = NetworkEndpoint.validPortOrDefault(prefs.getInt(KEY_JELLYFIN_PORT, DEFAULT_JELLYFIN_PORT), DEFAULT_JELLYFIN_PORT)
        set(value) = prefs.edit { putInt(KEY_JELLYFIN_PORT, NetworkEndpoint.validPortOrDefault(value, DEFAULT_JELLYFIN_PORT)) }

    var jellyfinUseHttps: Boolean
        get() = prefs.getBoolean(KEY_JELLYFIN_HTTPS, false)
        set(value) = prefs.edit { putBoolean(KEY_JELLYFIN_HTTPS, value) }

    var jellyfinBasePath: String
        get() = prefs.getString(KEY_JELLYFIN_BASE_PATH, "") ?: ""
        set(value) = prefs.edit { putString(KEY_JELLYFIN_BASE_PATH, normalizeBasePath(value)) }

    var wireGuardEnabled: Boolean
        get() = prefs.getBoolean(KEY_WG_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_WG_ENABLED, value) }

    fun wireGuardProfile(): WireGuardProfile? =
        prefs.getString(KEY_WG_PROFILE, null)?.let { raw ->
            runCatching { json.decodeFromString<WireGuardProfile>(raw).normalized() }.getOrNull()
        }?.takeIf { it.ready() }

    var wireGuardPlexEnabled: Boolean
        get() = prefs.getBoolean(KEY_WG_PLEX, false)
        set(value) = prefs.edit { putBoolean(KEY_WG_PLEX, value) }

    var wireGuardJellyfinEnabled: Boolean
        get() = prefs.getBoolean(KEY_WG_JELLYFIN, false)
        set(value) = prefs.edit { putBoolean(KEY_WG_JELLYFIN, value) }

    var wireGuardTvheadendEnabled: Boolean
        get() = prefs.getBoolean(KEY_WG_TVHEADEND, false)
        set(value) = prefs.edit { putBoolean(KEY_WG_TVHEADEND, value) }

    fun setWireGuardProfile(profile: WireGuardProfile?) {
        prefs.edit {
            if (profile == null) remove(KEY_WG_PROFILE) else putString(KEY_WG_PROFILE, json.encodeToString(profile.normalized()))
        }
    }

    var jellyfinMacAddress: String?
        get() = prefs.getString(KEY_JELLYFIN_MAC, null)
        set(value) = prefs.edit { putString(KEY_JELLYFIN_MAC, value?.trim()?.takeIf { it.isNotBlank() }) }

    var jellyfinAutoWakeEnabled: Boolean
        get() = prefs.getBoolean(KEY_JELLYFIN_AUTO_WAKE, true)
        set(value) = prefs.edit { putBoolean(KEY_JELLYFIN_AUTO_WAKE, value) }

    var activeJellyfinServerId: String?
        get() = prefs.getString(KEY_ACTIVE_JELLYFIN_SERVER_ID, null)
        set(value) = prefs.edit { putString(KEY_ACTIVE_JELLYFIN_SERVER_ID, value) }

    var jellyfinUserId: String?
        get() = prefs.getString(KEY_JELLYFIN_USER_ID, null)
        set(value) = prefs.edit { putString(KEY_JELLYFIN_USER_ID, value?.takeIf { it.isNotBlank() }) }

    var jellyfinUsername: String?
        get() = prefs.getString(KEY_JELLYFIN_USERNAME, null)
        set(value) = prefs.edit { putString(KEY_JELLYFIN_USERNAME, value?.trim()?.takeIf { it.isNotBlank() }) }

    var jellyfinHiddenSectionKeys: Set<String>
        get() = prefs.getString(KEY_JELLYFIN_HIDDEN_SECTION_KEYS, null)?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet().orEmpty()
        set(value) = prefs.edit { putString(KEY_JELLYFIN_HIDDEN_SECTION_KEYS, value.joinToString(",")) }

    /** The active Plex profile still describes the configured address (as for Jellyfin/Emby). */
    val matchesActivePlexEndpoint: Boolean
        get() {
            val id = activeServerId ?: return false
            val profile = serverProfiles.firstOrNull { it.id == id } ?: return false
            return profile.host.equals(host, true) && profile.port == port && profile.useHttps == plexUseHttps
        }

    val matchesActiveJellyfinEndpoint: Boolean
        get() {
            val profile = activeJellyfinServerProfile() ?: return false
            return profile.host.equals(jellyfinHost, true) && profile.port == jellyfinPort &&
                profile.useHttps == jellyfinUseHttps && profile.basePath == jellyfinBasePath
        }

    val isJellyfinConfigured: Boolean
        get() {
            val profile = activeJellyfinServerProfile() ?: return false
            return jellyfinEnabled && matchesActiveJellyfinEndpoint &&
                jellyfinHost.isNotBlank() &&
                !jellyfinUserId.isNullOrBlank() &&
                profile.authenticated &&
                "jellyfin:${profile.id}" !in loginRejected
        }

    var embyEnabled: Boolean
        get() = prefs.getBoolean(KEY_EMBY_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_EMBY_ENABLED, value) }

    var embyHost: String
        get() = prefs.getString(KEY_EMBY_HOST, "") ?: ""
        set(value) = prefs.edit { putString(KEY_EMBY_HOST, NetworkEndpoint.normalizeHost(value)) }

    var embyPort: Int
        get() = NetworkEndpoint.validPortOrDefault(prefs.getInt(KEY_EMBY_PORT, DEFAULT_EMBY_PORT), DEFAULT_EMBY_PORT)
        set(value) = prefs.edit { putInt(KEY_EMBY_PORT, NetworkEndpoint.validPortOrDefault(value, DEFAULT_EMBY_PORT)) }

    var embyUseHttps: Boolean
        get() = prefs.getBoolean(KEY_EMBY_HTTPS, false)
        set(value) = prefs.edit { putBoolean(KEY_EMBY_HTTPS, value) }

    var embyBasePath: String
        get() = prefs.getString(KEY_EMBY_BASE_PATH, "") ?: ""
        set(value) = prefs.edit { putString(KEY_EMBY_BASE_PATH, normalizeBasePath(value)) }

    var wireGuardEmbyEnabled: Boolean
        get() = prefs.getBoolean(KEY_WG_EMBY, false)
        set(value) = prefs.edit { putBoolean(KEY_WG_EMBY, value) }

    var embyMacAddress: String?
        get() = prefs.getString(KEY_EMBY_MAC, null)
        set(value) = prefs.edit { putString(KEY_EMBY_MAC, value?.trim()?.takeIf { it.isNotBlank() }) }

    var embyAutoWakeEnabled: Boolean
        get() = prefs.getBoolean(KEY_EMBY_AUTO_WAKE, true)
        set(value) = prefs.edit { putBoolean(KEY_EMBY_AUTO_WAKE, value) }

    var activeEmbyServerId: String?
        get() = prefs.getString(KEY_ACTIVE_EMBY_SERVER_ID, null)
        set(value) = prefs.edit { putString(KEY_ACTIVE_EMBY_SERVER_ID, value) }

    var embyUserId: String?
        get() = prefs.getString(KEY_EMBY_USER_ID, null)
        set(value) = prefs.edit { putString(KEY_EMBY_USER_ID, value?.takeIf { it.isNotBlank() }) }

    var embyUsername: String?
        get() = prefs.getString(KEY_EMBY_USERNAME, null)
        set(value) = prefs.edit { putString(KEY_EMBY_USERNAME, value?.trim()?.takeIf { it.isNotBlank() }) }

    var embyHiddenSectionKeys: Set<String>
        get() = prefs.getString(KEY_EMBY_HIDDEN_SECTION_KEYS, null)?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet().orEmpty()
        set(value) = prefs.edit { putString(KEY_EMBY_HIDDEN_SECTION_KEYS, value.joinToString(",")) }

    val matchesActiveEmbyEndpoint: Boolean
        get() {
            val profile = activeEmbyServerProfile() ?: return false
            return profile.host.equals(embyHost, true) && profile.port == embyPort &&
                profile.useHttps == embyUseHttps && profile.basePath == embyBasePath
        }

    val isEmbyConfigured: Boolean
        get() {
            val profile = activeEmbyServerProfile() ?: return false
            return embyEnabled && matchesActiveEmbyEndpoint &&
                embyHost.isNotBlank() &&
                !embyUserId.isNullOrBlank() &&
                profile.authenticated &&
                "emby:${profile.id}" !in loginRejected
        }

    var youtubeEnabled: Boolean
        get() = prefs.getBoolean(KEY_YOUTUBE_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_YOUTUBE_ENABLED, value) }

    var spotifyEnabled: Boolean
        // Off in builds without Spotify (SPOTIFY_NATIVE): every menu, row and search checks this.
        get() = com.ambient.tv.BuildConfig.SPOTIFY_ENABLED && prefs.getBoolean(KEY_SPOTIFY_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_SPOTIFY_ENABLED, value) }

    var radioEnabled: Boolean
        get() = prefs.getBoolean(KEY_RADIO_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_RADIO_ENABLED, value) }

    /** Experimental Moonlight host addresses only; TLS keys/certificates stay device-local. */
    var moonlightEnabled: Boolean
        get() = prefs.getBoolean("moonlight_enabled", false)
        set(value) = prefs.edit { putBoolean("moonlight_enabled", value) }

    var moonlightHosts: List<com.ambient.tv.moonlight.MoonlightHost>
        get() = runCatching {
            json.decodeFromString<List<com.ambient.tv.moonlight.MoonlightHost>>(
                prefs.getString("moonlight_hosts", "[]") ?: "[]")
        }.getOrDefault(emptyList())
            .mapNotNull { runCatching { it.validated() }.getOrNull() }
            .distinctBy { it.host to it.port }.take(16)
        set(value) = prefs.edit {
            putString("moonlight_hosts", json.encodeToString(value.map { it.validated() }
                .distinctBy { it.host to it.port }.take(16)))
        }

    /** Streaming resolution, FPS, bitrate, codec and audio; no auth material. */
    var moonlightStreamProfile: com.ambient.tv.moonlight.MoonlightStreamProfile
        get() = runCatching {
            json.decodeFromString<com.ambient.tv.moonlight.MoonlightStreamProfile>(
                prefs.getString("moonlight_stream_profile", "") ?: "").validated()
        }.getOrDefault(com.ambient.tv.moonlight.MoonlightStreamProfile())
        set(value) = prefs.edit {
            putString("moonlight_stream_profile", json.encodeToString(value.validated()))
        }

    /** Host-specific settings are local to a saved PC, never pairing credentials. */
    var moonlightHostProfiles: Map<String, com.ambient.tv.moonlight.MoonlightStreamProfile>
        get() = runCatching {
            val ids = moonlightHosts.map { it.id }.toSet()
            json.decodeFromString<Map<String, com.ambient.tv.moonlight.MoonlightStreamProfile>>(
                prefs.getString("moonlight_host_profiles", "{}") ?: "{}")
                .filterKeys { it in ids }.mapNotNull { (id, profile) ->
                    runCatching { id to profile.validated() }.getOrNull()
                }.toMap()
        }.getOrDefault(emptyMap())
        set(value) {
            val ids = moonlightHosts.map { it.id }.toSet()
            val validated = value.filterKeys { it in ids }.mapValues { it.value.validated() }
            prefs.edit { putString("moonlight_host_profiles", json.encodeToString(validated)) }
        }

    fun moonlightProfileFor(hostId: String) = moonlightHostProfiles[hostId] ?: moonlightStreamProfile

    fun setMoonlightHostProfile(hostId: String, profile: com.ambient.tv.moonlight.MoonlightStreamProfile?) {
        require(moonlightHosts.any { it.id == hostId })
        synchronized(prefs) {
            moonlightHostProfiles = if (profile == null) moonlightHostProfiles - hostId
                else moonlightHostProfiles + (hostId to profile.validated())
        }
    }

    var moonlightLibraryView: String
        get() = prefs.getString("moonlight_library_view", "grid")?.takeIf { it in setOf("grid", "list", "rows") } ?: "grid"
        set(value) { if (value in setOf("grid", "list", "rows")) prefs.edit { putString("moonlight_library_view", value) } }

    var moonlightGridColumns: Int
        get() = prefs.getInt("moonlight_grid_columns", 8).coerceIn(4, 12)
        set(value) = prefs.edit { putInt("moonlight_grid_columns", value.coerceIn(4, 12)) }
    var moonlightListRows: Int
        get() = prefs.getInt("moonlight_list_rows", 7).coerceIn(4, 10)
        set(value) = prefs.edit { putInt("moonlight_list_rows", value.coerceIn(4, 10)) }
    var moonlightSortKey: String
        get() = prefs.getString("moonlight_sort", "name")?.takeIf { it in setOf("name", "recent", "system") } ?: "name"
        set(value) { if (value in setOf("name", "recent", "system")) prefs.edit { putString("moonlight_sort", value) } }
    var moonlightSortDescending: Boolean
        get() = prefs.getBoolean("moonlight_sort_descending", false)
        set(value) = prefs.edit { putBoolean("moonlight_sort_descending", value) }

    val hasMoonlightHosts: Boolean get() = moonlightEnabled && moonlightHosts.isNotEmpty()

    /** Per-install GameStream client ID; never replicated to other TVs/phones. */
    val moonlightDeviceId: String get() = synchronized(prefs) { prefs.getString("moonlight_device_id", null)
        ?.takeIf { it.length == 16 && it.all { ch -> ch in '0'..'9' || ch in 'A'..'F' } }
        ?: UUID.randomUUID().toString().replace("-", "").take(16).uppercase().also { id ->
            prefs.edit { putString("moonlight_device_id", id) }
        }
    }

    fun resetMoonlightDeviceId() = synchronized(prefs) {
        prefs.edit { remove("moonlight_device_id") }
    }

    /** RomM game server (Settings › RomM). Its secret (token or password) lives in TokenStore. */
    var rommEnabled: Boolean
        get() = prefs.getBoolean("romm_enabled", false)
        set(value) = prefs.edit { putBoolean("romm_enabled", value) }

    /** The address the RomM web interface is reached at, without "/api". */
    var rommServerUrl: String
        get() = prefs.getString("romm_server_url", "") ?: ""
        set(value) = prefs.edit { putString("romm_server_url", value.trim()) }

    /** RomM account name, for display and as part of the server's data key. */
    var rommUsername: String
        get() = prefs.getString("romm_username", "") ?: ""
        set(value) = prefs.edit { putString("romm_username", value.trim()) }

    /** "token" (client/device token) or "basic" (user name and password); empty while signed out. */
    var rommAuthMode: String
        get() = prefs.getString("romm_auth_mode", "") ?: ""
        set(value) = prefs.edit { putString("romm_auth_mode", value) }

    /** Version the server reported when signing in (heartbeat), for the settings page. */
    var rommServerVersion: String
        get() = prefs.getString("romm_server_version", "") ?: ""
        set(value) = prefs.edit { putString("romm_server_version", value) }

    /** Stable identity of this device towards RomM (device pairing, save origin). Never exported. */
    val rommDeviceId: String
        get() = prefs.getString("romm_device_id", null)?.takeIf(String::isNotBlank)
            ?: java.util.UUID.randomUUID().toString().also { id -> prefs.edit { putString("romm_device_id", id) } }

    /** RomM is on, has an address and a stored sign-in. */
    val isRommConfigured: Boolean
        get() = rommEnabled && rommServerUrl.isNotBlank() && rommAuthMode.isNotBlank()

    /** An opt-in system: browsing requires a separately authorized MTProto session. */
    var telegramEnabled: Boolean
        get() = prefs.getBoolean(KEY_TELEGRAM_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_TELEGRAM_ENABLED, value) }

    var telegramSubmenuKeys: List<String>
        get() = prefs.getString(KEY_TELEGRAM_SUBMENU_KEYS, null)
            ?.split(',')?.map(String::trim)?.filter { it in TELEGRAM_SUBMENU_KEYS }?.distinct()
            ?: DEFAULT_TELEGRAM_SUBMENU_KEYS
        set(value) = prefs.edit {
            putString(KEY_TELEGRAM_SUBMENU_KEYS, value.filter { it in TELEGRAM_SUBMENU_KEYS }
                .distinct().joinToString(","))
        }


    var radioSubmenuKeys: List<String>
        get() {
            val raw = prefs.getString(KEY_RADIO_SUBMENU_KEYS, null) ?: return DEFAULT_RADIO_SUBMENU_KEYS
            return raw.split(',').map(String::trim).filter { it in RADIO_SUBMENU_KEYS }.distinct()
        }
        set(value) = prefs.edit {
            putString(KEY_RADIO_SUBMENU_KEYS, value.filter { it in RADIO_SUBMENU_KEYS }.distinct().joinToString(","))
        }

    val radioFavorites: List<com.ambient.tv.data.radio.RadioStation>
        get() = runCatching {
            json.decodeFromString<List<com.ambient.tv.data.radio.RadioStation>>(
                prefs.getString(KEY_RADIO_FAVORITES, "[]") ?: "[]",
            )
        }.getOrDefault(emptyList()).distinctBy { it.id }.take(RADIO_FAVORITES_LIMIT)

    val recentRadioStations: List<com.ambient.tv.data.radio.RadioStation>
        get() = runCatching {
            json.decodeFromString<List<com.ambient.tv.data.radio.RadioStation>>(
                prefs.getString(KEY_RADIO_RECENT, "[]") ?: "[]",
            )
        }.getOrDefault(emptyList()).distinctBy { it.id }.take(RADIO_RECENT_LIMIT)

    fun isRadioFavorite(stationId: String): Boolean =
        radioFavorites.any { it.id == stationId }

    @Synchronized
    fun setRadioFavorite(station: com.ambient.tv.data.radio.RadioStation, favorite: Boolean) {
        val current = radioFavorites
        val next = if (favorite) {
            (listOf(station) + current.filterNot { it.id == station.id }).take(RADIO_FAVORITES_LIMIT)
        } else {
            current.filterNot { it.id == station.id }
        }
        prefs.edit { putString(KEY_RADIO_FAVORITES, json.encodeToString(next)) }
    }

    @Synchronized
    fun replaceRadioFavorites(stations: List<com.ambient.tv.data.radio.RadioStation>) {
        val normalized = stations
            .filter { it.id.isNotBlank() && it.name.isNotBlank() && it.streamUrl.isNotBlank() }
            .distinctBy { it.id }
            .take(RADIO_FAVORITES_LIMIT)
        prefs.edit { putString(KEY_RADIO_FAVORITES, json.encodeToString(normalized)) }
    }

    @Synchronized
    fun recordRadioStation(station: com.ambient.tv.data.radio.RadioStation) {
        val next = (listOf(station) + recentRadioStations.filterNot { it.id == station.id })
            .take(RADIO_RECENT_LIMIT)
        prefs.edit { putString(KEY_RADIO_RECENT, json.encodeToString(next)) }
    }

    fun clearRecentRadioStations() = prefs.edit { remove(KEY_RADIO_RECENT) }

    var spotifyClientId: String
        get() = BuiltInKeys.spotifyClientId ?: prefs.getString(KEY_SPOTIFY_CLIENT_ID, "") ?: ""
        set(value) = prefs.edit { putString(KEY_SPOTIFY_CLIENT_ID, value.trim()) }

    var spotifyDeviceName: String
        get() = prefs.getString(KEY_SPOTIFY_DEVICE_NAME, com.ambient.tv.branding.AppBrand.name) ?: com.ambient.tv.branding.AppBrand.name
        set(value) = prefs.edit { putString(KEY_SPOTIFY_DEVICE_NAME, value.trim().ifBlank { com.ambient.tv.branding.AppBrand.name }) }

    /** False until the user (or the first receiver start) chose a Connect name. */
    val spotifyDeviceNameStored: Boolean
        get() = prefs.contains(KEY_SPOTIFY_DEVICE_NAME)

    val spotifyDeviceId: String
        get() = prefs.getString(KEY_SPOTIFY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also { id ->
            prefs.edit { putString(KEY_SPOTIFY_DEVICE_ID, id) }
        }

    var spotifyBitrateKbps: Int
        get() = prefs.getInt(KEY_SPOTIFY_BITRATE, 320).takeIf { it in setOf(96, 160, 320) } ?: 320
        set(value) = prefs.edit { putInt(KEY_SPOTIFY_BITRATE, value.takeIf { it in setOf(96, 160, 320) } ?: 320) }

    var spotifyVisualizerModeKey: String
        get() = prefs.getString(KEY_SPOTIFY_VISUALIZER, "cover") ?: "cover"
        set(value) = prefs.edit { putString(KEY_SPOTIFY_VISUALIZER, value) }

    var spotifySubmenuKeys: List<String>
        get() {
            val raw = prefs.getString(KEY_SPOTIFY_SUBMENU_KEYS, null) ?: return DEFAULT_SPOTIFY_SUBMENU_KEYS
            return raw.split(',').map(String::trim).filter { it in SPOTIFY_SUBMENU_KEYS }.distinct()
        }
        set(value) = prefs.edit { putString(KEY_SPOTIFY_SUBMENU_KEYS, value.filter { it in SPOTIFY_SUBMENU_KEYS }.distinct().joinToString(",")) }

    var tvheadendSubmenuKeys: List<String>
        get() {
            val raw = prefs.getString(KEY_TVH_SUBMENU_KEYS, null) ?: return DEFAULT_TVH_SUBMENU_KEYS
            val keys = raw.split(',').map(String::trim).filter { it in TVH_SUBMENU_KEYS }.distinct()
            // Migration: a previously saved list predates the HbbTV row. Add it once by default,
            // then honour explicit visibility edits (including hiding it).
            return if (!prefs.getBoolean(KEY_TVH_HBBTV_MENU_MIGRATED, false) && "hbbtv" !in keys) keys + "hbbtv" else keys
        }
        set(value) = prefs.edit {
            putString(KEY_TVH_SUBMENU_KEYS, value.filter { it in TVH_SUBMENU_KEYS }.distinct().joinToString(","))
            putBoolean(KEY_TVH_HBBTV_MENU_MIGRATED, true)
        }

    var plexHiddenSectionKeys: Set<String>
        get() = prefs.getString(KEY_PLEX_HIDDEN_SECTION_KEYS, null)?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet().orEmpty()
        set(value) = prefs.edit { putString(KEY_PLEX_HIDDEN_SECTION_KEYS, value.joinToString(",")) }

    /** Systems whose sidebar submenu leaves out the shortcut to their Settings page. */
    var sidebarSettingsShortcutHidden: Set<String>
        get() = prefs.getString(KEY_SIDEBAR_SETTINGS_SHORTCUT_HIDDEN, null)?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet().orEmpty()
        set(value) = prefs.edit { putString(KEY_SIDEBAR_SETTINGS_SHORTCUT_HIDDEN, value.joinToString(",")) }

    /** Rows switched off on a media server's own start page, as "system.rowType". */
    var systemHomeHiddenRows: Set<String>
        get() = prefs.getString(KEY_SYSTEM_HOME_HIDDEN_ROWS, null)?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet()
            ?: DEFAULT_SYSTEM_HOME_HIDDEN_ROWS
        set(value) = prefs.edit { putString(KEY_SYSTEM_HOME_HIDDEN_ROWS, value.joinToString(",")) }

    /** Home rows are intentionally independent from sidebar visibility. A hidden sidebar child
     * may still be useful as a Home shortcut. Older installations get their former Home layout. */
    var homeRows: List<HomeRowDefinition>
        get() {
            val raw = prefs.getString(KEY_HOME_ROWS, null) ?: return legacyHomeRows()
            val rows = runCatching { decodeCached(KEY_HOME_ROWS, raw) { json.decodeFromString<List<HomeRowDefinition>>(it) } }
                .getOrDefault(legacyHomeRows())
                .filter { it.system in HOME_SYSTEMS && it.displayMode in HomeRowDefinition.DISPLAY_MODES }
                .distinctBy { it.system to it.contentKey }
            if (prefs.getBoolean(KEY_HOME_ROWS_DEFAULT_POSTER, false)) return rows
            val migrated = rows.withDefaultPosterCards()
            prefs.edit {
                putBoolean(KEY_HOME_ROWS_DEFAULT_POSTER, true)
                putString(KEY_HOME_ROWS, json.encodeToString(migrated))
            }
            return migrated
        }
        set(value) = prefs.edit {
            putBoolean(KEY_HOME_ROWS_DEFAULT_POSTER, true)
            putString(KEY_HOME_ROWS, json.encodeToString(value.filter {
                it.system in HOME_SYSTEMS && it.displayMode in HomeRowDefinition.DISPLAY_MODES
            }.distinctBy { it.system to it.contentKey }))
        }

    fun resetHomeRowsToLegacy() = prefs.edit { remove(KEY_HOME_ROWS) }

    private fun legacyHomeRows(): List<HomeRowDefinition> = buildList {
        if (showContinueWatchingRow) add(HomeRowDefinition(id = "legacy:plex:continue", system = HomeRowDefinition.SYSTEM_PLEX, contentKey = "continue", displayMode = HomeRowDefinition.DISPLAY_POSTER))
        if (showRecentHomeRows) add(HomeRowDefinition(id = "legacy:plex:recent", system = HomeRowDefinition.SYSTEM_PLEX, contentKey = "recent", displayMode = HomeRowDefinition.DISPLAY_POSTER))
        if (showCollectionHomeRows) add(HomeRowDefinition(id = "legacy:plex:collections", system = HomeRowDefinition.SYSTEM_PLEX, contentKey = "collections", displayMode = HomeRowDefinition.DISPLAY_POSTER))
        if (showLibraryRowsOnHome) add(HomeRowDefinition(id = "legacy:plex:libraries", system = HomeRowDefinition.SYSTEM_PLEX, contentKey = "libraries", displayMode = HomeRowDefinition.DISPLAY_POSTER))
        if (tvheadendShowOnHome) add(HomeRowDefinition(id = "legacy:tvheadend:live", system = HomeRowDefinition.SYSTEM_TVHEADEND, contentKey = "live", displayMode = HomeRowDefinition.DISPLAY_LANDSCAPE))
    }

    var initialSetupCompleted: Boolean
        get() = prefs.getBoolean(KEY_INITIAL_SETUP_COMPLETED, false)
        set(value) {
            // The moment a fresh installation finishes its first setup.
            if (value && !initialSetupCompleted) startSimpleSettingsLevelIfUnset()
            prefs.edit { putBoolean(KEY_INITIAL_SETUP_COMPLETED, value) }
        }

    /**
     * Settings level (simple, advanced, expert; see SettingsLevel). Without a stored choice
     * everything is shown, so installations from before the levels do not change.
     */
    var settingsLevelKey: String
        get() = prefs.getString("settings_level", null) ?: "expert"
        set(value) = prefs.edit { putString("settings_level", value) }

    /** A fresh installation starts simple: called when its first setup completes. */
    fun startSimpleSettingsLevelIfUnset() {
        if (!prefs.contains("settings_level")) prefs.edit { putString("settings_level", "simple") }
    }

    val needsInitialSetup: Boolean
        get() = !initialSetupCompleted && !filesEnabled && fileSources.isEmpty() && !radioEnabled && !(com.ambient.tv.BuildConfig.MONOGRAM_NATIVE && telegramEnabled) && !isConfigured && !isJellyfinConfigured && !isEmbyConfigured && !isTvheadendConfigured && !isRommConfigured &&
            !(com.ambient.tv.BuildConfig.MOONLIGHT_NATIVE && hasMoonlightHosts)

    var host: String
        get() = prefs.getString(KEY_HOST, "") ?: ""
        set(value) {
            val normalized = NetworkEndpoint.normalizeHost(value)
            if (normalized != host) plexLoginVerified = false
            prefs.edit { putString(KEY_HOST, normalized) }
        }

    var port: Int
        get() = NetworkEndpoint.validPortOrDefault(prefs.getInt(KEY_PORT, DEFAULT_PORT), DEFAULT_PORT)
        set(value) {
            val valid = NetworkEndpoint.validPortOrDefault(value, DEFAULT_PORT)
            if (valid != port) plexLoginVerified = false
            prefs.edit { putInt(KEY_PORT, valid) }
        }

    /** Prefer HTTPS for the active Plex PMS (reverse proxy / direct TLS). Default stays HTTP for classic LAN PMS. */
    var plexUseHttps: Boolean
        get() = prefs.getBoolean(KEY_PLEX_HTTPS, false)
        set(value) {
            if (value != plexUseHttps) plexLoginVerified = false
            prefs.edit { putBoolean(KEY_PLEX_HTTPS, value) }
        }

    var macAddress: String?
        get() = prefs.getString(KEY_MAC, null)
        set(value) = prefs.edit { putString(KEY_MAC, value) }

    var autoWakeEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_WAKE, true)
        set(value) = prefs.edit { putBoolean(KEY_AUTO_WAKE, value) }

    /**
     * Media services to wake only when their offline view is opened, never on Home startup.
     * Independent of automatic WOL. Files and DLNA retain their own on-browse auto-wake.
     */
    var wakeOnOpenSystems: Set<String>
        get() = prefs.getStringSet("wake_on_open_systems", emptySet()).orEmpty()
            .filterTo(mutableSetOf()) { it in WAKE_ON_OPEN_SYSTEMS }
        set(value) = prefs.edit { putStringSet("wake_on_open_systems", value.intersect(WAKE_ON_OPEN_SYSTEMS)) }

    /** Extra Wake-on-LAN cycles (new burst + full wait) after the first, for every system and file/DLNA source. */
    var wolRetryCount: Int
        get() = com.ambient.tv.wol.normalizedWolRetryCount(prefs.getInt(KEY_WOL_RETRY_COUNT, com.ambient.tv.wol.WOL_RETRY_COUNT_DEFAULT))
        set(value) = prefs.edit { putInt(KEY_WOL_RETRY_COUNT, com.ambient.tv.wol.normalizedWolRetryCount(value)) }

    var activeServerId: String?
        get() = prefs.getString(KEY_ACTIVE_SERVER_ID, null)
        set(value) = prefs.edit { putString(KEY_ACTIVE_SERVER_ID, value) }

    var uiLanguageKey: String
        get() = LanguagePreferences.normalizeKey(prefs.getString(KEY_UI_LANGUAGE, LanguagePreferences.AUTO))
        set(value) = prefs.edit { putString(KEY_UI_LANGUAGE, LanguagePreferences.normalizeKey(value)) }

    var metadataLanguageKey: String
        get() = LanguagePreferences.normalizeKey(prefs.getString(KEY_METADATA_LANGUAGE, LanguagePreferences.AUTO))
        set(value) = prefs.edit { putString(KEY_METADATA_LANGUAGE, LanguagePreferences.normalizeKey(value)) }

    /** Raw language preference. "auto" follows the app UI language at playback time; default is the original language. */
    var audioLanguageKey: String
        get() = LanguagePreferences.normalizeKey(prefs.getString(KEY_AUDIO_LANGUAGE, LanguagePreferences.ORIGINAL))
        set(value) = prefs.edit { putString(KEY_AUDIO_LANGUAGE, LanguagePreferences.normalizeKey(value)) }

    val playbackAudioLanguage: String
        get() = LanguagePreferences.resolvePlayback(audioLanguageKey, uiLanguageKey, LanguagePreferences.systemLanguageTag())

    val playbackSubtitleLanguage: String
        get() = subtitlePreferences.targetLanguage(playbackAudioLanguage, LanguagePreferences.systemLanguageTag())

    /** Legacy/player-facing nullable facade. Null means Auto. */
    var preferredAudioLanguage: String?
        get() = audioLanguageKey.takeUnless { it == LanguagePreferences.AUTO }
        set(value) { audioLanguageKey = value ?: LanguagePreferences.AUTO }

    var preferredSubtitleLanguage: String?
        get() = prefs.getString(KEY_SUBTITLE_LANGUAGE, null)
        set(value) = prefs.edit { putString(KEY_SUBTITLE_LANGUAGE, value) }

    var subtitlesEnabled: Boolean
        get() = prefs.getBoolean(KEY_SUBTITLES_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_SUBTITLES_ENABLED, value) }

    var forcedSubtitlesEnabled: Boolean
        get() = prefs.getBoolean(KEY_FORCED_SUBTITLES_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_FORCED_SUBTITLES_ENABLED, value) }

    var subtitleModeKey: String
        get() = prefs.getString("subtitle_mode", null)?.let { SubtitleMode.fromKey(it).key }
            ?: when { forcedSubtitlesEnabled -> "forced"; subtitlesEnabled -> "full"; else -> "off" }
        set(value) = prefs.edit {
            val mode = SubtitleMode.fromKey(value)
            putString("subtitle_mode", mode.key)
            putBoolean(KEY_FORCED_SUBTITLES_ENABLED, mode == SubtitleMode.FORCED)
            putBoolean(KEY_SUBTITLES_ENABLED, mode == SubtitleMode.FULL)
        }

    var subtitleLanguageKey: String
        get() = LanguagePreferences.normalizeKey(prefs.getString("subtitle_language", if (forcedSubtitlesEnabled) "auto" else preferredSubtitleLanguage))
        set(value) = prefs.edit { putString("subtitle_language", LanguagePreferences.normalizeKey(value)) }

    var subtitleFallbackLanguageKey: String
        get() = prefs.getString("subtitle_fallback_language", "none") ?: "none"
        set(value) = prefs.edit { putString("subtitle_fallback_language", value.takeIf { it != "auto" && it.isNotBlank() } ?: "none") }

    var fullSubtitlesOnForeignAudio: Boolean
        get() = prefs.getBoolean("full_subtitles_on_foreign_audio", false)
        set(value) = prefs.edit { putBoolean("full_subtitles_on_foreign_audio", value) }

    var forcedSubtitlesInUiLanguage: Boolean
        get() = prefs.getBoolean("forced_subtitles_in_ui_language", false)
        set(value) = prefs.edit { putBoolean("forced_subtitles_in_ui_language", value) }

    val subtitlePreferences: SubtitlePreferences
        get() = SubtitlePreferences(SubtitleMode.fromKey(subtitleModeKey), subtitleLanguageKey,
            subtitleFallbackLanguageKey, fullSubtitlesOnForeignAudio, audioLanguageKey, forcedSubtitlesInUiLanguage, uiLanguageKey)

    var chooseServerOnStartup: Boolean
        get() = prefs.getBoolean(KEY_CHOOSE_SERVER_ON_STARTUP, true)
        set(value) = prefs.edit { putBoolean(KEY_CHOOSE_SERVER_ON_STARTUP, value) }


    /** Restricts configured media-server connections; public online services use their own switches. */
    var localNetworkOnly: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_NETWORK_ONLY, true)
        set(value) = prefs.edit { putBoolean(KEY_LOCAL_NETWORK_ONLY, value) }

    /** Detail pages play the item's theme song; one switch per system that serves theme music. */
    var plexThemeMusicEnabled: Boolean
        get() = prefs.getBoolean(KEY_PLEX_THEME_MUSIC, false)
        set(value) = prefs.edit { putBoolean(KEY_PLEX_THEME_MUSIC, value) }

    var jellyfinThemeMusicEnabled: Boolean
        get() = prefs.getBoolean(KEY_JELLYFIN_THEME_MUSIC, false)
        set(value) = prefs.edit { putBoolean(KEY_JELLYFIN_THEME_MUSIC, value) }

    var embyThemeMusicEnabled: Boolean
        get() = prefs.getBoolean(KEY_EMBY_THEME_MUSIC, false)
        set(value) = prefs.edit { putBoolean(KEY_EMBY_THEME_MUSIC, value) }

    /**
     * Shared theme-music volume for the singleton ThemeMusicPlayer (0–1).
     * Default ~40% so titles are audible without competing with film dialogue.
     */
    var themeMusicVolume: Float
        get() = prefs.getFloat(KEY_THEME_MUSIC_VOLUME, DEFAULT_THEME_MUSIC_VOLUME).coerceIn(0f, 1f)
        set(value) = prefs.edit { putFloat(KEY_THEME_MUSIC_VOLUME, value.coerceIn(0f, 1f)) }

    var autoSelectDisplayVersion: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SELECT_DISPLAY_VERSION, true)
        set(value) = prefs.edit { putBoolean(KEY_AUTO_SELECT_DISPLAY_VERSION, value) }

    /** Global SVP gate: off keeps the filter out even where a preset saved an SVP mode. */
    var svpAvailable: Boolean
        get() = prefs.getBoolean(KEY_SVP_AVAILABLE, false)
        set(value) = prefs.edit { putBoolean(KEY_SVP_AVAILABLE, value) }

    var displayChangeNotificationsEnabled: Boolean
        get() = prefs.getBoolean(KEY_DISPLAY_CHANGE_NOTIFICATIONS, false)
        set(value) = prefs.edit { putBoolean(KEY_DISPLAY_CHANGE_NOTIFICATIONS, value) }

    /** Kodi-style: off, always, start_stop, or start. */
    var displayRefreshAdjustmentKey: String
        get() {
            val stored = prefs.getString(KEY_DISPLAY_REFRESH_ADJUSTMENT, DISPLAY_REFRESH_START_STOP).orEmpty()
                .takeIf { it in DISPLAY_REFRESH_ADJUSTMENTS } ?: DISPLAY_REFRESH_START_STOP
            // Older backups/direct preference writes can contain Auto + Off, which had no effect.
            return if (stored == DISPLAY_REFRESH_OFF && preferredDisplayModeKey in setOf(DISPLAY_MODE_AUTO_CONTENT, DISPLAY_MODE_AUTO_DISPLAY)) DISPLAY_REFRESH_START_STOP else stored
        }
        set(value) = prefs.edit {
            val key = value.takeIf { it in DISPLAY_REFRESH_ADJUSTMENTS } ?: DISPLAY_REFRESH_START_STOP
            putString(KEY_DISPLAY_REFRESH_ADJUSTMENT, key)
            if (key == DISPLAY_REFRESH_OFF && preferredDisplayModeKey in setOf(DISPLAY_MODE_AUTO_CONTENT, DISPLAY_MODE_AUTO_DISPLAY)) putString(KEY_PREFERRED_DISPLAY_MODE, "system")
        }

    /** Stable width×height@Hz keys; empty means all display-supported modes are allowed. */
    var displayModeWhitelist: Set<String>
        get() = prefs.getStringSet(KEY_DISPLAY_MODE_WHITELIST, emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet(KEY_DISPLAY_MODE_WHITELIST, value.toSet()) }

    /** Stable mode key or an automatic content/full-display matching policy. */
    var preferredDisplayModeKey: String
        get() = prefs.getString(KEY_PREFERRED_DISPLAY_MODE, "system").orEmpty().ifBlank { "system" }
        set(value) = prefs.edit {
            val key = value.ifBlank { "system" }
            putString(KEY_PREFERRED_DISPLAY_MODE, key)
            if (key in setOf(DISPLAY_MODE_AUTO_CONTENT, DISPLAY_MODE_AUTO_DISPLAY) &&
                prefs.getString(KEY_DISPLAY_REFRESH_ADJUSTMENT, DISPLAY_REFRESH_START_STOP) == DISPLAY_REFRESH_OFF) {
                putString(KEY_DISPLAY_REFRESH_ADJUSTMENT, DISPLAY_REFRESH_START_STOP)
            }
        }

    var allowDoubleRefreshRate: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_DOUBLE_REFRESH_RATE, true)
        set(value) = prefs.edit { putBoolean(KEY_ALLOW_DOUBLE_REFRESH_RATE, value) }

    var allowThreeTwoPulldown: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_THREE_TWO_PULLDOWN, true)
        set(value) = prefs.edit { putBoolean(KEY_ALLOW_THREE_TWO_PULLDOWN, value) }

    /** Double rate even when the native one exists (30→60 Hz instead of 30 Hz); on by default, off keeps native first. */
    var preferDoubleRefreshRate: Boolean
        get() = prefs.getBoolean(KEY_PREFER_DOUBLE_REFRESH_RATE, true)
        set(value) = prefs.edit { putBoolean(KEY_PREFER_DOUBLE_REFRESH_RATE, value) }

    /** 50→100 / 60→120 Hz doubling; off by default because it doubles 4K GPU/composition work. */
    var allowHighRefreshDoubling: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_HIGH_REFRESH_DOUBLING, false)
        set(value) = prefs.edit { putBoolean(KEY_ALLOW_HIGH_REFRESH_DOUBLING, value) }

    /**
     * MPV/VLC GPU render buffer: auto | panel | ui. Panel renders at the physical HDMI mode (4K),
     * UI at the window's logical size; the display scales the rest. See [gpuRenderAtPanelResolution].
     */
    var gpuRenderResolutionKey: String
        get() = prefs.getString(KEY_GPU_RENDER_RESOLUTION, GPU_RENDER_AUTO).takeIf { it in GPU_RENDER_RESOLUTIONS } ?: GPU_RENDER_AUTO
        set(value) = prefs.edit { putString(KEY_GPU_RENDER_RESOLUTION, value.takeIf { it in GPU_RENDER_RESOLUTIONS } ?: GPU_RENDER_AUTO) }

    /** MPV GPU SDR output curve: auto | gamma2.2 | bt.1886 (target-trc and the matching surface tag). */
    var mpvSdrCurveKey: String
        get() = prefs.getString(KEY_MPV_SDR_CURVE, MPV_SDR_CURVE_AUTO).takeIf { it in MPV_SDR_CURVES } ?: MPV_SDR_CURVE_AUTO
        set(value) = prefs.edit { putString(KEY_MPV_SDR_CURVE, value.takeIf { it in MPV_SDR_CURVES } ?: MPV_SDR_CURVE_AUTO) }

    /**
     * The user picked an SVP mode in an SVP menu. Under playback mode Auto SVP runs only then;
     * a legacy stored value (e.g. old "auto" → light) must not start interpolation by itself.
     */
    var svpExplicitChoice: Boolean
        get() = prefs.getBoolean(KEY_SVP_EXPLICIT_CHOICE, false)
        set(value) = prefs.edit { putBoolean(KEY_SVP_EXPLICIT_CHOICE, value) }

    /**
     * The user picked an MPV scaler, chroma/downscaler, sigmoid or deband value in an image menu.
     * From then on the cheap defaults ([com.ambient.tv.ui.performance.PerformanceProfile.mpvCheapDefaults])
     * no longer replace these fields, so Lanczos or Deband can be chosen deliberately even though
     * they equal the defaults. Reset with the global playback profile.
     */
    var mpvImageExplicitChoice: Boolean
        get() = prefs.getBoolean(KEY_MPV_IMAGE_EXPLICIT_CHOICE, false)
        set(value) = prefs.edit { putBoolean(KEY_MPV_IMAGE_EXPLICIT_CHOICE, value) }

    /**
     * MPV zero-copy (hwdec=mediacodec on vo=gpu) failed on this device; use mediacodec-copy.
     * The lock belongs to the app version that recorded it: an update (new native libraries,
     * new interop code) tries zero-copy again ([mpvZeroCopyLockActive]). Settings can clear it.
     */
    var mpvZeroCopyFailed: Boolean
        get() = mpvZeroCopyLockActive(prefs.getBoolean(KEY_MPV_ZERO_COPY_FAILED, false),
            prefs.getInt(KEY_MPV_ZERO_COPY_FAILED_VERSION, -1), com.ambient.tv.BuildConfig.VERSION_CODE)
        set(value) = prefs.edit {
            putBoolean(KEY_MPV_ZERO_COPY_FAILED, value)
            if (value) putInt(KEY_MPV_ZERO_COPY_FAILED_VERSION, com.ambient.tv.BuildConfig.VERSION_CODE)
            else remove(KEY_MPV_ZERO_COPY_FAILED_VERSION)
        }

    /** Kodi-style pause after an app-requested display mode change; 0 is off, 0.5 s steps up to 20 s. */
    /** Kodi's "Sync playback to display": mpv video-sync=display-resample on GPU outputs. */
    var syncPlaybackToDisplay: Boolean
        get() = prefs.getBoolean(KEY_SYNC_PLAYBACK_TO_DISPLAY, false)
        set(value) = prefs.edit { putBoolean(KEY_SYNC_PLAYBACK_TO_DISPLAY, value) }

    var displaySwitchPauseMs: Int
        get() = normalizeDisplaySwitchPauseMs(prefs.getInt(KEY_DISPLAY_SWITCH_PAUSE_MS, 0))
        set(value) = prefs.edit { putInt(KEY_DISPLAY_SWITCH_PAUSE_MS, normalizeDisplaySwitchPauseMs(value)) }

    /** What a media-card activation does. Details remains the conservative default. */
    var mediaSelectionBehaviorKey: String
        get() = MediaSelectionPreferences.normalize(prefs.getString(KEY_MEDIA_SELECTION_BEHAVIOR, MediaSelectionPreferences.DETAILS))
        set(value) = prefs.edit { putString(KEY_MEDIA_SELECTION_BEHAVIOR, MediaSelectionPreferences.normalize(value)) }

    var showLibraryRowsOnHome: Boolean
        get() = prefs.getBoolean(KEY_SHOW_LIBRARY_ROWS_ON_HOME, false)
        set(value) = prefs.edit { putBoolean(KEY_SHOW_LIBRARY_ROWS_ON_HOME, value) }

    var showContinueWatchingRow: Boolean
        get() = prefs.getBoolean(KEY_SHOW_CONTINUE_HUB, true)
        set(value) = prefs.edit { putBoolean(KEY_SHOW_CONTINUE_HUB, value) }

    var showRecentHomeRows: Boolean
        get() = prefs.getBoolean(KEY_SHOW_RECENT_HUBS, true)
        set(value) = prefs.edit { putBoolean(KEY_SHOW_RECENT_HUBS, value) }

    var showCollectionHomeRows: Boolean
        get() = prefs.getBoolean(KEY_SHOW_COLLECTION_HUBS, true)
        set(value) = prefs.edit { putBoolean(KEY_SHOW_COLLECTION_HUBS, value) }

    /** 0 disables periodic Plex refresh. Non-zero values are seconds. */
    var plexAutoRefreshIntervalSeconds: Int
        get() = prefs.getInt(KEY_PLEX_AUTO_REFRESH_INTERVAL_SECONDS, 60).takeIf { it in PLEX_REFRESH_INTERVALS } ?: 60
        set(value) = prefs.edit { putInt(KEY_PLEX_AUTO_REFRESH_INTERVAL_SECONDS, value.takeIf { it in PLEX_REFRESH_INTERVALS } ?: 60) }

    var libraryGridColumns: Int
        get() = prefs.getInt(KEY_LIBRARY_GRID_COLUMNS, 8).coerceIn(4, 12)
        set(value) = prefs.edit { putInt(KEY_LIBRARY_GRID_COLUMNS, value.coerceIn(4, 12)) }

    var libraryListRows: Int
        get() = prefs.getInt(KEY_LIBRARY_LIST_ROWS, 7).coerceIn(4, 10)
        set(value) = prefs.edit { putInt(KEY_LIBRARY_LIST_ROWS, value.coerceIn(4, 10)) }

    /** Density choices are independent per source and view mode. Existing global values
     * are the fallback for every view until that view is configured explicitly. */
    fun layoutGridColumns(scope: String, mode: String): Int =
        prefs.getInt("layout_grid_columns_$scope|$mode", libraryGridColumns).coerceIn(4, 12)

    fun setLayoutGridColumns(scope: String, mode: String, columns: Int) {
        prefs.edit { putInt("layout_grid_columns_$scope|$mode", columns.coerceIn(4, 12)) }
    }

    fun layoutListRows(scope: String, mode: String): Int =
        prefs.getInt("layout_list_rows_$scope|$mode", libraryListRows).coerceIn(4, 10)

    fun setLayoutListRows(scope: String, mode: String, rows: Int) {
        prefs.edit { putInt("layout_list_rows_$scope|$mode", rows.coerceIn(4, 10)) }
    }

    /**
     * Requests larger artwork from media providers for 4K/high-density TV UIs.
     * Kept opt-in because the larger images increase network traffic, server work and disk cache use.
     */
    var highQualityAssetsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HIGH_QUALITY_ASSETS, false)
        set(value) = prefs.edit { putBoolean(KEY_HIGH_QUALITY_ASSETS, value) }

    /** Card image memory in MB; 0 keeps the automatic budget. Read once when the app starts. */
    var imageCacheMb: Int
        get() = prefs.getInt("image_cache_mb", 0).takeIf { it in IMAGE_CACHE_CHOICES_MB } ?: 0
        set(value) = prefs.edit { putInt("image_cache_mb", value.takeIf { it in IMAGE_CACHE_CHOICES_MB } ?: 0) }

    /** Card images decode at most at a 1080p UI's pixel size, also on 4K UIs. */
    var cardImages1080: Boolean
        get() = prefs.getBoolean("card_images_1080", false)
        set(value) = prefs.edit { putBoolean("card_images_1080", value) }

    /** Seed once before composition; explicit and restored values always win. */
    fun initializeUiScale(isTelevision: Boolean, displayWidth: Int, displayHeight: Int) {
        if (!prefs.contains(KEY_UI_SCALE)) {
            uiScale = UiScalePolicy.initialScale(isTelevision, displayWidth, displayHeight)
        }
    }

    var uiScale: Float
        get() = UiScalePolicy.normalize(prefs.getFloat(KEY_UI_SCALE, 1f))
        set(value) = prefs.edit { putFloat(KEY_UI_SCALE, UiScalePolicy.normalize(value)) }

    /** Device-local UI buffer choice, read when the app UI starts; video keeps its own target. */
    var uiRenderResolutionKey: String
        get() = UiRenderResolutionPolicy.normalize(prefs.getString("ui_render_resolution", UiRenderResolutionPolicy.SYSTEM))
        set(value) = prefs.edit { putString("ui_render_resolution", UiRenderResolutionPolicy.normalize(value)) }

    /** Idle timeout for system and companion mouse pointers throughout the app; zero means off. */
    var mousePointerHideSeconds: Int
        get() = MousePointerSettings.normalize(prefs.getInt(MousePointerSettings.PREFERENCE_KEY, MousePointerSettings.DEFAULT_SECONDS))
        set(value) = prefs.edit { putInt(MousePointerSettings.PREFERENCE_KEY, MousePointerSettings.normalize(value)) }

    private val overscanState = androidx.compose.runtime.mutableIntStateOf(OverscanPolicy.normalize(prefs.getInt(KEY_OVERSCAN_PERCENT, 0)))

    /** Inset of the whole UI from each screen edge, in percent of the display size. Applies live. */
    var overscanPercent: Int
        get() = overscanState.intValue
        set(value) {
            val normalized = OverscanPolicy.normalize(value)
            prefs.edit { putInt(KEY_OVERSCAN_PERCENT, normalized) }
            overscanState.intValue = normalized
        }

    /** Navigation page motion is opt-in; missing and future keys retain the historic instant switch. */
    var viewTransitionStyleKey: String
        get() = com.ambient.tv.ui.common.ViewTransitionStyle.fromKey(prefs.getString(KEY_VIEW_TRANSITION_STYLE, null)).key
        set(value) = prefs.edit {
            putString(KEY_VIEW_TRANSITION_STYLE, com.ambient.tv.ui.common.ViewTransitionStyle.fromKey(value).key)
        }

    var accentStyleKey: String
        get() = com.ambient.tv.ui.theme.AccentStyle.fromKey(prefs.getString(KEY_ACCENT_STYLE, null)).key
        set(value) = prefs.edit { putString(KEY_ACCENT_STYLE, com.ambient.tv.ui.theme.AccentStyle.fromKey(value).key) }

    /** Saved independently of performance: changing profiles never clears the opted-in mode. */
    var accentMotionKey: String
        get() = com.ambient.tv.ui.theme.AccentMotionMode.fromKey(prefs.getString(KEY_ACCENT_MOTION, null)).key
        set(value) = prefs.edit { putString(KEY_ACCENT_MOTION, com.ambient.tv.ui.theme.AccentMotionMode.fromKey(value).key) }

    var accentColorKey: String
        get() = normalizedAccentKey(prefs.getString(KEY_ACCENT_COLOR, "gold") ?: "gold")
        set(value) = prefs.edit { putString(KEY_ACCENT_COLOR, value) }

    var customAccentHex: String
        get() = com.ambient.tv.ui.theme.normalizedCustomAccentHex(prefs.getString(KEY_CUSTOM_ACCENT_HEX, "#E5A00D").orEmpty())
        set(value) = prefs.edit { putString(KEY_CUSTOM_ACCENT_HEX, com.ambient.tv.ui.theme.normalizedCustomAccentHex(value)) }

    var customPlaybackAccentHex: String
        get() = com.ambient.tv.ui.theme.normalizedCustomPlaybackAccentHex(
            prefs.getString(KEY_CUSTOM_PLAYBACK_ACCENT_HEX, null), customAccentHex,
        )
        set(value) = prefs.edit {
            putString(KEY_CUSTOM_PLAYBACK_ACCENT_HEX, com.ambient.tv.ui.theme.normalizedCustomPlaybackAccentHex(value, customAccentHex))
        }

    /** Off by default: playback status reuses the main accent until a second color is opted into. */
    var dualAccentEnabled: Boolean
        get() = prefs.getBoolean(KEY_DUAL_ACCENT_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_DUAL_ACCENT_ENABLED, value) }

    var themeModeKey: String
        get() = prefs.getString(KEY_THEME_MODE, "dark") ?: "dark"
        set(value) = prefs.edit { putString(KEY_THEME_MODE, value) }

    var uiHdrModeKey: String
        get() = com.ambient.tv.ui.display.normalizedUiHdrMode(prefs.getString("ui_hdr_mode", "auto"))
        set(value) = prefs.edit { putString("ui_hdr_mode", com.ambient.tv.ui.display.normalizedUiHdrMode(value)) }

    /** Zero keeps the automatic output budget. */
    var sdrToHdrPeakNits: Int
        get() = com.ambient.tv.ui.display.normalizedSdrToHdrPeakNits(prefs.getInt("sdr_to_hdr_peak_nits", 0))
        set(value) = prefs.edit { putInt("sdr_to_hdr_peak_nits", com.ambient.tv.ui.display.normalizedSdrToHdrPeakNits(value)) }

    /** SDR white inside the HDR signal, in nits. 0 keeps the renderer default (203, mpv hdr-reference-white=auto). */
    var sdrToHdrReferenceWhiteNits: Int
        get() = com.ambient.tv.ui.display.normalizedSdrReferenceWhiteNits(prefs.getInt("sdr_to_hdr_reference_white_nits", 0))
        set(value) = prefs.edit { putInt("sdr_to_hdr_reference_white_nits", com.ambient.tv.ui.display.normalizedSdrReferenceWhiteNits(value)) }

    /** Stored opt-in; the HDR mode and output capabilities gate its runtime effect. */
    var sdrToHdrEnabled: Boolean
        get() = prefs.getBoolean(KEY_SDR_TO_HDR_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_SDR_TO_HDR_ENABLED, value) }

    /**
     * Legacy single performance switch: auto | balanced | maximum | low.
     * Interface and playback each have their own key. This remains the default source
     * for a side until that side is saved by its check or by its own setting.
     */
    var performanceModeKey: String
        get() = prefs.getString(KEY_PERFORMANCE_MODE, "auto").takeIf { it in PERFORMANCE_MODES } ?: "auto"
        set(value) = prefs.edit { putString(KEY_PERFORMANCE_MODE, value.takeIf { it in PERFORMANCE_MODES } ?: "auto") }

    /** Interface performance. Null until the interface check or its setting has been saved. */
    var uiPerformanceModeKey: String?
        get() = prefs.getString(KEY_UI_PERFORMANCE_MODE, null)?.takeIf { it in PERFORMANCE_MODES }
        set(value) = prefs.edit {
            val normalized = value?.takeIf { it in PERFORMANCE_MODES }
            if (normalized == null) remove(KEY_UI_PERFORMANCE_MODE) else putString(KEY_UI_PERFORMANCE_MODE, normalized)
        }

    /** Playback performance. Null until the playback check or its setting has been saved. */
    var playbackPerformanceModeKey: String?
        get() = prefs.getString(KEY_PLAYBACK_PERFORMANCE_MODE, null)?.takeIf { it in PERFORMANCE_MODES }
        set(value) = prefs.edit {
            val normalized = value?.takeIf { it in PERFORMANCE_MODES }
            if (normalized == null) remove(KEY_PLAYBACK_PERFORMANCE_MODE) else putString(KEY_PLAYBACK_PERFORMANCE_MODE, normalized)
        }

    /** Zero preserves the adaptive 2/6 second filter watchdog window. */
    var frameDropTestSeconds: Int
        get() = prefs.getInt("frame_drop_test_seconds", 0).let { if (it in 2..60) it else 0 }
        set(value) = prefs.edit { putInt("frame_drop_test_seconds", if (value in 2..60) value else 0) }

    /** The frame-drop overlay shows its history graph instead of the compact bar. */
    var frameDropOverlayHistory: Boolean
        get() = prefs.getBoolean("frame_drop_overlay_history", false)
        set(value) = prefs.edit { putBoolean("frame_drop_overlay_history", value) }

    fun effectiveUiPerformanceModeKey(): String = uiPerformanceModeKey ?: performanceModeKey

    fun effectivePlaybackPerformanceModeKey(): String = playbackPerformanceModeKey ?: performanceModeKey

    var homeBackgroundEverywhere: Boolean
        get() = prefs.getBoolean(KEY_HOME_BACKGROUND_EVERYWHERE, false)
        set(value) = prefs.edit { putBoolean(KEY_HOME_BACKGROUND_EVERYWHERE, value) }

    var focusArtworkBackdrop: Boolean
        get() = prefs.getBoolean(KEY_FOCUS_ARTWORK_BACKDROP, true)
        set(value) = prefs.edit { putBoolean(KEY_FOCUS_ARTWORK_BACKDROP, value) }

    /** Emits on every preference write; callers derive and de-duplicate what they care about. */
    fun changes(): kotlinx.coroutines.flow.Flow<Unit> =
        kotlinx.coroutines.flow.callbackFlow {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }

    /** Subscribe before the first read so enable/import cannot race the startup guide gate. */
    internal fun tvheadendConfigurationChanges(): kotlinx.coroutines.flow.Flow<Unit> =
        kotlinx.coroutines.flow.callbackFlow {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                when (key) {
                    null, KEY_TVH_ENABLED, KEY_TVH_HOST, KEY_TVH_LOGIN_STATE, KEY_TVH_LOGIN_VERIFIED -> trySend(Unit)
                    else -> Unit
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(Unit)
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }

    fun observeHomeBackground(): kotlinx.coroutines.flow.Flow<HomeBackgroundSettings> =
        kotlinx.coroutines.flow.callbackFlow {
            fun snapshot() = HomeBackgroundSettings(homeBackgroundEverywhere, focusArtworkBackdrop, homeHeroStyleKey,
                homeHeroIntensityPercent, homeHeroSpreadKey)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key in setOf(KEY_HOME_BACKGROUND_EVERYWHERE, KEY_FOCUS_ARTWORK_BACKDROP, KEY_HOME_HERO_STYLE,
                        KEY_HOME_HERO_INTENSITY, KEY_HOME_HERO_SPREAD)) trySend(snapshot())
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(snapshot())
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }

    var introAnimationKey: String
        get() = IntroAnimation.normalize(prefs.getString(KEY_INTRO_ANIMATION, IntroAnimation.DEFAULT))
        set(value) = prefs.edit { putString(KEY_INTRO_ANIMATION, IntroAnimation.normalize(value)) }

    var homeHeroStyleKey: String
        get() = HomeHeroStyle.normalize(prefs.getString(KEY_HOME_HERO_STYLE, HomeHeroStyle.DEFAULT))
        set(value) = prefs.edit { putString(KEY_HOME_HERO_STYLE, HomeHeroStyle.normalize(value)) }

    var homeHeroIntensityPercent: Int
        get() = HomeHeroStyle.normalizeIntensity(prefs.getInt(KEY_HOME_HERO_INTENSITY, HomeHeroStyle.DEFAULT_INTENSITY))
        set(value) = prefs.edit { putInt(KEY_HOME_HERO_INTENSITY, HomeHeroStyle.normalizeIntensity(value)) }

    var homeHeroSpreadKey: String
        get() = HomeHeroStyle.normalizeSpread(prefs.getString(KEY_HOME_HERO_SPREAD, HomeHeroStyle.DEFAULT_SPREAD))
        set(value) = prefs.edit { putString(KEY_HOME_HERO_SPREAD, HomeHeroStyle.normalizeSpread(value)) }

    /** Seconds the player OSD stays without input (3/5/8/15); mirrored into PlayerOsdTimeout. */
    var playerOsdSeconds: Int
        get() = prefs.getInt("player_osd_seconds", com.ambient.tv.ui.common.PlayerOsdTimeout.DEFAULT_SECONDS)
            .takeIf { it in com.ambient.tv.ui.common.PlayerOsdTimeout.SECONDS } ?: com.ambient.tv.ui.common.PlayerOsdTimeout.DEFAULT_SECONDS
        set(value) {
            val valid = value.takeIf { it in com.ambient.tv.ui.common.PlayerOsdTimeout.SECONDS } ?: com.ambient.tv.ui.common.PlayerOsdTimeout.DEFAULT_SECONDS
            prefs.edit { putInt("player_osd_seconds", valid) }
            com.ambient.tv.ui.common.PlayerOsdTimeout.seconds = valid
        }

    /** off | short | normal | long. The notification history remains available when off. */
    var notificationDisplayDurationKey: String
        get() = prefs.getString(KEY_NOTIFICATION_DISPLAY_DURATION, "normal")
            .takeIf { it in NOTIFICATION_DISPLAY_DURATIONS } ?: "normal"
        set(value) = prefs.edit {
            putString(KEY_NOTIFICATION_DISPLAY_DURATION, value.takeIf { it in NOTIFICATION_DISPLAY_DURATIONS } ?: "normal")
        }

    /** Kodi-like menu/navigation clicks. Opt-in; hard-off under Sparsam via PerformanceProfile. */
    var navSoundsEnabled: Boolean
        get() = prefs.getBoolean(KEY_NAV_SOUNDS_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_NAV_SOUNDS_ENABLED, value) }

    /** 0f..1f linear gain for [navSoundsEnabled]; default ~30%. */
    var navSoundsVolume: Float
        get() = prefs.getFloat(KEY_NAV_SOUNDS_VOLUME, DEFAULT_NAV_SOUNDS_VOLUME).coerceIn(0f, 1f)
        set(value) = prefs.edit { putFloat(KEY_NAV_SOUNDS_VOLUME, value.coerceIn(0f, 1f)) }

    var navSoundBank: String
        get() = prefs.getString("nav_sound_bank_v1", "").orEmpty()
        set(value) = prefs.edit { putString("nav_sound_bank_v1", if (value.isBlank()) "" else com.ambient.tv.ui.sound.NavSoundBank.decode(value).encode()) }

    /** A concrete renderer; the former "auto" (always Media3) and unknown values read as Media3. */
    var playbackBackendKey: String
        get() = prefs.getString(KEY_PLAYBACK_BACKEND, null).takeIf { it in PLAYBACK_BACKENDS } ?: "media3"
        set(value) = prefs.edit { putString(KEY_PLAYBACK_BACKEND, value.takeIf { it in PLAYBACK_BACKENDS } ?: "media3") }

    /** Reactive across the shared TV/phone player and the OSD & Info side panel. */
    private val playerOsdModeIconRevision = androidx.compose.runtime.mutableIntStateOf(0)
    var playerOsdModeIconVisible: Boolean
        get() {
            playerOsdModeIconRevision.intValue
            return prefs.getBoolean("player_osd_mode_icon_visible", true)
        }
        set(value) {
            prefs.edit { putBoolean("player_osd_mode_icon_visible", value) }
            playerOsdModeIconRevision.intValue++
        }

    /** OSD row with renderer, codec, HDR and similar stream badges. */
    var playerTechBadgesVisible: Boolean
        get() = prefs.getBoolean(KEY_PLAYER_TECH_BADGES_VISIBLE, true)
        set(value) = prefs.edit { putBoolean(KEY_PLAYER_TECH_BADGES_VISIBLE, value) }

    /** Action-bar buttons hidden per player, as "PLAYER/BUTTON"; new buttons start visible. */
    var osdHiddenButtons: Set<String>
        get() = prefs.getStringSet(KEY_OSD_HIDDEN_BUTTONS, emptySet()).orEmpty().toSet()
        set(value) = prefs.edit { putStringSet(KEY_OSD_HIDDEN_BUTTONS, value.toSet()) }

    private val performanceOsdRevision = androidx.compose.runtime.mutableIntStateOf(0)
    private val performanceActivationRevisionState = androidx.compose.runtime.mutableIntStateOf(0)
    internal val performanceActivationRevision: Int get() = performanceActivationRevisionState.intValue
    /** 0 = off, 1 = manual, 2 = always. Legacy enabled settings migrate to always. */
    var performanceOsdMode: Int
        get() {
            performanceOsdRevision.intValue
            return prefs.getInt("performance_osd_activation", if (prefs.getBoolean("performance_osd_enabled", false)) 2 else 0).coerceIn(0, 2)
        }
        set(value) {
            val mode = value.coerceIn(0, 2)
            if (mode == performanceOsdMode) return
            prefs.edit { putInt("performance_osd_activation", mode); putBoolean("performance_osd_enabled", mode == 2) }
            performanceActivationRevisionState.intValue++
            performanceOsdRevision.intValue++
        }
    /** Compatibility with older backups and clients. Never represents a temporary session override. */
    var performanceOsdEnabled: Boolean
        get() = performanceOsdMode == 2
        set(value) { performanceOsdMode = if (value) 2 else 0 }
    var gameFrameDiagnosticsMode: Int
        get() { performanceOsdRevision.intValue; return prefs.getInt("game_frame_diagnostics_mode", 0).coerceIn(0, 3) }
        set(value) { prefs.edit { putInt("game_frame_diagnostics_mode", value.coerceIn(0, 3)) }; performanceOsdRevision.intValue++ }
    var performanceOsdPosition: Int
        get() { performanceOsdRevision.intValue; return prefs.getInt("performance_osd_position", -1).coerceIn(-1, 5) }
        set(value) { prefs.edit { putInt("performance_osd_position", value.coerceIn(-1, 5)) }; performanceOsdRevision.intValue++ }
    /** Stable per-card anchor keys, independent of activation and renderer. */
    var statisticsCardPositions: Set<String>
        get() { performanceOsdRevision.intValue; return prefs.getStringSet("statistics_card_positions", emptySet()).orEmpty().toSet() }
        set(value) {
            val valid = value.filter { entry ->
                entry.substringBefore('=') in setOf("fps", "nerds", "drops", "game", "pacing", "transport", "cores", "threads", "moonlight") &&
                    entry.substringAfter('=', "").toIntOrNull()?.let { it in -1..5 } == true
            }.sorted().distinctBy { it.substringBefore('=') }.toSet()
            prefs.edit { putStringSet("statistics_card_positions", valid) }
            performanceOsdRevision.intValue++
        }
    fun statisticsCardPosition(card: String): Int =
        if (card == "hardware") performanceOsdPosition
        else statisticsCardPositions.firstOrNull { it.substringBefore('=') == card }
            ?.substringAfter('=')?.toIntOrNull()?.takeIf { it in -1..5 } ?: -1
    fun setStatisticsCardPosition(card: String, anchor: Int) {
        if (card == "hardware") { performanceOsdPosition = anchor; return }
        statisticsCardPositions = statisticsCardPositions.filterNot { it.substringBefore('=') == card }.toSet() +
            "$card=${anchor.coerceIn(-1, 5)}"
    }
    var statisticsCardLevels: Set<String>
        get() { performanceOsdRevision.intValue; return prefs.getStringSet("statistics_card_levels", emptySet()).orEmpty().toSet() }
        set(value) {
            val valid = value.filter { entry ->
                entry.substringBefore('=') in setOf("fps", "nerds", "drops", "game", "hardware", "pacing", "transport", "cores", "threads", "moonlight") &&
                    entry.substringAfter('=', "").toIntOrNull()?.let { it in 0..4 } == true
            }.sorted().distinctBy { it.substringBefore('=') }.toSet()
            prefs.edit { putStringSet("statistics_card_levels", valid) }
            performanceOsdRevision.intValue++
        }
    fun statisticsCardLevel(card: String): Int =
        statisticsCardLevels.firstOrNull { it.substringBefore('=') == card }
            ?.substringAfter('=')?.toIntOrNull()?.takeIf { it in 0..4 } ?: when (card) {
            "fps", "nerds" -> 3
            "drops" -> 0
            "game" -> when (performanceOsdLevel) { 0 -> 1; 1 -> 2; else -> 3 }
            "pacing", "transport" -> 3
            else -> if (performanceOsdLevel == 2) 3 else performanceOsdLevel
        }
    fun setStatisticsCardLevel(card: String, level: Int) {
        statisticsCardLevels = statisticsCardLevels.filterNot { it.substringBefore('=') == card }.toSet() +
            "$card=${level.coerceIn(0, 4)}"
        // Older clients and dedicated engine integrations still understand three collection levels.
        if (card == "hardware") performanceOsdLevel = level.coerceIn(0, 2)
    }
    var statisticsCardMetrics: Set<String>
        get() { performanceOsdRevision.intValue; return prefs.getStringSet("statistics_card_metrics", emptySet()).orEmpty().toSet() }
        set(value) {
            val valid = value.filter { entry ->
                entry.substringBefore('=') in setOf("fps", "nerds", "drops", "game", "hardware", "pacing", "transport", "cores", "threads", "moonlight") &&
                    entry.contains('=') && entry.substringAfter('=').matches(Regex("[A-Za-z0-9_]{0,40}"))
            }.toSet()
            prefs.edit { putStringSet("statistics_card_metrics", valid) }
            performanceOsdRevision.intValue++
        }
    /** Empty set is explicit; absent card means the normal preset initializes Custom. */
    fun statisticsCardMetricIds(card: String): Set<String>? {
        val entries = statisticsCardMetrics.filter { it.substringBefore('=') == card }
        return if (entries.isEmpty()) null else entries.map { it.substringAfter('=') }.filter { it.isNotEmpty() }.toSet()
    }
    fun setStatisticsCardMetricIds(card: String, ids: Set<String>) {
        statisticsCardMetrics = statisticsCardMetrics.filterNot { it.substringBefore('=') == card }.toSet() +
            ids.map { "$card=$it" } + "$card="
    }
    var statisticsCardActivation: Set<String>
        get() { performanceOsdRevision.intValue; return prefs.getStringSet("statistics_card_activation", emptySet()).orEmpty().toSet() }
        set(value) {
            val valid = value.filter { it.substringBefore('=') in setOf("game", "pacing", "transport", "cores", "threads", "moonlight") &&
                it.substringAfter('=', "") in setOf("0", "1") }.sorted().distinctBy { it.substringBefore('=') }.toSet()
            prefs.edit { putStringSet("statistics_card_activation", valid) }
            performanceOsdRevision.intValue++
        }
    fun statisticsCardEnabled(card: String, default: Boolean): Boolean =
        statisticsCardActivation.firstOrNull { it.substringBefore('=') == card }?.substringAfter('=')?.let { it == "1" } ?: default
    fun setStatisticsCardEnabled(card: String, enabled: Boolean) {
        statisticsCardActivation = statisticsCardActivation.filterNot { it.substringBefore('=') == card }.toSet() +
            "$card=${if (enabled) 1 else 0}"
    }
    // Optional per-card overrides. Missing entries retain the earlier shared defaults.
    var statisticsCardOptions: Set<String>
        get() { performanceOsdRevision.intValue; return prefs.getStringSet("statistics_card_options", emptySet()).orEmpty().toSet() }
        set(value) {
            val valid = value.filter { entry ->
                val key = entry.substringBefore('=')
                val card = key.substringBefore(':')
                val option = key.substringAfter(':', "")
                val number = entry.substringAfter('=', "").toIntOrNull()
                card in setOf("fps", "nerds", "drops", "game", "hardware", "pacing", "transport", "cores", "threads", "moonlight") &&
                    number != null && when (option) {
                        "priority" -> number in 0..9
                        "offset" -> number in -120..120
                        "avoid", "animate", "smooth", "scale", "joined" -> number in 0..1
                        "graphMode" -> number in 0..4
                        "graphHeight" -> number in setOf(48, 76, 104)
                        "interval" -> number in setOf(500, 1000, 2000, 5000)
                        "window" -> number in setOf(15, 30, 60, 120)
                        else -> option.matches(Regex("graph_[A-Za-z0-9_:]{1,48}")) && number in 0..1
                    }
            }.sorted().distinctBy { it.substringBefore('=') }.toSet()
            prefs.edit { putStringSet("statistics_card_options", valid) }
            performanceOsdRevision.intValue++
        }
    fun statisticsCardOption(card: String, option: String, fallback: Int): Int =
        statisticsCardOptions.firstOrNull { it.substringBefore('=') == "$card:$option" }
            ?.substringAfter('=')?.toIntOrNull() ?: fallback
    fun setStatisticsCardOption(card: String, option: String, value: Int) {
        val key = "$card:$option"
        statisticsCardOptions = statisticsCardOptions.filterNot { it.substringBefore('=') == key }.toSet() + "$key=$value"
    }
    var statisticsCardsCombined: Boolean
        get() = statisticsCardOption("hardware", "joined", 0) != 0
        set(value) { setStatisticsCardOption("hardware", "joined", if (value) 1 else 0) }
    fun statisticsGraphSelected(card: String, metric: String, fallback: Boolean): Boolean =
        statisticsCardOption(card, "graph_$metric", if (fallback) 1 else 0) != 0
    fun statisticsGraphMode(card: String, fallback: Int): Int = statisticsCardOption(card, "graphMode", fallback)
    fun statisticsGraphHeight(card: String): Int = statisticsCardOption(card, "graphHeight", 76)
    fun statisticsCardInterval(card: String, fallback: Long = performanceOsdInterval): Long =
        statisticsCardOption(card, "interval", fallback.toInt()).toLong()
    fun statisticsGraphWindow(card: String): Int = statisticsCardOption(card, "window", performanceGraphWindowSeconds)
    fun statisticsGraphSmooth(card: String): Boolean = statisticsCardOption(card, "smooth", if (performanceGraphSmooth) 1 else 0) != 0
    fun statisticsGraphAutoScale(card: String): Boolean = statisticsCardOption(card, "scale", if (performanceGraphAutoScale) 1 else 0) != 0

    /** Save slots only contain statistics configuration, never credentials or runtime measurements. */
    var statisticsProfiles: Set<String>
        get() { performanceOsdRevision.intValue; return prefs.getStringSet("statistics_profiles", emptySet()).orEmpty().toSet() }
        set(value) {
            val valid = value.filter { it.length <= 2048 &&
                (it.substringBefore('|').toIntOrNull()?.let { slot -> slot in 1..3 } == true) &&
                it.split('|', limit = 3).size == 3 }.sorted().take(4096).toSet()
            prefs.edit { putStringSet("statistics_profiles", valid) }
            performanceOsdRevision.intValue++
        }
    fun hasStatisticsProfile(slot: Int): Boolean = "$slot|saved|1" in statisticsProfiles
    fun saveStatisticsProfile(slot: Int) {
        if (slot !in 1..3) return
        val groups = mapOf("position" to statisticsCardPositions, "level" to statisticsCardLevels,
            "metric" to statisticsCardMetrics, "activation" to statisticsCardActivation, "option" to statisticsCardOptions)
        val scalar = listOf("hardwarePosition=$performanceOsdPosition", "hardwareLevel=$performanceOsdLevel",
            "mode=$performanceOsdMode", "gameMode=$gameFrameDiagnosticsMode", "opacity=$performanceOsdOpacity",
            "interval=$performanceOsdInterval", "window=$performanceGraphWindowSeconds",
            "smooth=${if (performanceGraphSmooth) 1 else 0}", "scale=${if (performanceGraphAutoScale) 1 else 0}",
            "history=${if (performanceGraphCpu) 1 else 0}", "graphMetric=$performanceGraphMetric",
            "dropHistory=${if (frameDropOverlayHistory) 1 else 0}")
        statisticsProfiles = statisticsProfiles.filterNot { it.startsWith("$slot|") }.toSet() +
            groups.flatMap { (group, entries) -> entries.map { "$slot|$group|$it" } } +
            scalar.map { "$slot|scalar|$it" } + "$slot|saved|1"
    }
    fun loadStatisticsProfile(slot: Int) {
        if (!hasStatisticsProfile(slot)) return
        val entries = statisticsProfiles.filter { it.startsWith("$slot|") }.map { it.split('|', limit = 3) }
        fun group(name: String) = entries.filter { it[1] == name }.map { it[2] }.toSet()
        val scalar = group("scalar").sorted().associate { it.substringBefore('=') to it.substringAfter('=', "") }
        statisticsCardPositions = group("position")
        statisticsCardLevels = group("level")
        statisticsCardMetrics = group("metric")
        statisticsCardActivation = group("activation")
        statisticsCardOptions = group("option")
        scalar["hardwarePosition"]?.toIntOrNull()?.let { performanceOsdPosition = it }
        scalar["hardwareLevel"]?.toIntOrNull()?.let { performanceOsdLevel = it }
        scalar["mode"]?.toIntOrNull()?.let { performanceOsdMode = it }
        scalar["gameMode"]?.toIntOrNull()?.let { gameFrameDiagnosticsMode = it }
        scalar["opacity"]?.toIntOrNull()?.let { performanceOsdOpacity = it }
        scalar["interval"]?.toLongOrNull()?.let { performanceOsdInterval = it }
        scalar["window"]?.toIntOrNull()?.let { performanceGraphWindowSeconds = it }
        scalar["smooth"]?.let { performanceGraphSmooth = it == "1" }
        scalar["scale"]?.let { performanceGraphAutoScale = it == "1" }
        scalar["history"]?.let { performanceGraphCpu = it == "1" }
        scalar["graphMetric"]?.let { performanceGraphMetric = it }
        scalar["dropHistory"]?.let { frameDropOverlayHistory = it == "1" }
    }
    var performanceOsdOpacity: Int
        get() { performanceOsdRevision.intValue; return prefs.getInt("performance_osd_opacity", 70).coerceIn(0, 100) }
        set(value) { prefs.edit { putInt("performance_osd_opacity", value.coerceIn(0, 100)) }; performanceOsdRevision.intValue++ }
    var performanceGraphWindowSeconds: Int
        get() { performanceOsdRevision.intValue; return prefs.getInt("performance_graph_window", 60).takeIf { it in listOf(15, 30, 60, 120) } ?: 60 }
        set(value) { prefs.edit { putInt("performance_graph_window", value.takeIf { it in listOf(15, 30, 60, 120) } ?: 60) }; performanceOsdRevision.intValue++ }
    var performanceGraphSmooth: Boolean
        get() { performanceOsdRevision.intValue; return prefs.getBoolean("performance_graph_smooth", true) }
        set(value) { prefs.edit { putBoolean("performance_graph_smooth", value) }; performanceOsdRevision.intValue++ }
    var performanceGraphAutoScale: Boolean
        get() { performanceOsdRevision.intValue; return prefs.getBoolean("performance_graph_auto_scale", false) }
        set(value) { prefs.edit { putBoolean("performance_graph_auto_scale", value) }; performanceOsdRevision.intValue++ }
    var performanceGraphMetric: String
        get() {
            performanceOsdRevision.intValue
            return prefs.getString("performance_graph_metric", "app_cpu")?.takeIf(::validPerformanceGraphMetric) ?: "app_cpu"
        }
        set(value) {
            prefs.edit { putString("performance_graph_metric", value.takeIf(::validPerformanceGraphMetric) ?: "app_cpu") }
            performanceOsdRevision.intValue++
        }
    private fun validPerformanceGraphMetric(value: String): Boolean =
        value in setOf("app_cpu", "system_cpu", "gpu", "ram", "app_ram",
            "stream:network_gap", "stream:output_discard", "stream:callback_deficit",
            "stream:rtt", "stream:release_latency", "stream:input_dispatch") ||
            (value.startsWith("core:") && value.substringAfter(':').toIntOrNull()?.let { it in 0..255 } == true)
    var performanceGraphCpu: Boolean
        get() { performanceOsdRevision.intValue; return prefs.getBoolean("performance_graph_cpu", false) }
        set(value) { prefs.edit { putBoolean("performance_graph_cpu", value) }; performanceOsdRevision.intValue++ }
    var performanceOsdLevel: Int
        get() { performanceOsdRevision.intValue; return prefs.getInt("performance_osd_level", 1).coerceIn(0, 2) }
        set(value) { prefs.edit { putInt("performance_osd_level", value.coerceIn(0, 2)) }; performanceOsdRevision.intValue++ }
    var performanceOsdInterval: Long
        get() { performanceOsdRevision.intValue; return prefs.getLong("performance_osd_interval", 1000L).takeIf { it in listOf(500L, 1000L, 2000L, 5000L) } ?: 1000L }
        set(value) { prefs.edit { putLong("performance_osd_interval", value.takeIf { it in listOf(500L, 1000L, 2000L, 5000L) } ?: 1000L) }; performanceOsdRevision.intValue++ }

    private val liveTvOptionsRevision = androidx.compose.runtime.mutableIntStateOf(0)
    var liveTimeshiftEnabled: Boolean
        get() { liveTvOptionsRevision.intValue; return prefs.getBoolean("live_timeshift_enabled", false) }
        set(value) { prefs.edit { putBoolean("live_timeshift_enabled", value) }; liveTvOptionsRevision.intValue++ }
    var liveDirectRecordEnabled: Boolean
        get() { liveTvOptionsRevision.intValue; return prefs.getBoolean("live_direct_record_enabled", false) }
        set(value) { prefs.edit { putBoolean("live_direct_record_enabled", value) }; liveTvOptionsRevision.intValue++ }

    internal val hasLiveTimeshiftSize: Boolean get() = prefs.contains("live_timeshift_mb")

    @Synchronized
    internal fun initializeLiveTimeshiftSize(megabytes: Int) {
        if (!hasLiveTimeshiftSize) liveTimeshiftMb = megabytes
    }

    /** Live TV timeshift buffer on this device in MiB; 0 = off. Applies to every live source. */
    var liveTimeshiftMb: Int
        get() = prefs.getInt("live_timeshift_mb", 1024).takeIf { it in LIVE_TIMESHIFT_SIZES } ?: 1024
        set(value) = prefs.edit { putInt("live_timeshift_mb", value.takeIf { it in LIVE_TIMESHIFT_SIZES } ?: 1024) }

    /** TVHeadend can use a different decoder than Plex. Existing installations inherit the
     * global selection until a TVHeadend-specific choice is made. */
    var tvheadendPlaybackBackendKey: String
        get() = prefs.getString(KEY_TVH_PLAYBACK_BACKEND, null)
            .takeIf { it in PLAYBACK_BACKENDS }
            ?: playbackBackendKey
        set(value) = prefs.edit { putString(KEY_TVH_PLAYBACK_BACKEND, value.takeIf { it in PLAYBACK_BACKENDS } ?: "media3") }

    /** Android system PiP on phones when the user leaves while video is playing. */
    var autoPictureInPicture: Boolean
        get() = prefs.getBoolean(KEY_HANDHELD_AUTO_PIP, true)
        set(value) = prefs.edit { putBoolean(KEY_HANDHELD_AUTO_PIP, value) }

    var visibleBackgroundVideoPlayback: Boolean
        get() = prefs.getBoolean(KEY_VISIBLE_BACKGROUND_VIDEO_PLAYBACK, false)
        set(value) = prefs.edit { putBoolean(KEY_VISIBLE_BACKGROUND_VIDEO_PLAYBACK, value) }

    var backgroundVideoDimPercent: Int
        get() = prefs.getInt("background_video_dim_percent", 75).coerceIn(60, 90)
        set(value) = prefs.edit { putInt("background_video_dim_percent", value.coerceIn(60, 90)) }

    var mpvVideoOutputModeKey: String
        get() = prefs.getString(KEY_MPV_VIDEO_OUTPUT_MODE, "direct").takeIf { it in MPV_VIDEO_OUTPUT_MODES } ?: "direct"
        set(value) = prefs.edit { putString(KEY_MPV_VIDEO_OUTPUT_MODE, value.takeIf { it in MPV_VIDEO_OUTPUT_MODES } ?: "direct") }

    var mpvVideoDecoderKey: String
        get() = prefs.getString("mpv_video_decoder", "auto").takeIf { it in MPV_VIDEO_DECODERS } ?: "auto"
        set(value) = prefs.edit { putString("mpv_video_decoder", value.takeIf { it in MPV_VIDEO_DECODERS } ?: "auto") }

    /** MPV: HDR10 on an HDR10 display through gpu-next/Vulkan so shaders run (off = direct surface). */
    var mpvHdrGpuEnabled: Boolean
        get() = prefs.getBoolean("mpv_hdr_gpu", false)
        set(value) = prefs.edit { putBoolean("mpv_hdr_gpu", value) }

    var vlcHdrGpuEnabled: Boolean
        get() = prefs.getBoolean("vlc_hdr_gpu", false)
        set(value) = prefs.edit { putBoolean("vlc_hdr_gpu", value) }

    var vlcExperimentalFeaturesEnabled: Boolean
        get() = prefs.getBoolean("vlc_experimental_features_enabled", false)
        set(value) = prefs.edit { putBoolean("vlc_experimental_features_enabled", value) }

    var vlcVideoOutputModeKey: String
        get() = prefs.getString("vlc_video_output_mode", "auto").takeIf { it in VLC_VIDEO_OUTPUT_MODES } ?: "auto"
        set(value) = prefs.edit { putString("vlc_video_output_mode", value.takeIf { it in VLC_VIDEO_OUTPUT_MODES } ?: "auto") }

    var audioSettings: AudioSettings
        get() = prefs.getString("audio_settings_v1", null)?.let {
            // Stats-for-Nerds is session-only; ignore any legacy persisted true.
            runCatching {
                val saved = json.decodeFromString<AudioSettings>(it).normalized().copy(performanceHint = false)
                // Older releases stored their untouched default as TV. Upgrade that default to
                // route-following Auto; keep every customized or explicitly different profile.
                if (saved.selectedProfile == "tv" && saved.profiles.values.all { profile -> profile == AudioOptions() })
                    saved.copy(selectedProfile = "auto") else saved
            }.getOrNull()
        } ?: AudioSettings()
        set(value) {
            prefs.edit().putString(
                "audio_settings_v1",
                json.encodeToString(value.normalized().copy(performanceHint = false)),
            ).apply()
        }

    /** Per-title picture/filter choices, newest [TitleVideoSettings.MAX_TITLES] titles. */
    var titleVideoSettings: Map<String, TitleVideoSettings>
        get() = titlePrefs.getString("title_video_settings_v1", null)?.let { raw ->
            runCatching { decodeCached("title_video_settings_v1", raw) { json.decodeFromString<Map<String, TitleVideoSettings>>(it) } }.getOrNull()
        } ?: emptyMap()
        set(value) { titlePrefs.edit { putString("title_video_settings_v1", json.encodeToString(value)) } }

    /** Season/series/collection picture and audio choices ("season:<source>:<server>:<id>" etc.), newest [TitleVideoSettings.MAX_SCOPES]. */
    var scopedVideoSettings: Map<String, TitleVideoSettings>
        get() = titlePrefs.getString("scoped_video_settings_v1", null)?.let { raw ->
            runCatching { decodeCached("scoped_video_settings_v1", raw) { json.decodeFromString<Map<String, TitleVideoSettings>>(it) } }.getOrNull()
        } ?: emptyMap()
        set(value) { titlePrefs.edit { putString("scoped_video_settings_v1", json.encodeToString(value)) } }

    /**
     * "Remember changes for" per series (or title): series/title anchor key -> "<SCOPE>:<layer key>".
     * Device-local player state, not part of settings backups.
     */
    var videoScopeChoices: Map<String, String>
        get() = titlePrefs.getString("video_scope_choices_v1", null)?.let { raw ->
            runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrNull()
        } ?: emptyMap()
        set(value) { titlePrefs.edit { putString("video_scope_choices_v1", json.encodeToString(value)) } }

    /** Width presets use a new storage key; preserve v1 so collapsed height variants can be recovered. */
    var resolutionVideoProfiles: Map<String, ResolutionVideoProfile>
        get() {
            val current = prefs.getString("resolution_video_profiles_width_v2", null)
            val raw = current ?: prefs.getString("resolution_video_profiles_v1", null) ?: return emptyMap()
            val profiles = runCatching {
                VideoResolutionClass.migrateProfiles(json.decodeFromString<Map<String, ResolutionVideoProfile>>(raw))
            }.getOrNull() ?: return emptyMap()
            if (current == null) prefs.edit { putString("resolution_video_profiles_width_v2", json.encodeToString(profiles)) }
            return profiles
        }
        set(value) = prefs.edit {
            putString("resolution_video_profiles_width_v2", json.encodeToString(VideoResolutionClass.migrateProfiles(value)))
        }

    var mpvImageOptions: MpvImageOptions
        get() = prefs.getString("mpv_image_options", null)?.let {
            runCatching { json.decodeFromString<MpvImageOptions>(it).normalized() }.getOrNull()
        } ?: MpvImageOptions(scaler = mpvScalingFilterKey, deband = if (mpvDebandEnabled) "medium" else "off")
        set(value) {
            val safe = value.normalized()
            prefs.edit { putString("mpv_image_options", json.encodeToString(safe)) }
            mpvScalingFilterKey = safe.scaler
            mpvDebandEnabled = safe.deband != "off"
        }

    var vlcImageOptions: VlcImageOptions
        get() = prefs.getString("vlc_image_options", null)?.let {
            runCatching { json.decodeFromString<VlcImageOptions>(it).normalized() }.getOrNull()
        } ?: VlcImageOptions(scaler = vlcScalingFilterKey)
        set(value) {
            val safe = value.normalized()
            prefs.edit { putString("vlc_image_options", json.encodeToString(safe)) }
            vlcScalingFilterKey = safe.scaler
        }

    var media3ImageOptions: Media3ImageOptions
        get() = prefs.getString("media3_image_options", null)?.let {
            runCatching { json.decodeFromString<Media3ImageOptions>(it).normalized() }.getOrNull()
        } ?: Media3ImageOptions()
        set(value) = prefs.edit { putString("media3_image_options", json.encodeToString(value.normalized())) }

    var mpvScalingFilterKey: String
        get() = prefs.getString(KEY_MPV_SCALING_FILTER, "lanczos").takeIf { it in MPV_SCALING_FILTERS } ?: "lanczos"
        set(value) = prefs.edit { putString(KEY_MPV_SCALING_FILTER, value.takeIf { it in MPV_SCALING_FILTERS } ?: "lanczos") }

    var mpvDebandEnabled: Boolean
        get() = prefs.getBoolean(KEY_MPV_DEBAND, true)
        set(value) = prefs.edit { putBoolean(KEY_MPV_DEBAND, value) }

    var vlcScalingFilterKey: String
        get() = prefs.getString(KEY_VLC_SCALING_FILTER, "bilinear").takeIf { it in VLC_SCALING_FILTERS } ?: "bilinear"
        set(value) = prefs.edit { putString(KEY_VLC_SCALING_FILTER, value.takeIf { it in VLC_SCALING_FILTERS } ?: "bilinear") }

    /**
     * Global audio passthrough for library + live playback (Plex/JF/Emby/Files/TVH/YouTube).
     * Migrated from legacy [KEY_PLEX_AUDIO_PASSTHROUGH] / [KEY_TVH_AUDIO_PASSTHROUGH]:
     * if either old flag was true → true.
     *
     * Unset means "Automatisch" (true): only formats the current output confirms are ever sent
     * as bitstream (see planAudioOutput), so this is safe on phones and stereo outputs. A stored
     * value, including an explicit "off", is never overridden.
     */
    var mediaAudioPassthroughEnabled: Boolean
        get() {
            migrateMediaAudioPassthroughOnce()
            return prefs.getBoolean(KEY_MEDIA_AUDIO_PASSTHROUGH, MEDIA_AUDIO_PASSTHROUGH_DEFAULT)
        }
        set(value) {
            migrateMediaAudioPassthroughOnce()
            prefs.edit { putBoolean(KEY_MEDIA_AUDIO_PASSTHROUGH, value) }
        }

    /** One-shot: OR of legacy plex/tvh flags into [KEY_MEDIA_AUDIO_PASSTHROUGH], then drop old keys. */
    private fun migrateMediaAudioPassthroughOnce() {
        if (prefs.contains(KEY_MEDIA_AUDIO_PASSTHROUGH)) return
        // Nothing to migrate: leave the key unset so the default applies.
        if (!prefs.contains(KEY_PLEX_AUDIO_PASSTHROUGH) && !prefs.contains(KEY_TVH_AUDIO_PASSTHROUGH)) return
        val enabled = prefs.getBoolean(KEY_PLEX_AUDIO_PASSTHROUGH, false) ||
            prefs.getBoolean(KEY_TVH_AUDIO_PASSTHROUGH, false)
        prefs.edit {
            putBoolean(KEY_MEDIA_AUDIO_PASSTHROUGH, enabled)
            remove(KEY_PLEX_AUDIO_PASSTHROUGH)
            remove(KEY_TVH_AUDIO_PASSTHROUGH)
        }
    }

    var audioVisualizerModeKey: String
        get() = prefs.getString(KEY_AUDIO_VISUALIZER_MODE, "projectm") ?: "projectm"
        set(value) = prefs.edit { putString(KEY_AUDIO_VISUALIZER_MODE, value) }

    var projectmShowPresetName: Boolean
        get() = prefs.getBoolean(KEY_PROJECTM_SHOW_PRESET_NAME, true)
        set(value) = prefs.edit { putBoolean(KEY_PROJECTM_SHOW_PRESET_NAME, value) }

    var projectmPresetShuffle: Boolean
        get() = prefs.getBoolean(KEY_PROJECTM_PRESET_SHUFFLE, true)
        set(value) = prefs.edit { putBoolean(KEY_PROJECTM_PRESET_SHUFFLE, value) }

    var projectmPresetIntervalSeconds: Int
        get() = prefs.getInt(KEY_PROJECTM_PRESET_INTERVAL, 60).coerceIn(10, 600)
        set(value) = prefs.edit { putInt(KEY_PROJECTM_PRESET_INTERVAL, value.coerceIn(10, 600)) }

    var projectmTransitionSeconds: Int
        get() = prefs.getInt(KEY_PROJECTM_TRANSITION_SECONDS, 2).coerceIn(0, 10)
        set(value) = prefs.edit { putInt(KEY_PROJECTM_TRANSITION_SECONDS, value.coerceIn(0, 10)) }

    var projectmQualityKey: String
        get() = prefs.getString(KEY_PROJECTM_QUALITY, "balanced") ?: "balanced"
        set(value) = prefs.edit { putString(KEY_PROJECTM_QUALITY, value) }

    var projectmResolutionKey: String
        get() = com.ambient.tv.ui.common.projectm.ProjectMRenderResolution.normalize(prefs.getString(KEY_PROJECTM_RESOLUTION, null))
        set(value) = prefs.edit { putString(KEY_PROJECTM_RESOLUTION, com.ambient.tv.ui.common.projectm.ProjectMRenderResolution.normalize(value)) }

    var projectmHdr4kAllowed: Boolean
        get() = prefs.getBoolean(KEY_PROJECTM_HDR_4K, false)
        set(value) = prefs.edit { putBoolean(KEY_PROJECTM_HDR_4K, value) }

    /** projectM HDR only: widen BT.709 preset colours towards P3 (stylistic, off by default). */
    var projectmHdrVivid: Boolean
        get() = prefs.getBoolean(KEY_PROJECTM_HDR_VIVID, false)
        set(value) = prefs.edit { putBoolean(KEY_PROJECTM_HDR_VIVID, value) }

    var projectmPresetCategoryKey: String
        get() = prefs.getString(KEY_PROJECTM_CATEGORY, "all") ?: "all"
        set(value) = prefs.edit { putString(KEY_PROJECTM_CATEGORY, value) }


    var youtubeSponsorBlockEnabled: Boolean
        get() = prefs.getBoolean(KEY_YOUTUBE_SPONSORBLOCK, true)
        set(value) = prefs.edit { putBoolean(KEY_YOUTUBE_SPONSORBLOCK, value) }

    /** SponsorBlock action per category (see SponsorBlockCategories). */
    var youtubeSponsorBlockModes: Map<String, String>
        get() = com.ambient.tv.youtube.SponsorBlockCategories.parse(prefs.getString("youtube_sponsorblock_modes", null))
        set(value) = prefs.edit { putString("youtube_sponsorblock_modes", com.ambient.tv.youtube.SponsorBlockCategories.format(value)) }

    /** SmartTube: offer YouTube's automatically generated captions. */
    var youtubeAutoCaptions: Boolean
        get() = prefs.getBoolean("youtube_auto_captions", true)
        set(value) = prefs.edit { putBoolean("youtube_auto_captions", value) }

    /** SmartTube: no watch history and positions are sent to YouTube. */
    var youtubeHistoryPaused: Boolean
        get() = prefs.getBoolean("youtube_history_paused", false)
        set(value) = prefs.edit { putBoolean("youtube_history_paused", value) }

    /** SmartTube: Shorts are left out of Home, Subscriptions, channels and search (not the Shorts section). */
    var youtubeHideShorts: Boolean
        get() = prefs.getBoolean("youtube_hide_shorts", false)
        set(value) = prefs.edit { putBoolean("youtube_hide_shorts", value) }

    /** SmartTube: live and upcoming streams are left out of Subscriptions. */
    var youtubeHideLiveInSubscriptions: Boolean
        get() = prefs.getBoolean("youtube_hide_live_subscriptions", false)
        set(value) = prefs.edit { putBoolean("youtube_hide_live_subscriptions", value) }

    /** SmartTube: DeArrow community titles and thumbnails instead of clickbait. */
    var youtubeDeArrow: Boolean
        get() = prefs.getBoolean("youtube_dearrow", false)
        set(value) = prefs.edit { putBoolean("youtube_dearrow", value) }

    /** False: no SponsorBlock marks or buttons; every category not set to "off" is skipped automatically. */
    var youtubeSponsorBlockShowSegments: Boolean
        get() = prefs.getBoolean("youtube_sponsorblock_show_segments", true)
        set(value) = prefs.edit { putBoolean("youtube_sponsorblock_show_segments", value) }

    /** What the player does per category, with [youtubeSponsorBlockShowSegments] applied. */
    val youtubeSponsorBlockEffectiveModes: Map<String, String>
        get() = youtubeSponsorBlockModes.let { modes ->
            if (youtubeSponsorBlockShowSegments) modes else modes.mapValues { (_, mode) -> if (mode == "off") "off" else "auto" }
        }

    /**
     * SmartTube's own subtitle switch, independent of the app-wide subtitle mode (whose default
     * is off): on shows captions in the viewer's language, off hides them for SmartTube only.
     */
    var youtubeSubtitlesEnabled: Boolean
        get() = prefs.getBoolean(KEY_YOUTUBE_SUBTITLES, true)
        set(value) = prefs.edit { putBoolean(KEY_YOUTUBE_SUBTITLES, value) }

    var youtubeAutoplayNextEnabled: Boolean
        get() = prefs.getBoolean(KEY_YOUTUBE_AUTOPLAY_NEXT, false)
        set(value) = prefs.edit { putBoolean(KEY_YOUTUBE_AUTOPLAY_NEXT, value) }

    /** Monogram's own choice, like SmartTube's; the post page stays the default. */
    var telegramMediaSelectionBehaviorKey: String
        get() = MediaSelectionPreferences.normalize(
            prefs.getString(KEY_TELEGRAM_MEDIA_SELECTION_BEHAVIOR, MediaSelectionPreferences.DETAILS),
            MediaSelectionPreferences.DETAILS,
        )
        set(value) = prefs.edit {
            putString(
                KEY_TELEGRAM_MEDIA_SELECTION_BEHAVIOR,
                MediaSelectionPreferences.normalize(value, MediaSelectionPreferences.DETAILS),
            )
        }

    /** Independent of [mediaSelectionBehaviorKey]. Play immediately is the YouTube default. */
    var youtubeMediaSelectionBehaviorKey: String
        get() = MediaSelectionPreferences.normalize(
            prefs.getString(KEY_YOUTUBE_MEDIA_SELECTION_BEHAVIOR, MediaSelectionPreferences.PLAY),
            MediaSelectionPreferences.PLAY,
        )
        set(value) = prefs.edit {
            putString(
                KEY_YOUTUBE_MEDIA_SELECTION_BEHAVIOR,
                MediaSelectionPreferences.normalize(value, MediaSelectionPreferences.PLAY),
            )
        }

    var creditsSkipMode: String
        get() = prefs.getString("credits_skip_mode", "button")?.takeIf { it in listOf("off", "button", "auto") } ?: "button"
        set(value) = prefs.edit { putString("credits_skip_mode", value.takeIf { it in listOf("off", "button", "auto") } ?: "button") }

    var introSkipMode: String
        get() = prefs.getString("intro_skip_mode", "button")?.takeIf { it in listOf("off", "button", "auto") } ?: "button"
        set(value) = prefs.edit { putString("intro_skip_mode", value.takeIf { it in listOf("off", "button", "auto") } ?: "button") }

    var nextUpEnabled: Boolean
        get() = prefs.getBoolean(KEY_NEXT_UP_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_NEXT_UP_ENABLED, value) }

    var nextUpLeadSeconds: Int
        get() = prefs.getInt(KEY_NEXT_UP_LEAD_SECONDS, 30).takeIf { it in NEXT_UP_LEAD_SECONDS } ?: 30
        set(value) = prefs.edit { putInt(KEY_NEXT_UP_LEAD_SECONDS, value.takeIf { it in NEXT_UP_LEAD_SECONDS } ?: 30) }

    /** Zero keeps normal end-of-video autoplay. */
    var nextUpCreditsDelaySeconds: Int
        get() = prefs.getInt("next_up_credits_delay_seconds", 0).takeIf { it in listOf(0, 5, 10, 15, 30) } ?: 0
        set(value) = prefs.edit { putInt("next_up_credits_delay_seconds", value.takeIf { it in listOf(0, 5, 10, 15, 30) } ?: 0) }

    var nextUpAutoplayEpisodes: Boolean
        get() = prefs.getBoolean(KEY_NEXT_UP_AUTOPLAY_EPISODES, false)
        set(value) = prefs.edit { putBoolean(KEY_NEXT_UP_AUTOPLAY_EPISODES, value) }

    var nextUpAutoplayCollections: Boolean
        get() = prefs.getBoolean(KEY_NEXT_UP_AUTOPLAY_COLLECTIONS, false)
        set(value) = prefs.edit { putBoolean(KEY_NEXT_UP_AUTOPLAY_COLLECTIONS, value) }

    var nextUpOverlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_NEXT_UP_OVERLAY_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_NEXT_UP_OVERLAY_ENABLED, value) }

    var nextUpMinimalEnabled: Boolean
        get() = prefs.getBoolean(KEY_NEXT_UP_MINIMAL_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_NEXT_UP_MINIMAL_ENABLED, value) }

    var nextUpStillWatchingEpisodes: Int
        get() = prefs.getInt(KEY_NEXT_UP_STILL_WATCHING, 3).takeIf { it in NEXT_UP_STILL_WATCHING_VALUES } ?: 3
        set(value) = prefs.edit { putInt(KEY_NEXT_UP_STILL_WATCHING, value.takeIf { it in NEXT_UP_STILL_WATCHING_VALUES } ?: 3) }

    var youtubeNextUpStillWatching: Int
        get() = prefs.getInt("youtube_next_up_still_watching", 0).takeIf { it in NEXT_UP_STILL_WATCHING_VALUES } ?: 0
        set(value) = prefs.edit { putInt("youtube_next_up_still_watching", value.takeIf { it in NEXT_UP_STILL_WATCHING_VALUES } ?: 0) }

    var nextUpConfirmationTimeoutSeconds: Int
        get() = prefs.getInt("next_up_confirmation_timeout_seconds", 60).takeIf { it in NEXT_UP_CONFIRMATION_TIMEOUT_VALUES } ?: 60
        set(value) = prefs.edit { putInt("next_up_confirmation_timeout_seconds", value.takeIf { it in NEXT_UP_CONFIRMATION_TIMEOUT_VALUES } ?: 60) }

    private fun legacySourceNextUp() = SourceNextUpSettings(
        enabled = nextUpEnabled, overlayEnabled = nextUpOverlayEnabled,
        minimalEnabled = nextUpMinimalEnabled, leadSeconds = nextUpLeadSeconds,
        confirmationTimeoutSeconds = nextUpConfirmationTimeoutSeconds,
    )

    var smartTubeNextUp: SourceNextUpSettings
        get() = runCatching { json.decodeFromString<SourceNextUpSettings>(prefs.getString("smarttube_next_up", "{}") ?: "{}") }
            .getOrDefault(SourceNextUpSettings()).normalized()
        set(value) = prefs.edit { putString("smarttube_next_up", json.encodeToString(value.normalized())) }

    var monogramNextUp: MonogramNextUpSettings
        get() = runCatching { json.decodeFromString<MonogramNextUpSettings>(prefs.getString("monogram_next_up", "{}") ?: "{}") }
            .getOrDefault(MonogramNextUpSettings()).normalized()
        set(value) = prefs.edit { putString("monogram_next_up", json.encodeToString(value.normalized())) }

    init {
        // Snapshot legacy shared values once. Subsequent library edits must never alter either source.
        if (!prefs.contains("smarttube_next_up")) smartTubeNextUp = legacySourceNextUp()
        if (!prefs.contains("monogram_next_up")) monogramNextUp = MonogramNextUpSettings(
            legacySourceNextUp(), nextUpAutoplayCollections, nextUpStillWatchingEpisodes,
        )
    }

    fun nextUpPanelSettings(source: String): NextUpPanelSettings = when (source) {
        "youtube" -> smartTubeNextUp.let { NextUpPanelSettings(it.overlayEnabled, it.minimalEnabled, it.leadSeconds) }
        "telegram" -> monogramNextUp.presentation.let { NextUpPanelSettings(it.overlayEnabled, it.minimalEnabled, it.leadSeconds) }
        else -> NextUpPanelSettings(nextUpOverlayEnabled, nextUpMinimalEnabled, nextUpLeadSeconds, nextUpCreditsDelaySeconds)
    }

    /** Writes only the panel's fields; every other option of that source keeps its value. */
    fun setNextUpPanelSettings(source: String, value: NextUpPanelSettings) {
        fun SourceNextUpSettings.edited() = copy(overlayEnabled = value.overlayEnabled,
            minimalEnabled = value.minimalEnabled, leadSeconds = value.leadSeconds)
        when (source) {
            "youtube" -> smartTubeNextUp = smartTubeNextUp.edited()
            "telegram" -> monogramNextUp = monogramNextUp.let { it.copy(presentation = it.presentation.edited()) }
            else -> {
                nextUpOverlayEnabled = value.overlayEnabled
                nextUpMinimalEnabled = value.minimalEnabled
                nextUpLeadSeconds = value.leadSeconds
                value.creditsDelaySeconds?.let { nextUpCreditsDelaySeconds = it }
            }
        }
    }

    fun nextUpMinimalForSource(source: String): Boolean = when (source) {
        "youtube" -> smartTubeNextUp.minimalEnabled
        "telegram" -> monogramNextUp.presentation.minimalEnabled
        else -> nextUpMinimalEnabled
    }

    /** Sleep timer armed at the start of every playback session (not on zapping/next episode). */
    var sleepAutoStartKey: String
        get() = prefs.getString(KEY_SLEEP_AUTO_START, null)?.takeIf { it in SLEEP_AUTO_START_KEYS } ?: SLEEP_AUTO_START_OFF
        set(value) = prefs.edit { putString(KEY_SLEEP_AUTO_START, value.takeIf { it in SLEEP_AUTO_START_KEYS } ?: SLEEP_AUTO_START_OFF) }

    /** Non-pausing notice this many minutes before a timed sleep stop; 0 = off. */
    /** Daily stop time as minute of day (0..1439), [SLEEP_DAILY_STOP_OFF] when off. */
    var sleepDailyStopMinute: Int
        get() = prefs.getInt(KEY_SLEEP_DAILY_STOP, SLEEP_DAILY_STOP_OFF).takeIf { it in 0 until 1440 } ?: SLEEP_DAILY_STOP_OFF
        set(value) = prefs.edit { putInt(KEY_SLEEP_DAILY_STOP, value.takeIf { it in 0 until 1440 } ?: SLEEP_DAILY_STOP_OFF) }

    var sleepWarningMinutes: Int
        get() = prefs.getInt(KEY_SLEEP_WARNING_MINUTES, SLEEP_WARNING_DEFAULT).takeIf { it in SLEEP_WARNING_VALUES } ?: SLEEP_WARNING_DEFAULT
        set(value) = prefs.edit { putInt(KEY_SLEEP_WARNING_MINUTES, value.takeIf { it in SLEEP_WARNING_VALUES } ?: SLEEP_WARNING_DEFAULT) }

    /** SmartTube-style YouTube sections visible on the YouTube screen, in display order. */
    var youtubeFeedKeys: List<String>
        get() {
            val raw = prefs.getString(KEY_YOUTUBE_FEEDS, null)
            val allowed = YOUTUBE_FEED_KEYS
            val parsed = raw?.split(',')?.map(String::trim)?.filter { it in allowed }?.distinct().orEmpty()
            // Lists saved before the Channels section existed get it once, after Subscriptions.
            if (parsed.isNotEmpty() && !prefs.getBoolean(KEY_YOUTUBE_FEEDS_CHANNELS_OFFERED, false)) {
                val anchor = parsed.indexOf("subscriptions").takeIf { it >= 0 } ?: parsed.indexOf("home")
                val migrated = if ("channels" in parsed) parsed
                    else parsed.toMutableList().apply { add(anchor + 1, "channels") }
                prefs.edit {
                    putString(KEY_YOUTUBE_FEEDS, migrated.joinToString(","))
                    putBoolean(KEY_YOUTUBE_FEEDS_CHANNELS_OFFERED, true)
                }
                return migrated
            }
            return parsed.ifEmpty { DEFAULT_YOUTUBE_FEEDS }
        }
        set(value) {
            val normalized = value.filter { it in YOUTUBE_FEED_KEYS }.distinct().ifEmpty { listOf("home") }
            prefs.edit {
                putString(KEY_YOUTUBE_FEEDS, normalized.joinToString(","))
                putBoolean(KEY_YOUTUBE_FEEDS_CHANNELS_OFFERED, true)
            }
        }

    /** SmartTube section opened as its start page; falls back to Home when that section is switched off. */
    var youtubeStartFeedKey: String
        get() = prefs.getString(KEY_YOUTUBE_START_FEED, null)?.takeIf { it in youtubeFeedKeys } ?: "home"
        set(value) = prefs.edit { putString(KEY_YOUTUBE_START_FEED, value.takeIf { it in YOUTUBE_FEED_KEYS } ?: "home") }

    /** 0 = automatic/unlimited, otherwise maximum video height in pixels. */
    var youtubeMaxVideoHeight: Int
        get() = prefs.getInt(KEY_YOUTUBE_MAX_VIDEO_HEIGHT, 0).takeIf { it in setOf(0, 720, 1080, 1440, 2160) } ?: 0
        set(value) = prefs.edit { putInt(KEY_YOUTUBE_MAX_VIDEO_HEIGHT, value.takeIf { it in setOf(0, 720, 1080, 1440, 2160) } ?: 0) }

    /** SmartTube player network engine ([com.ambient.tv.ui.player.MEDIA3_NETWORK_ENGINES]); OkHttp as before. */
    var youtubeNetworkEngine: String
        get() = prefs.getString(KEY_YOUTUBE_NETWORK_ENGINE, null)?.takeIf { it in com.ambient.tv.ui.player.MEDIA3_NETWORK_ENGINES }
            ?: com.ambient.tv.ui.player.MEDIA3_NETWORK_OKHTTP
        set(value) = prefs.edit { putString(KEY_YOUTUBE_NETWORK_ENGINE,
            value.takeIf { it in com.ambient.tv.ui.player.MEDIA3_NETWORK_ENGINES } ?: com.ambient.tv.ui.player.MEDIA3_NETWORK_OKHTTP) }

    /** SmartTube player buffer size: low, medium (Media3 default) or high. */
    var youtubeBufferKey: String
        get() = prefs.getString(KEY_YOUTUBE_BUFFER, null)?.takeIf { it in com.ambient.tv.ui.player.MEDIA3_BUFFER_KEYS } ?: "medium"
        set(value) = prefs.edit { putString(KEY_YOUTUBE_BUFFER, value.takeIf { it in com.ambient.tv.ui.player.MEDIA3_BUFFER_KEYS } ?: "medium") }

    /** SmartTube video format preset key ([com.ambient.tv.youtube.YOUTUBE_VIDEO_PRESETS]); "auto" = per-device default. */
    var youtubeVideoPreset: String
        get() = prefs.getString(KEY_YOUTUBE_VIDEO_PRESET, null)?.takeIf { com.ambient.tv.youtube.youtubeVideoPreset(it) != null }
            ?: com.ambient.tv.youtube.YOUTUBE_PRESET_AUTO
        set(value) = prefs.edit { putString(KEY_YOUTUBE_VIDEO_PRESET,
            value.takeIf { com.ambient.tv.youtube.youtubeVideoPreset(it) != null } ?: com.ambient.tv.youtube.YOUTUBE_PRESET_AUTO) }

    /** D-pad Up/Down big-jump seek amount in the video player, in seconds. */
    /** Remote/keyboard key bindings: action key -> "keyCode:long" (see ui.keyboard.KeyBindings). */
    var keyBindings: Map<String, String>
        get() = runCatching { json.decodeFromString<Map<String, String>>(prefs.getString("key_bindings", "{}")!!) }.getOrDefault(emptyMap())
        set(value) = prefs.edit { putString("key_bindings", json.encodeToString(value)) }

    /** Game picture filters and core options (see games.GameSettingsState). */
    var gameSettings: Map<String, String>
        get() = runCatching { json.decodeFromString<Map<String, String>>(prefs.getString("game_settings", "{}")!!) }.getOrDefault(emptyMap())
        set(value) = prefs.edit { putString("game_settings", json.encodeToString(value)) }

    /** Game input: players and key layouts of controllers, keyboards and remotes (ui.gamepad.retro). */
    var retroInputSettings: Map<String, String>
        get() = runCatching { json.decodeFromString<Map<String, String>>(prefs.getString("retro_input_settings", "{}")!!) }.getOrDefault(emptyMap())
        set(value) = prefs.edit { putString("retro_input_settings", json.encodeToString(value)) }

    /** Controller options and button overrides (see ui.gamepad.GamepadConfig.encode). */
    var gamepadSettings: Map<String, String>
        get() = runCatching { json.decodeFromString<Map<String, String>>(prefs.getString("gamepad_settings", "{}")!!) }.getOrDefault(emptyMap())
        set(value) = prefs.edit { putString("gamepad_settings", json.encodeToString(value)) }

    var bigSeekJumpSeconds: Int
        get() = prefs.getInt(KEY_BIG_SEEK_JUMP_SECONDS, 60).coerceIn(10, 300)
        set(value) = prefs.edit { putInt(KEY_BIG_SEEK_JUMP_SECONDS, value.coerceIn(10, 300)) }

    /** Zero keeps manual Pause/Play at the exact paused position. */
    var pauseRewindSeconds: Int
        get() = prefs.getInt(KEY_PAUSE_REWIND_SECONDS, 0).takeIf { it in PAUSE_REWIND_SECONDS } ?: 0
        set(value) = prefs.edit { putInt(KEY_PAUSE_REWIND_SECONDS, value.takeIf { it in PAUSE_REWIND_SECONDS } ?: 0) }

    var pauseRewindMinPauseSeconds: Int
        get() = prefs.getInt(KEY_PAUSE_REWIND_MIN_PAUSE_SECONDS, 10).takeIf { it in PAUSE_REWIND_MIN_PAUSE_SECONDS } ?: 10
        set(value) = prefs.edit { putInt(KEY_PAUSE_REWIND_MIN_PAUSE_SECONDS, value.takeIf { it in PAUSE_REWIND_MIN_PAUSE_SECONDS } ?: 10) }

    /** Applied only when a saved video progress point starts a new playback. */
    var resumeRewindSeconds: Int
        get() = prefs.getInt(KEY_RESUME_REWIND_SECONDS, 0).takeIf { it in RESUME_REWIND_SECONDS } ?: 0
        set(value) = prefs.edit { putInt(KEY_RESUME_REWIND_SECONDS, value.takeIf { it in RESUME_REWIND_SECONDS } ?: 0) }

    /** Kodi-style percentage at which video playback is considered watched. */
    var watchedThresholdPercent: Int
        get() = prefs.getInt(KEY_WATCHED_THRESHOLD_PERCENT, 90).takeIf { it in WATCHED_THRESHOLD_PERCENT } ?: 90
        set(value) = prefs.edit { putInt(KEY_WATCHED_THRESHOLD_PERCENT, value.takeIf { it in WATCHED_THRESHOLD_PERCENT } ?: 90) }

    /** Do not retain a resume point inside the final N percent of a video. Zero disables this rule. */
    var resumeIgnoreEndPercent: Int
        get() = prefs.getInt(KEY_RESUME_IGNORE_END_PERCENT, 8).takeIf { it in RESUME_IGNORE_END_PERCENT } ?: 8
        set(value) = prefs.edit { putInt(KEY_RESUME_IGNORE_END_PERCENT, value.takeIf { it in RESUME_IGNORE_END_PERCENT } ?: 8) }

    var screensaverEnabled: Boolean
        get() = prefs.getBoolean(KEY_SCREENSAVER_ENABLED, true)
        set(value) = prefs.edit { putBoolean(KEY_SCREENSAVER_ENABLED, value) }

    var screensaverTimeoutMinutes: Int
        get() = prefs.getInt(KEY_SCREENSAVER_TIMEOUT_MINUTES, 10).coerceIn(1, 120)
        set(value) = prefs.edit { putInt(KEY_SCREENSAVER_TIMEOUT_MINUTES, value.coerceIn(1, 120)) }

    var screensaverModeKey: String
        get() = prefs.getString(KEY_SCREENSAVER_MODE, "ambient") ?: "ambient"
        set(value) = prefs.edit { putString(KEY_SCREENSAVER_MODE, value) }

    var screensaverShowClock: Boolean
        get() = prefs.getBoolean(KEY_SCREENSAVER_SHOW_CLOCK, true)
        set(value) = prefs.edit { putBoolean(KEY_SCREENSAVER_SHOW_CLOCK, value) }

    var screensaverShowDate: Boolean
        get() = prefs.getBoolean(KEY_SCREENSAVER_SHOW_DATE, true)
        set(value) = prefs.edit { putBoolean(KEY_SCREENSAVER_SHOW_DATE, value) }

    /** Before [clockSettings] existed only the screensaver had a clock; its 24-hour choice seeds the new format. */
    var clockSettings: ClockSettings
        get() = prefs.getString(KEY_CLOCK_SETTINGS, null)
            ?.let { raw -> runCatching { clockJson.decodeFromString(ClockSettings.serializer(), raw).normalized() }.getOrNull() }
            ?: ClockSettings(format = if (screensaverUse24HourClock) ClockSettings.FORMAT_24 else ClockSettings.FORMAT_12)
        set(value) = prefs.edit { putString(KEY_CLOCK_SETTINGS, clockJson.encodeToString(ClockSettings.serializer(), value.normalized())) }

    /** Songs follow each other without a gap (Media3, direct play). */
    var gaplessMusicEnabled: Boolean
        get() = prefs.getBoolean(KEY_GAPLESS_MUSIC, true)
        set(value) = prefs.edit { putBoolean(KEY_GAPLESS_MUSIC, value) }

    /** Network buffer level for Media3, MPV and VLC (SmartTube's Media3 player has its own). */
    var networkBufferKey: String
        get() = com.ambient.tv.ui.player.normalizeNetworkBufferKey(prefs.getString(KEY_NETWORK_BUFFER, null))
        set(value) = prefs.edit { putString(KEY_NETWORK_BUFFER, com.ambient.tv.ui.player.normalizeNetworkBufferKey(value)) }

    /** Remote Back in a player (OSD hidden) minimizes and keeps playing instead of stopping. */
    var playerBackMinimizes: Boolean
        get() = prefs.getBoolean(KEY_PLAYER_BACK_MINIMIZES, false)
        set(value) = prefs.edit { putBoolean(KEY_PLAYER_BACK_MINIMIZES, value) }

    var handheldVideoZoomGestures: Boolean
        get() = prefs.getBoolean("handheld_video_zoom_gestures", true)
        set(value) = prefs.edit { putBoolean("handheld_video_zoom_gestures", value) }

    var handheldVideoZoomSnap: Boolean
        get() = prefs.getBoolean("handheld_video_zoom_snap", true)
        set(value) = prefs.edit { putBoolean("handheld_video_zoom_snap", value) }

    var handheldVideoAutoFill: Boolean
        get() = prefs.getBoolean("handheld_video_auto_fill", false)
        set(value) = prefs.edit { putBoolean("handheld_video_auto_fill", value) }

    var handheldVideoKeepZoom: Boolean
        get() = prefs.getBoolean("handheld_video_keep_zoom", false)
        set(value) = prefs.edit { putBoolean("handheld_video_keep_zoom", value) }

    /** Live TV teletext subtitles: "off", "auto" or a decimal page such as "150". */
    var teletextSubtitleChoice: String
        get() = prefs.getString(KEY_TELETEXT_SUBTITLES, null)?.takeIf { it == "off" || it == "auto" || it.toIntOrNull() in 100..899 } ?: "off"
        set(value) = prefs.edit { putString(KEY_TELETEXT_SUBTITLES, value) }

    /** The HbbTV privacy notice was accepted (applications load content and tracking from the broadcaster). */
    var hbbtvConsent: Boolean
        get() = prefs.getBoolean(KEY_HBBTV_CONSENT, false)
        set(value) = prefs.edit { putBoolean(KEY_HBBTV_CONSENT, value) }

    /** Lyrics over the music player's visualizer. */
    var lyricsVisible: Boolean
        get() = prefs.getBoolean(KEY_LYRICS_VISIBLE, true)
        set(value) = prefs.edit { putBoolean(KEY_LYRICS_VISIBLE, value) }

    /** Lyrics the server lacks are looked up on lrclib.net (sends artist, title, album, length). */
    var lyricsOnlineEnabled: Boolean
        get() = prefs.getBoolean(KEY_LYRICS_ONLINE, false)
        set(value) = prefs.edit { putBoolean(KEY_LYRICS_ONLINE, value) }

    /** Night mode by the clock for every player. */
    var nightSchedule: NightSchedule
        get() = prefs.getString(KEY_NIGHT_SCHEDULE, null)
            ?.let { raw -> runCatching { clockJson.decodeFromString(NightSchedule.serializer(), raw).normalized() }.getOrNull() }
            ?: NightSchedule()
        set(value) = prefs.edit { putString(KEY_NIGHT_SCHEDULE, clockJson.encodeToString(NightSchedule.serializer(), value.normalized())) }

    /** Bookmarks per title (JSON, [com.ambient.tv.ui.player.PlaybackBookmarks]). */
    var playbackBookmarksJson: String?
        get() = prefs.getString(KEY_PLAYBACK_BOOKMARKS, null)
        set(value) = prefs.edit { if (value == null) remove(KEY_PLAYBACK_BOOKMARKS) else putString(KEY_PLAYBACK_BOOKMARKS, value) }

    /** Look of text subtitles in every player; read when a player starts. */
    var subtitleAppearance: SubtitleAppearance
        get() = prefs.getString(KEY_SUBTITLE_APPEARANCE, null)
            ?.let { raw -> runCatching { clockJson.decodeFromString(SubtitleAppearance.serializer(), raw).normalized() }.getOrNull() }
            ?: SubtitleAppearance()
        set(value) = prefs.edit { putString(KEY_SUBTITLE_APPEARANCE, clockJson.encodeToString(SubtitleAppearance.serializer(), value.normalized())) }

    fun observeClockSettings(): kotlinx.coroutines.flow.Flow<ClockSettings> =
        kotlinx.coroutines.flow.callbackFlow {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == KEY_CLOCK_SETTINGS) trySend(clockSettings)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(clockSettings)
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }

    var screensaverUse24HourClock: Boolean
        get() = prefs.getBoolean(KEY_SCREENSAVER_24H_CLOCK, true)
        set(value) = prefs.edit { putBoolean(KEY_SCREENSAVER_24H_CLOCK, value) }

    var screensaverUseArtwork: Boolean
        get() = prefs.getBoolean(KEY_SCREENSAVER_USE_ARTWORK, true)
        set(value) = prefs.edit { putBoolean(KEY_SCREENSAVER_USE_ARTWORK, value) }

    var screensaverArtworkIntervalSeconds: Int
        get() = prefs.getInt(KEY_SCREENSAVER_ARTWORK_INTERVAL_SECONDS, 30).coerceIn(10, 300)
        set(value) = prefs.edit { putInt(KEY_SCREENSAVER_ARTWORK_INTERVAL_SECONDS, value.coerceIn(10, 300)) }

    /** Visual brightness in percent. OLED intentionally caps effective content brightness separately. */
    var screensaverDimPercent: Int
        get() = prefs.getInt(KEY_SCREENSAVER_DIM_PERCENT, 70).coerceIn(20, 100)
        set(value) = prefs.edit { putInt(KEY_SCREENSAVER_DIM_PERCENT, value.coerceIn(20, 100)) }

    /** Render quality of the GPU screensaver scenes: economy, balanced or high. */
    var screensaverQualityKey: String
        get() = prefs.getString(KEY_SCREENSAVER_QUALITY, "balanced") ?: "balanced"
        set(value) = prefs.edit { putString(KEY_SCREENSAVER_QUALITY, value) }

    var tvheadendEnabled: Boolean
        get() = prefs.getBoolean(KEY_TVH_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_TVH_ENABLED, value) }

    var tvheadendHost: String
        get() = prefs.getString(KEY_TVH_HOST, "") ?: ""
        set(value) {
            if (value.trim() != tvheadendHost) tvheadendLoginVerified = false
            prefs.edit { putString(KEY_TVH_HOST, value.trim()) }
        }

    var tvheadendPort: Int
        get() = prefs.getInt(KEY_TVH_PORT, DEFAULT_TVH_PORT)
        set(value) {
            if (value.coerceIn(1, 65535) != tvheadendPort) tvheadendLoginVerified = false
            prefs.edit { putInt(KEY_TVH_PORT, value.coerceIn(1, 65535)) }
        }

    /** HTSP is a separate TCP protocol: reverse-proxied HTTP ports need not be adjacent to it. */
    var tvheadendHtspPort: Int
        get() = prefs.getInt(KEY_TVH_HTSP_PORT, 9982).coerceIn(1, 65535)
        set(value) = prefs.edit { putInt(KEY_TVH_HTSP_PORT, value.coerceIn(1, 65535)) }

    /** Prefer HTTPS for TVHeadend (reverse proxy / TLS). Default stays HTTP; host URLs with https:// still win. */
    var tvheadendUseHttps: Boolean
        get() = prefs.getBoolean(KEY_TVH_HTTPS, false)
        set(value) {
            if (value != tvheadendUseHttps) tvheadendLoginVerified = false
            prefs.edit { putBoolean(KEY_TVH_HTTPS, value) }
        }

    var tvheadendUsername: String
        get() = prefs.getString(KEY_TVH_USERNAME, "") ?: ""
        set(value) {
            if (value.trim() != tvheadendUsername) tvheadendLoginVerified = false
            prefs.edit { putString(KEY_TVH_USERNAME, value.trim()) }
        }

    val tvheadendHistoryScope: String
        get() = RecentTvChannels.scope(tvheadendHost, tvheadendPort, tvheadendUsername)

    private fun recentTvHistories(): List<RecentTvChannels> = runCatching {
        json.decodeFromString<List<RecentTvChannels>>(prefs.getString("recent_tv_channels", "[]") ?: "[]")
    }.getOrDefault(emptyList())

    val recentTvChannelIds: List<String>
        get() = recentTvHistories().firstOrNull { it.scope == tvheadendHistoryScope }
            ?.channelIds.orEmpty().filter(String::isNotBlank).distinct().take(RecentTvChannels.LIMIT)

    @Synchronized
    fun recordWatchedTvChannel(scope: String, channelId: String) {
        if (channelId.isBlank() || scope.isBlank()) return
        val configured = when (scope.substringBefore(':')) {
            "plex" -> plexEnabled && serverProfiles.any { scope == "plex:${it.id}" }
            "jellyfin" -> jellyfinEnabled && jellyfinServerProfiles.any { it.authenticated && scope == "jellyfin:${it.id}:${it.userId}" }
            "emby" -> embyEnabled && embyServerProfiles.any { it.authenticated && scope == "emby:${it.id}:${it.userId}" }
            else -> hasTvheadendEndpoint && tvheadendLoginVerified && scope == tvheadendHistoryScope
        }
        if (!configured) return
        val histories = recentTvHistories()
        val updated = (histories.firstOrNull { it.scope == scope } ?: RecentTvChannels(scope)).watched(channelId)
        prefs.edit { putString("recent_tv_channels", json.encodeToString(
            (listOf(updated) + histories.filterNot { it.scope == scope }).take(32))) }
    }

    fun recentTvChannelIds(sourceId: String): List<String> = recentTvHistories().firstOrNull { it.scope == sourceId }
        ?.channelIds.orEmpty().filter(String::isNotBlank).distinct().take(RecentTvChannels.LIMIT)

    fun clearRecentTvChannels() = prefs.edit { remove("recent_tv_channels") }

    var tvheadendStreamProfile: String
        get() = prefs.getString(KEY_TVH_STREAM_PROFILE, "") ?: ""
        set(value) = prefs.edit { putString(KEY_TVH_STREAM_PROFILE, value.trim()) }

    var tvheadendMacAddress: String?
        get() = prefs.getString(KEY_TVH_MAC, null)
        set(value) = prefs.edit { putString(KEY_TVH_MAC, value?.trim()?.takeIf { it.isNotBlank() }) }

    var tvheadendAutoWakeEnabled: Boolean
        get() = prefs.getBoolean(KEY_TVH_AUTO_WAKE, true)
        set(value) = prefs.edit { putBoolean(KEY_TVH_AUTO_WAKE, value) }

    var tvheadendShowOnHome: Boolean
        get() = prefs.getBoolean(KEY_TVH_SHOW_ON_HOME, true)
        set(value) = prefs.edit { putBoolean(KEY_TVH_SHOW_ON_HOME, value) }

    var tvheadendDeinterlaceModeKey: String
        get() = prefs.getString(KEY_TVH_DEINTERLACE_MODE, "off") ?: "off"
        set(value) = prefs.edit { putString(KEY_TVH_DEINTERLACE_MODE, value) }

    var tvheadendDeinterlaceFilterKey: String
        get() = prefs.getString(KEY_TVH_DEINTERLACE_FILTER, "auto") ?: "auto"
        set(value) = prefs.edit { putString(KEY_TVH_DEINTERLACE_FILTER, value) }

    var tvheadendMpvDeinterlaceFilterKey: String
        get() = prefs.getString("tvh_mpv_deinterlace_filter", null)
            ?.let { DeinterlaceCatalog.normalize("mpv", it) }
            ?: DeinterlaceCatalog.migrateMpv(tvheadendDeinterlaceFilterKey)
        set(value) = prefs.edit { putString("tvh_mpv_deinterlace_filter", DeinterlaceCatalog.normalize("mpv", value)) }

    /** Address entered; enough to try a connection (settings test, verification). */
    val hasTvheadendEndpoint: Boolean
        get() = tvheadendEnabled && tvheadendHost.isNotBlank()

    /**
     * Usable in Home, search and Live TV unless TVHeadend proved the login wrong. A login that is
     * merely unconfirmed (new address, server asleep, one stray 401) stays visible.
     */
    val isTvheadendConfigured: Boolean
        get() = hasTvheadendEndpoint && tvheadendLoginState != TvheadendLoginState.REJECTED

    /** Address set but the login was rejected: the menu keeps TVHeadend with "check sign-in". */
    val tvheadendLoginRejected: Boolean
        get() = hasTvheadendEndpoint && tvheadendLoginState == TvheadendLoginState.REJECTED

    /**
     * TVHeadend login: unknown (address/login changed, not yet confirmed), verified (last call
     * succeeded) or rejected (explicit test or repeated 401s, see TvheadendLoginRejection).
     * Migration: the legacy boolean "true" is verified, "false" becomes unknown; installs that never
     * stored either count as verified, as before.
     */
    var tvheadendLoginState: TvheadendLoginState
        get() = storedTvheadendLoginState(
            prefs.getString(KEY_TVH_LOGIN_STATE, null),
            if (prefs.contains(KEY_TVH_LOGIN_VERIFIED)) prefs.getBoolean(KEY_TVH_LOGIN_VERIFIED, true) else null,
        )
        set(value) {
            val current = tvheadendLoginState
            if (prefs.getString(KEY_TVH_LOGIN_STATE, null) == value.name && !prefs.contains(KEY_TVH_LOGIN_VERIFIED)) return
            prefs.edit {
                putString(KEY_TVH_LOGIN_STATE, value.name)
                remove(KEY_TVH_LOGIN_VERIFIED)
            }
            if (current != value) LoginStateSignal.changed()
        }

    /** Compatibility view: true is verified; false only means "not confirmed" (never rejected). */
    var tvheadendLoginVerified: Boolean
        get() = tvheadendLoginState == TvheadendLoginState.VERIFIED
        set(value) {
            if (value) tvheadendLoginState = TvheadendLoginState.VERIFIED
            else if (tvheadendLoginState != TvheadendLoginState.UNKNOWN) tvheadendLoginState = TvheadendLoginState.UNKNOWN
        }

    val clientIdentifier: String
        get() = prefs.getString(KEY_CLIENT_ID, null) ?: UUID.randomUUID().toString().also {
            prefs.edit { putString(KEY_CLIENT_ID, it) }
        }


    fun sectionPage(sectionKey: String): String? = prefs.getString("section_page_$sectionKey", null)

    fun setSectionPage(sectionKey: String, value: String) {
        prefs.edit { putString("section_page_$sectionKey", value) }
    }

    fun guideOptions(sourceId: String): com.ambient.tv.livetv.GuideOptions = runCatching {
        json.decodeFromString<com.ambient.tv.livetv.GuideOptions>(prefs.getString("guide_options_$sourceId", null) ?: "{}")
    }.getOrDefault(com.ambient.tv.livetv.GuideOptions())

    fun setGuideOptions(sourceId: String, options: com.ambient.tv.livetv.GuideOptions) {
        prefs.edit { putString("guide_options_$sourceId", json.encodeToString(options)) }
    }

    fun sectionFocus(stateKey: String): String? = focusValue("section_focus_$stateKey")

    fun setSectionFocus(stateKey: String, value: String) {
        queueFocusWrite(mapOf("section_focus_$stateKey" to value))
    }

    /** Item and recommendation row are one restore target within the current browse session. */
    fun setSectionFocusSnapshot(stateKey: String, value: String, rowId: String?) {
        queueFocusWrite(mapOf("section_focus_$stateKey" to value, "section_focus_row_$stateKey" to rowId))
    }

    fun sectionFocusRow(stateKey: String): String? = focusValue("section_focus_row_$stateKey")

    fun setSectionFocusRow(stateKey: String, value: String?) {
        queueFocusWrite(mapOf("section_focus_row_$stateKey" to value))
    }

    /*
     * Grid focus is remembered only for the current UI session: within that session every grid
     * returns to its last item. MainActivity clears it when a new UI starts, even if a service
     * kept the process alive. Nothing is written to disk.
     */
    private val sessionFocus = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun focusValue(key: String): String? = sessionFocus[key]

    /**
     * A new UI session starts every grid at its first item. Configuration recreation and a
     * normal return to an existing Activity do not clear its positions.
     */
    fun clearSessionFocus() = sessionFocus.clear()

    private fun queueFocusWrite(values: Map<String, String?>) {
        values.forEach { (key, value) -> if (value == null) sessionFocus.remove(key) else sessionFocus[key] = value }
    }

    fun sectionSort(sectionKey: String): String? = prefs.getString("section_sort_$sectionKey", null)

    fun setSectionSort(sectionKey: String, value: String) {
        prefs.edit { putString("section_sort_$sectionKey", value) }
    }

    fun sectionFilter(sectionKey: String): String? = prefs.getString("section_filter_$sectionKey", null)

    fun setSectionFilter(sectionKey: String, value: String) {
        prefs.edit { putString("section_filter_$sectionKey", value) }
    }

    fun sectionSortOrder(sectionKey: String): String? = prefs.getString("section_sort_order_$sectionKey", null)

    fun setSectionSortOrder(sectionKey: String, value: String) {
        prefs.edit { putString("section_sort_order_$sectionKey", value) }
    }

    fun sectionQualityFilter(sectionKey: String): String? = prefs.getString("section_filter_quality_$sectionKey", null)

    fun setSectionQualityFilter(sectionKey: String, value: String) {
        prefs.edit { putString("section_filter_quality_$sectionKey", value) }
    }

    fun sectionGenreFilter(sectionKey: String): String? = prefs.getString("section_filter_genre_$sectionKey", null)

    fun setSectionGenreFilter(sectionKey: String, value: String?) {
        prefs.edit {
            if (value.isNullOrBlank()) remove("section_filter_genre_$sectionKey")
            else putString("section_filter_genre_$sectionKey", value)
        }
    }

    fun sectionDecadeFilter(sectionKey: String): String? = prefs.getString("section_filter_decade_$sectionKey", null)

    fun setSectionDecadeFilter(sectionKey: String, value: String?) {
        prefs.edit {
            if (value.isNullOrBlank()) remove("section_filter_decade_$sectionKey")
            else putString("section_filter_decade_$sectionKey", value)
        }
    }

    fun sectionContentRatingFilter(sectionKey: String): String? = prefs.getString("section_filter_content_rating_$sectionKey", null)

    fun setSectionContentRatingFilter(sectionKey: String, value: String?) {
        prefs.edit {
            if (value.isNullOrBlank()) remove("section_filter_content_rating_$sectionKey")
            else putString("section_filter_content_rating_$sectionKey", value)
        }
    }

    fun sectionViewMode(sectionKey: String): String? = prefs.getString("section_view_$sectionKey", null)

    fun setSectionViewMode(sectionKey: String, value: String) {
        prefs.edit { putString("section_view_$sectionKey", value) }
    }

    /** Page view of a system overview (Plex, Jellyfin, Emby): poster or landscape (a stored list falls back to poster). */
    fun overviewViewMode(system: String): String =
        prefs.getString("overview_view_$system", null)?.takeIf { it in OVERVIEW_VIEW_MODES }
            ?: HomeRowDefinition.DISPLAY_POSTER

    fun setOverviewViewMode(system: String, value: String) {
        if (value !in OVERVIEW_VIEW_MODES) return
        prefs.edit { putString("overview_view_$system", value) }
    }

    fun recentSearches(): List<String> = prefs.getStringSet(KEY_RECENT_SEARCHES, emptySet())
        .orEmpty()
        .toList()
        .sortedByDescending { prefs.getLong("search_ts_${it.lowercase()}", 0L) }
        .take(8)

    fun rememberSearch(query: String) {
        val normalized = query.trim()
        if (normalized.length < 2) return
        val current = prefs.getStringSet(KEY_RECENT_SEARCHES, emptySet()).orEmpty().toMutableSet()
        current.removeAll { it.equals(normalized, ignoreCase = true) }
        current.add(normalized)
        prefs.edit {
            putStringSet(KEY_RECENT_SEARCHES, current.toList().takeLast(12).toSet())
            putLong("search_ts_${normalized.lowercase()}", System.currentTimeMillis())
        }
    }

    fun clearRecentSearches() {
        prefs.edit {
            remove(KEY_RECENT_SEARCHES)
            prefs.all.keys.filter { it.startsWith("search_ts_") }.forEach(::remove)
        }
    }

    val serverProfiles: List<ServerProfile>
        get() {
            val raw = prefs.getString(KEY_SERVER_PROFILES, null) ?: return migrateLegacyProfile()
            return runCatching {
                decodeCached(KEY_SERVER_PROFILES, raw) {
                    java.util.Collections.unmodifiableList(json.decodeFromString<List<ServerProfile>>(it).map(::normalizeServerProfile))
                }
            }.getOrDefault(emptyList())
        }

    /** Server profiles ("jellyfin:<id>", "emby:<id>") whose session the server last rejected (401). */
    val loginRejected: Set<String>
        get() = prefs.getStringSet(KEY_LOGIN_REJECTED, null)?.toSet().orEmpty()

    fun setLoginRejected(profileKey: String, rejected: Boolean) {
        val current = loginRejected
        if ((profileKey in current) == rejected) return
        prefs.edit { putStringSet(KEY_LOGIN_REJECTED, if (rejected) current + profileKey else current - profileKey) }
        LoginStateSignal.changed()
    }

    /** Logins (provider:profile:user) whose last rights check found them allowed to edit metadata. */
    fun isMetadataEditor(loginKey: String): Boolean =
        prefs.getStringSet(KEY_METADATA_EDITORS, null)?.contains(loginKey) == true

    /** Stores a rights check; true when it changed the stored answer. */
    fun setMetadataEditor(loginKey: String, allowed: Boolean): Boolean {
        val current = prefs.getStringSet(KEY_METADATA_EDITORS, null)?.toSet().orEmpty()
        if ((loginKey in current) == allowed) return false
        prefs.edit { putStringSet(KEY_METADATA_EDITORS, if (allowed) current + loginKey else current - loginKey) }
        return true
    }

    /** Address entered; enough to try a connection (settings test, verification). */
    val hasPlexEndpoint: Boolean
        get() = plexEnabled && host.isNotBlank()

    /** Shown in menus, Home and search only once the server accepted the address and token. */
    val isConfigured: Boolean
        get() = hasPlexEndpoint && plexLoginVerified

    /** Same model as [tvheadendLoginVerified], for the Plex server and its token. */
    var plexLoginVerified: Boolean
        get() = prefs.getBoolean(KEY_PLEX_LOGIN_VERIFIED, true)
        set(value) {
            val current = prefs.getBoolean(KEY_PLEX_LOGIN_VERIFIED, true)
            if (prefs.contains(KEY_PLEX_LOGIN_VERIFIED) && current == value) return
            prefs.edit { putBoolean(KEY_PLEX_LOGIN_VERIFIED, value) }
            // Recording the legacy default is not a change anyone needs to react to.
            if (current != value) LoginStateSignal.changed()
        }

    val jellyfinServerProfiles: List<JellyfinServerProfile>
        get() {
            val raw = prefs.getString(KEY_JELLYFIN_SERVER_PROFILES, null) ?: return emptyList()
            return runCatching {
                decodeCached(KEY_JELLYFIN_SERVER_PROFILES, raw) {
                    java.util.Collections.unmodifiableList(json.decodeFromString<List<JellyfinServerProfile>>(it).map(::normalizeJellyfinServerProfile))
                }
            }.getOrDefault(emptyList())
        }

    fun upsertJellyfinServerProfile(profile: JellyfinServerProfile, makeActive: Boolean = true) {
        val normalized = normalizeJellyfinServerProfile(profile)
        val profiles = jellyfinServerProfiles.toMutableList()
        val index = profiles.indexOfFirst { it.id == normalized.id }
        if (index >= 0) profiles[index] = normalized else profiles += normalized
        prefs.edit { putString(KEY_JELLYFIN_SERVER_PROFILES, json.encodeToString(profiles)) }
        if (makeActive) activateJellyfinServer(normalized.id)
    }

    fun activateJellyfinServer(profileId: String): Boolean {
        val profile = jellyfinServerProfiles.firstOrNull { it.id == profileId } ?: return false
        activeJellyfinServerId = profile.id
        jellyfinHost = profile.host
        jellyfinPort = profile.port
        jellyfinUseHttps = profile.useHttps
        jellyfinBasePath = profile.basePath
        jellyfinUserId = profile.userId
        jellyfinUsername = profile.username
        jellyfinMacAddress = profile.macAddress
        jellyfinAutoWakeEnabled = profile.autoWakeEnabled
        return true
    }

    fun activeJellyfinServerProfile(): JellyfinServerProfile? {
        fun JellyfinServerProfile.matchesCurrentEndpoint() =
            host.equals(jellyfinHost, ignoreCase = true) &&
                port == jellyfinPort &&
                useHttps == jellyfinUseHttps &&
                basePath == jellyfinBasePath
        val profiles = jellyfinServerProfiles
        return profiles.firstOrNull { it.id == activeJellyfinServerId && it.matchesCurrentEndpoint() }
            ?: profiles.firstOrNull { it.matchesCurrentEndpoint() }
    }

    fun removeJellyfinServerProfile(profileId: String): JellyfinServerProfile? {
        val profiles = jellyfinServerProfiles
        val removed = profiles.firstOrNull { it.id == profileId } ?: return null
        val remaining = profiles.filterNot { it.id == profileId }
        prefs.edit { putString(KEY_JELLYFIN_SERVER_PROFILES, json.encodeToString(remaining)) }
        if (activeJellyfinServerId == profileId) {
            val replacement = remaining.firstOrNull()
            if (replacement != null) activateJellyfinServer(replacement.id) else {
                activeJellyfinServerId = null
                jellyfinHost = ""
                jellyfinUserId = null
                jellyfinUsername = null
                jellyfinMacAddress = null
            }
        }
        return removed
    }

    fun replaceJellyfinServerProfiles(profiles: List<JellyfinServerProfile>, activeId: String?) {
        val normalized = profiles.map(::normalizeJellyfinServerProfile)
        prefs.edit { putString(KEY_JELLYFIN_SERVER_PROFILES, json.encodeToString(normalized)) }
        val active = normalized.firstOrNull { it.id == activeId } ?: normalized.firstOrNull()
        if (active != null) activateJellyfinServer(active.id) else {
            activeJellyfinServerId = null
            jellyfinHost = ""
            jellyfinUserId = null
            jellyfinUsername = null
            jellyfinMacAddress = null
        }
    }

    fun updateActiveJellyfinServerMac(mac: String) {
        jellyfinMacAddress = mac
        val active = activeJellyfinServerProfile() ?: return
        upsertJellyfinServerProfile(active.copy(macAddress = mac), makeActive = true)
    }

    private fun normalizeJellyfinServerProfile(profile: JellyfinServerProfile) = profile.copy(
        host = NetworkEndpoint.normalizeHost(profile.host),
        port = NetworkEndpoint.validPortOrDefault(profile.port, DEFAULT_JELLYFIN_PORT),
        basePath = normalizeBasePath(profile.basePath),
        // Profiles written before authentication state was explicit could only have a user id
        // after a successful login. Keep those existing installations authenticated.
        authenticated = profile.authenticated || !profile.userId.isNullOrBlank(),
    )

    val embyServerProfiles: List<EmbyServerProfile>
        get() {
            val raw = prefs.getString(KEY_EMBY_SERVER_PROFILES, null) ?: return emptyList()
            return runCatching {
                decodeCached(KEY_EMBY_SERVER_PROFILES, raw) {
                    java.util.Collections.unmodifiableList(json.decodeFromString<List<EmbyServerProfile>>(it).map(::normalizeEmbyServerProfile))
                }
            }.getOrDefault(emptyList())
        }

    fun upsertEmbyServerProfile(profile: EmbyServerProfile, makeActive: Boolean = true) {
        val normalized = normalizeEmbyServerProfile(profile)
        val profiles = embyServerProfiles.toMutableList()
        val index = profiles.indexOfFirst { it.id == normalized.id }
        if (index >= 0) profiles[index] = normalized else profiles += normalized
        prefs.edit { putString(KEY_EMBY_SERVER_PROFILES, json.encodeToString(profiles)) }
        if (makeActive) activateEmbyServer(normalized.id)
    }

    fun activateEmbyServer(profileId: String): Boolean {
        val profile = embyServerProfiles.firstOrNull { it.id == profileId } ?: return false
        activeEmbyServerId = profile.id
        embyHost = profile.host
        embyPort = profile.port
        embyUseHttps = profile.useHttps
        embyBasePath = profile.basePath
        embyUserId = profile.userId
        embyUsername = profile.username
        embyMacAddress = profile.macAddress
        embyAutoWakeEnabled = profile.autoWakeEnabled
        return true
    }

    fun activeEmbyServerProfile(): EmbyServerProfile? {
        fun EmbyServerProfile.matchesCurrentEndpoint() =
            host.equals(embyHost, ignoreCase = true) &&
                port == embyPort &&
                useHttps == embyUseHttps &&
                basePath == embyBasePath
        val profiles = embyServerProfiles
        return profiles.firstOrNull { it.id == activeEmbyServerId && it.matchesCurrentEndpoint() }
            ?: profiles.firstOrNull { it.matchesCurrentEndpoint() }
    }

    fun removeEmbyServerProfile(profileId: String): EmbyServerProfile? {
        val profiles = embyServerProfiles
        val removed = profiles.firstOrNull { it.id == profileId } ?: return null
        val remaining = profiles.filterNot { it.id == profileId }
        prefs.edit { putString(KEY_EMBY_SERVER_PROFILES, json.encodeToString(remaining)) }
        if (activeEmbyServerId == profileId) {
            val replacement = remaining.firstOrNull()
            if (replacement != null) activateEmbyServer(replacement.id) else {
                activeEmbyServerId = null
                embyHost = ""
                embyUserId = null
                embyUsername = null
                embyMacAddress = null
            }
        }
        return removed
    }

    fun replaceEmbyServerProfiles(profiles: List<EmbyServerProfile>, activeId: String?) {
        val normalized = profiles.map(::normalizeEmbyServerProfile)
        prefs.edit { putString(KEY_EMBY_SERVER_PROFILES, json.encodeToString(normalized)) }
        val active = normalized.firstOrNull { it.id == activeId } ?: normalized.firstOrNull()
        if (active != null) activateEmbyServer(active.id) else {
            activeEmbyServerId = null
            embyHost = ""
            embyUserId = null
            embyUsername = null
            embyMacAddress = null
        }
    }

    fun updateActiveEmbyServerMac(mac: String) {
        embyMacAddress = mac
        val active = activeEmbyServerProfile() ?: return
        upsertEmbyServerProfile(active.copy(macAddress = mac), makeActive = true)
    }

    private fun normalizeEmbyServerProfile(profile: EmbyServerProfile) = profile.copy(
        host = NetworkEndpoint.normalizeHost(profile.host),
        port = NetworkEndpoint.validPortOrDefault(profile.port, DEFAULT_EMBY_PORT),
        basePath = normalizeBasePath(profile.basePath),
        authenticated = profile.authenticated || !profile.userId.isNullOrBlank(),
    )

    private fun normalizeBasePath(value: String): String =
        runCatching { com.ambient.tv.network.BasePathNormalizer.normalize(value) }.getOrDefault("")

    fun upsertServerProfile(profile: ServerProfile, makeActive: Boolean = true) {
        val normalized = normalizeServerProfile(profile)
        val profiles = serverProfiles.toMutableList()
        val existingIndex = profiles.indexOfFirst { it.id == normalized.id }
        if (existingIndex >= 0) profiles[existingIndex] = normalized else profiles.add(normalized)
        prefs.edit { putString(KEY_SERVER_PROFILES, json.encodeToString(profiles)) }
        if (makeActive) activateServer(normalized.id)
    }

    fun activateServer(serverId: String): Boolean {
        val profile = serverProfiles.firstOrNull { it.id == serverId } ?: return false
        activeServerId = profile.id
        host = profile.host
        port = profile.port
        plexUseHttps = profile.useHttps
        macAddress = profile.macAddress
        autoWakeEnabled = profile.autoWakeEnabled
        return true
    }

    fun activeServerProfile(): ServerProfile? {
        val profiles = serverProfiles
        return profiles.firstOrNull { it.id == activeServerId }
            ?: profiles.firstOrNull { it.host.equals(host, ignoreCase = true) && it.port == port }
    }

    fun removeServerProfile(serverId: String): ServerProfile? {
        val profiles = serverProfiles
        val removed = profiles.firstOrNull { it.id == serverId } ?: return null
        val remaining = profiles.filterNot { it.id == serverId }
        prefs.edit { putString(KEY_SERVER_PROFILES, json.encodeToString(remaining)) }
        if (activeServerId == serverId) {
            val replacement = remaining.firstOrNull()
            if (replacement != null) {
                activateServer(replacement.id)
            } else {
                activeServerId = null
                host = ""
                port = DEFAULT_PORT
                plexUseHttps = false
                macAddress = null
            }
        }
        return removed
    }


    fun replaceServerProfiles(profiles: List<ServerProfile>, activeId: String?) {
        val normalizedProfiles = profiles.map(::normalizeServerProfile)
        prefs.edit { putString(KEY_SERVER_PROFILES, json.encodeToString(normalizedProfiles)) }
        val active = normalizedProfiles.firstOrNull { it.id == activeId } ?: normalizedProfiles.firstOrNull()
        if (active != null) {
            activeServerId = active.id
            host = active.host
            port = active.port
            plexUseHttps = active.useHttps
            macAddress = active.macAddress
            autoWakeEnabled = active.autoWakeEnabled
        } else {
            activeServerId = null
            host = ""
            port = DEFAULT_PORT
            plexUseHttps = false
            macAddress = null
        }
    }

    private fun normalizeServerProfile(profile: ServerProfile): ServerProfile = profile.copy(
        host = NetworkEndpoint.normalizeHost(profile.host),
        port = NetworkEndpoint.validPortOrDefault(profile.port, DEFAULT_PORT),
    )

    fun portableLibraryPreferences(): Map<String, String> = prefs.all
        .filterKeys { isPortableLibraryPreference(it, includeGuideOptions = true, includeDensityOptions = true) }
        .mapNotNull { (key, value) ->
            when {
                isPortableDensityPreference(key) && value is Int -> key to value.toString()
                !isPortableDensityPreference(key) && value is String -> key to value
                else -> null
            }
        }
        .toMap()

    /** Backups before schema 80 did not include guide options and must leave them untouched. */
    fun restorePortableLibraryPreferences(
        values: Map<String, String>,
        includeGuideOptions: Boolean = false,
        includeDensityOptions: Boolean = false,
    ) {
        prefs.edit {
            prefs.all.keys
                .filter { isPortableLibraryPreference(it, includeGuideOptions, includeDensityOptions) || it.startsWith("section_focus_") }
                .forEach(::remove)
            withPosterSectionViews(values).forEach { (key, value) ->
                if (isPortableLibraryPreference(key, includeGuideOptions, includeDensityOptions)) {
                    if (isPortableDensityPreference(key)) {
                        value.toIntOrNull()?.let { density ->
                            val range = if (key.startsWith("layout_grid_columns_")) 4..12 else 4..10
                            putInt(key, density.coerceIn(range))
                        }
                    } else {
                        putString(key, value)
                    }
                }
            }
        }
    }

    private fun isPortableDensityPreference(key: String): Boolean =
        key.startsWith("layout_grid_columns_") || key.startsWith("layout_list_rows_")

    private fun isPortableLibraryPreference(
        key: String, includeGuideOptions: Boolean, includeDensityOptions: Boolean = false,
    ): Boolean =
        key.startsWith("section_sort_") || key.startsWith("section_filter_") ||
            key.startsWith("section_view_") || key.startsWith("section_page_") ||
            key.startsWith("overview_view_") ||
            (includeDensityOptions && isPortableDensityPreference(key)) ||
            (includeGuideOptions && key.startsWith("guide_options_"))

    /** Only legacy library layouts turn landscape/rows into posters. SmartTube and
     * Monogram use a native landscape/ROWS mode and must keep it across backup import. */
    private fun withPosterSectionViews(values: Map<String, String>): Map<String, String> = values.mapValues { (key, value) ->
        val preservesLandscapeRows = key.startsWith("section_view_youtube:") ||
            key.startsWith("section_view_monogram.") ||
            key.startsWith("section_view_telegram.")
        if (key.startsWith("section_view_") && !preservesLandscapeRows &&
            value in setOf("LANDSCAPE", "ROWS")) "POSTER" else value
    }

    fun updateActiveServerMac(mac: String) {
        macAddress = mac
        val active = activeServerProfile() ?: return
        upsertServerProfile(active.copy(macAddress = mac), makeActive = true)
    }

    private fun migrateLegacyProfile(): List<ServerProfile> {
        if (host.isBlank()) return emptyList()
        val profile = ServerProfile(
            id = activeServerId ?: UUID.randomUUID().toString(),
            name = host,
            host = host,
            port = port,
            useHttps = plexUseHttps,
            macAddress = macAddress,
            autoWakeEnabled = autoWakeEnabled,
        )
        activeServerId = profile.id
        prefs.edit { putString(KEY_SERVER_PROFILES, json.encodeToString(listOf(profile))) }
        return listOf(profile)
    }

    companion object {
        val WAKE_ON_OPEN_SYSTEMS = setOf("plex", "jellyfin", "emby", "tvheadend")
        const val DEFAULT_PORT = 32400
        const val KEY_PLEX_ENABLED = "plex_enabled"
        const val KEY_JELLYFIN_ENABLED = "jellyfin_enabled"
        const val KEY_JELLYFIN_HOST = "jellyfin_host"
        const val KEY_JELLYFIN_PORT = "jellyfin_port"
        const val KEY_JELLYFIN_HTTPS = "jellyfin_https"
        const val KEY_JELLYFIN_BASE_PATH = "jellyfin_base_path"
        const val KEY_WG_ENABLED = "wireguard_enabled"
        const val KEY_WG_PROFILE = "wireguard_profile"
        const val KEY_WG_PLEX = "wireguard_plex_enabled"
        const val KEY_WG_JELLYFIN = "wireguard_jellyfin_enabled"
        const val KEY_WG_TVHEADEND = "wireguard_tvheadend_enabled"
        const val KEY_JELLYFIN_MAC = "jellyfin_mac"
        const val KEY_JELLYFIN_AUTO_WAKE = "jellyfin_auto_wake_enabled"
        const val KEY_ACTIVE_JELLYFIN_SERVER_ID = "active_jellyfin_server_id"
        const val KEY_JELLYFIN_SERVER_PROFILES = "jellyfin_server_profiles_v1"
        const val KEY_JELLYFIN_USER_ID = "jellyfin_user_id"
        const val KEY_JELLYFIN_USERNAME = "jellyfin_username"
        const val KEY_JELLYFIN_HIDDEN_SECTION_KEYS = "jellyfin_hidden_section_keys"
        const val DEFAULT_JELLYFIN_PORT = 8096
        const val KEY_EMBY_ENABLED = "emby_enabled"
        const val KEY_EMBY_HOST = "emby_host"
        const val KEY_EMBY_PORT = "emby_port"
        const val KEY_EMBY_HTTPS = "emby_https"
        const val KEY_EMBY_BASE_PATH = "emby_base_path"
        const val KEY_WG_EMBY = "wireguard_emby_enabled"
        const val KEY_EMBY_MAC = "emby_mac"
        const val KEY_EMBY_AUTO_WAKE = "emby_auto_wake_enabled"
        const val KEY_ACTIVE_EMBY_SERVER_ID = "active_emby_server_id"
        const val KEY_EMBY_SERVER_PROFILES = "emby_server_profiles_v1"
        const val KEY_EMBY_USER_ID = "emby_user_id"
        const val KEY_EMBY_USERNAME = "emby_username"
        const val KEY_EMBY_HIDDEN_SECTION_KEYS = "emby_hidden_section_keys"
        const val DEFAULT_EMBY_PORT = 8096
        const val KEY_YOUTUBE_ENABLED = "youtube_enabled"
        const val KEY_SPOTIFY_ENABLED = "spotify_enabled"
        const val KEY_SPOTIFY_CLIENT_ID = "spotify_client_id"
        const val KEY_SPOTIFY_DEVICE_NAME = "spotify_device_name"
        const val KEY_SPOTIFY_DEVICE_ID = "spotify_device_id"
        const val KEY_SPOTIFY_BITRATE = "spotify_bitrate_kbps"
        const val KEY_SPOTIFY_VISUALIZER = "spotify_visualizer_mode"
        const val KEY_SPOTIFY_SUBMENU_KEYS = "spotify_submenu_keys"
        val SPOTIFY_SUBMENU_KEYS = setOf("home", "liked", "playlists", "albums", "artists", "now_playing")
        val DEFAULT_SPOTIFY_SUBMENU_KEYS = listOf("home", "liked", "playlists", "albums", "artists", "now_playing")
        const val KEY_TVH_SUBMENU_KEYS = "tvh_submenu_keys"
        const val KEY_TVH_HBBTV_MENU_MIGRATED = "tvh_hbbtv_menu_migrated"
        val TVH_SUBMENU_KEYS = setOf("live", "guide", "recordings", "timers", "hbbtv")
        val DEFAULT_TVH_SUBMENU_KEYS = listOf("live", "guide", "recordings", "timers", "hbbtv")
        const val KEY_PLEX_HIDDEN_SECTION_KEYS = "plex_hidden_section_keys"
        const val KEY_SIDEBAR_SETTINGS_SHORTCUT_HIDDEN = "sidebar_settings_shortcut_hidden"
        const val KEY_HOME_ROWS = "home_rows_v1"
        const val KEY_SYSTEM_HOME_HIDDEN_ROWS = "system_home_hidden_rows"
        // Plex's own rows repeat much of what the other rows show, and a library has many of them.
        val DEFAULT_SYSTEM_HOME_HIDDEN_ROWS = setOf("${HomeRowDefinition.SYSTEM_PLEX}.${HomeRowDefinition.CONTENT_HUBS}")
        const val KEY_SECTION_VIEWS_DEFAULT_POSTER = "section_views_default_poster"
        const val KEY_SYSTEM_NAMES_LABEL_CLEANUP = "system_names_label_cleanup_v1"
        const val KEY_HOME_ROWS_DEFAULT_POSTER = "home_rows_default_poster_v2"
        val ALL_CONTINUE_DEFAULT_SYSTEMS = setOf(
            HomeRowDefinition.SYSTEM_PLEX,
            HomeRowDefinition.SYSTEM_JELLYFIN,
            HomeRowDefinition.SYSTEM_EMBY,
        )
        val HOME_SYSTEMS = setOf(
            HomeRowDefinition.SYSTEM_ALL,
            HomeRowDefinition.SYSTEM_PLEX,
            HomeRowDefinition.SYSTEM_JELLYFIN,
            HomeRowDefinition.SYSTEM_EMBY,
            HomeRowDefinition.SYSTEM_TVHEADEND,
            HomeRowDefinition.SYSTEM_YOUTUBE,
            HomeRowDefinition.SYSTEM_TELEGRAM,
            HomeRowDefinition.SYSTEM_SPOTIFY,
            HomeRowDefinition.SYSTEM_PHOTOS,
            HomeRowDefinition.SYSTEM_RADIO,
            HomeRowDefinition.SYSTEM_TRAILERS,
            HomeRowDefinition.SYSTEM_GAMES,
            HomeRowDefinition.SYSTEM_ROMM,
            HomeRowDefinition.SYSTEM_MOONLIGHT,
        )
        const val KEY_INITIAL_SETUP_COMPLETED = "initial_setup_completed"
        const val KEY_TELEGRAM_ENABLED = "telegram_enabled"
        const val KEY_TELEGRAM_SUBMENU_KEYS = "telegram_submenu_keys"
        val TELEGRAM_SUBMENU_KEYS = setOf("recent", "channels", "videos", "youtube", "audio")
        val DEFAULT_TELEGRAM_SUBMENU_KEYS = listOf("recent", "channels", "videos", "youtube", "audio")
        const val KEY_RADIO_ENABLED = "radio_enabled"
        const val KEY_RADIO_SUBMENU_KEYS = "radio_submenu_keys"
        val RADIO_SUBMENU_KEYS = setOf("popular", "favorites", "recent", "genres", "countries", "languages")
        val DEFAULT_RADIO_SUBMENU_KEYS = listOf("popular", "favorites", "recent", "genres", "countries", "languages")
        const val KEY_RADIO_FAVORITES = "radio_favorites"
        const val KEY_RADIO_RECENT = "radio_recent"
        const val RADIO_FAVORITES_LIMIT = 200
        const val RADIO_RECENT_LIMIT = 50
        const val KEY_HOST = "server_host"
        const val KEY_PORT = "server_port"
        const val KEY_PLEX_HTTPS = "plex_https"
        const val KEY_MAC = "server_mac"
        const val KEY_AUTO_WAKE = "auto_wake_enabled"
        const val KEY_WOL_RETRY_COUNT = "wol_retry_count"
        const val KEY_ACTIVE_SERVER_ID = "active_server_id"
        const val KEY_SERVER_PROFILES = "server_profiles_v1"
        const val KEY_UI_LANGUAGE = "ui_language"
        const val KEY_METADATA_LANGUAGE = "metadata_language"
        const val KEY_AUDIO_LANGUAGE = "preferred_audio_language"
        const val KEY_SUBTITLE_LANGUAGE = "preferred_subtitle_language"
        const val KEY_SUBTITLES_ENABLED = "subtitles_enabled"
        const val KEY_FORCED_SUBTITLES_ENABLED = "forced_subtitles_enabled"
        const val KEY_CHOOSE_SERVER_ON_STARTUP = "choose_server_on_startup"
        const val KEY_LOCAL_NETWORK_ONLY = "local_network_only"
        const val KEY_PLEX_THEME_MUSIC = "plex_theme_music_enabled"
        const val KEY_JELLYFIN_THEME_MUSIC = "jellyfin_theme_music_enabled"
        const val KEY_EMBY_THEME_MUSIC = "emby_theme_music_enabled"
        const val KEY_THEME_MUSIC_VOLUME = "theme_music_volume"
        const val DEFAULT_THEME_MUSIC_VOLUME = 0.4f
        const val KEY_AUTO_SELECT_DISPLAY_VERSION = "auto_select_display_version"
        const val KEY_DISPLAY_CHANGE_NOTIFICATIONS = "display_change_notifications"
        const val KEY_SVP_AVAILABLE = "svp_available"
        const val KEY_DISPLAY_REFRESH_ADJUSTMENT = "display_refresh_adjustment"
        const val KEY_DISPLAY_MODE_WHITELIST = "display_mode_whitelist"
        const val KEY_PREFERRED_DISPLAY_MODE = "preferred_display_mode"
        const val DISPLAY_MODE_AUTO_CONTENT = "auto_content"
        const val DISPLAY_MODE_AUTO_DISPLAY = "auto_display"
        const val KEY_ALLOW_DOUBLE_REFRESH_RATE = "allow_double_refresh_rate"
        const val KEY_ALLOW_THREE_TWO_PULLDOWN = "allow_three_two_pulldown"
        const val KEY_ALLOW_HIGH_REFRESH_DOUBLING = "allow_high_refresh_doubling"
        const val KEY_PREFER_DOUBLE_REFRESH_RATE = "prefer_double_refresh_rate"
        const val KEY_GPU_RENDER_RESOLUTION = "gpu_render_resolution"
        const val KEY_MPV_SDR_CURVE = "mpv_sdr_curve"
        const val KEY_SVP_EXPLICIT_CHOICE = "svp_explicit_choice"
        const val KEY_MPV_IMAGE_EXPLICIT_CHOICE = "mpv_image_explicit_choice"
        const val KEY_MPV_ZERO_COPY_FAILED = "mpv_zero_copy_failed"
        const val KEY_MPV_ZERO_COPY_FAILED_VERSION = "mpv_zero_copy_failed_version"
        const val GPU_RENDER_AUTO = "auto"
        const val GPU_RENDER_PANEL = "panel"
        const val GPU_RENDER_UI = "ui"
        val GPU_RENDER_RESOLUTIONS = listOf(GPU_RENDER_AUTO, GPU_RENDER_PANEL, GPU_RENDER_UI)
        const val MPV_SDR_CURVE_AUTO = "auto"
        const val MPV_SDR_CURVE_GAMMA22 = "gamma2.2"
        const val MPV_SDR_CURVE_BT1886 = "bt.1886"
        val MPV_SDR_CURVES = listOf(MPV_SDR_CURVE_AUTO, MPV_SDR_CURVE_GAMMA22, MPV_SDR_CURVE_BT1886)
        const val KEY_DISPLAY_SWITCH_PAUSE_MS = "display_switch_pause_ms"
        const val KEY_SYNC_PLAYBACK_TO_DISPLAY = "sync_playback_to_display"
        const val DISPLAY_SWITCH_PAUSE_STEP_MS = 500
        const val DISPLAY_SWITCH_PAUSE_MAX_MS = 20_000
        /** Typical HDMI resync of an AV receiver with passthrough. */
        const val DISPLAY_SWITCH_PAUSE_RECOMMENDED_MS = 3_000

        /** Rounds to the nearest 0.5 s step within off..20 s. */
        fun normalizeDisplaySwitchPauseMs(value: Int): Int {
            val clamped = value.coerceIn(0, DISPLAY_SWITCH_PAUSE_MAX_MS)
            return ((clamped + DISPLAY_SWITCH_PAUSE_STEP_MS / 2) / DISPLAY_SWITCH_PAUSE_STEP_MS) * DISPLAY_SWITCH_PAUSE_STEP_MS
        }
        val DISPLAY_REFRESH_ADJUSTMENTS = setOf("off", "always", "start_stop", "start")
        const val DISPLAY_REFRESH_OFF = "off"
        const val DISPLAY_REFRESH_ALWAYS = "always"
        const val DISPLAY_REFRESH_START_STOP = "start_stop"
        const val DISPLAY_REFRESH_START = "start"
        const val KEY_SHOW_LIBRARY_ROWS_ON_HOME = "show_library_rows_on_home"
        const val KEY_MEDIA_SELECTION_BEHAVIOR = "media_selection_behavior"
        const val KEY_SHOW_CONTINUE_HUB = "show_continue_hub"
        const val KEY_SHOW_RECENT_HUBS = "show_recent_hubs"
        const val KEY_SHOW_COLLECTION_HUBS = "show_collection_hubs"
        const val KEY_PLEX_AUTO_REFRESH_INTERVAL_SECONDS = "plex_auto_refresh_interval_seconds"
        val PLEX_REFRESH_INTERVALS = setOf(0, 30, 60, 120)
        const val KEY_LIBRARY_GRID_COLUMNS = "library_grid_columns"
        const val KEY_LIBRARY_LIST_ROWS = "library_list_rows"
        const val KEY_HIGH_QUALITY_ASSETS = "high_quality_assets_enabled"
        val IMAGE_CACHE_CHOICES_MB = setOf(128, 192, 256)
        const val KEY_UI_SCALE = "ui_scale"
        const val KEY_OVERSCAN_PERCENT = "overscan_percent"
        const val KEY_ACCENT_COLOR = "accent_color"
        const val KEY_ACCENT_STYLE = "accent_style"
        const val KEY_ACCENT_MOTION = "accent_motion"
        const val KEY_VIEW_TRANSITION_STYLE = "view_transition_style"
        const val KEY_CUSTOM_ACCENT_HEX = "custom_accent_hex"
        const val KEY_CUSTOM_PLAYBACK_ACCENT_HEX = "custom_playback_accent_hex"
        const val KEY_DUAL_ACCENT_ENABLED = "dual_accent_enabled"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_SDR_TO_HDR_ENABLED = "sdr_to_hdr_enabled"
        const val KEY_PERFORMANCE_MODE = "performance_mode"
        const val KEY_UI_PERFORMANCE_MODE = "ui_performance_mode"
        const val KEY_PLAYBACK_PERFORMANCE_MODE = "playback_performance_mode"
        const val KEY_HOME_BACKGROUND_EVERYWHERE = "home_background_everywhere"
        const val KEY_FOCUS_ARTWORK_BACKDROP = "focus_artwork_backdrop"
        const val KEY_HOME_HERO_STYLE = "home_hero_style"
        const val KEY_INTRO_ANIMATION = "intro_animation"
        const val KEY_HOME_HERO_INTENSITY = "home_hero_intensity"
        const val KEY_HOME_HERO_SPREAD = "home_hero_spread"
        const val KEY_NOTIFICATION_DISPLAY_DURATION = "notification_display_duration"
        const val KEY_NAV_SOUNDS_ENABLED = "nav_sounds_enabled"
        const val KEY_NAV_SOUNDS_VOLUME = "nav_sounds_volume"
        const val DEFAULT_NAV_SOUNDS_VOLUME = 0.3f
        val PERFORMANCE_MODES = setOf("auto", "balanced", "maximum", "low")
        val NOTIFICATION_DISPLAY_DURATIONS = setOf("off", "short", "normal", "long")
        const val KEY_PLAYBACK_BACKEND = "playback_backend"
        const val KEY_PLAYER_TECH_BADGES_VISIBLE = "player_tech_badges_visible"
        const val KEY_TVH_PLAYBACK_BACKEND = "tvh_playback_backend"
        val PLAYBACK_BACKENDS = setOf("media3", "vlc", "mpv")
        val LIVE_TIMESHIFT_SIZES = listOf(0, 512, 1024, 2048, 4096)
        const val KEY_VISIBLE_BACKGROUND_VIDEO_PLAYBACK = "visible_background_video_playback"
        const val KEY_HANDHELD_AUTO_PIP = "handheld_auto_pip"
        const val KEY_MPV_VIDEO_OUTPUT_MODE = "mpv_video_output_mode"
        const val KEY_MPV_SCALING_FILTER = "mpv_scaling_filter"
        const val KEY_MPV_DEBAND = "mpv_deband"
        const val KEY_VLC_SCALING_FILTER = "vlc_scaling_filter"
        val MPV_VIDEO_OUTPUT_MODES = setOf("auto", "direct", "gpu", "vulkan")
        val MPV_VIDEO_DECODERS = setOf("auto", "mediacodec", "vulkan", "software")
        val VLC_VIDEO_OUTPUT_MODES = setOf("auto", "android", "vulkan")
        val MPV_SCALING_FILTERS = VideoImageCatalog.mpvScalers.keys
        const val KEY_OSD_HIDDEN_BUTTONS = "osd_hidden_buttons"
        val VLC_SCALING_FILTERS = VideoImageCatalog.vlcScalers.keys
        const val KEY_MEDIA_AUDIO_PASSTHROUGH = "media_audio_passthrough"
        /** Unset passthrough = "Automatisch": bitstream only for formats the output confirms. */
        const val MEDIA_AUDIO_PASSTHROUGH_DEFAULT = true
        /** @deprecated Migrated into [KEY_MEDIA_AUDIO_PASSTHROUGH]; kept for one-shot local migrate. */
        const val KEY_PLEX_AUDIO_PASSTHROUGH = "plex_audio_passthrough"
        /** @deprecated Migrated into [KEY_MEDIA_AUDIO_PASSTHROUGH]; kept for one-shot local migrate. */
        const val KEY_TVH_AUDIO_PASSTHROUGH = "tvh_audio_passthrough"
        const val KEY_AUDIO_VISUALIZER_MODE = "audio_visualizer_mode"
        const val KEY_PROJECTM_SHOW_PRESET_NAME = "projectm_show_preset_name"
        const val KEY_PROJECTM_PRESET_SHUFFLE = "projectm_preset_shuffle"
        const val KEY_PROJECTM_PRESET_INTERVAL = "projectm_preset_interval"
        const val KEY_PROJECTM_TRANSITION_SECONDS = "projectm_transition_seconds"
        const val KEY_PROJECTM_QUALITY = "projectm_quality"
        const val KEY_PROJECTM_RESOLUTION = "projectm_resolution"
        const val KEY_PROJECTM_HDR_4K = "projectm_hdr_4k"
        const val KEY_PROJECTM_HDR_VIVID = "projectm_hdr_vivid"
        const val KEY_PROJECTM_CATEGORY = "projectm_category"
        const val KEY_BIG_SEEK_JUMP_SECONDS = "big_seek_jump_seconds"
        const val KEY_PAUSE_REWIND_SECONDS = "pause_rewind_seconds"
        const val KEY_PAUSE_REWIND_MIN_PAUSE_SECONDS = "pause_rewind_min_pause_seconds"
        const val KEY_RESUME_REWIND_SECONDS = "resume_rewind_seconds"
        const val KEY_WATCHED_THRESHOLD_PERCENT = "watched_threshold_percent"
        const val KEY_RESUME_IGNORE_END_PERCENT = "resume_ignore_end_percent"
        const val KEY_YOUTUBE_SPONSORBLOCK = "youtube_sponsorblock_enabled"
        const val KEY_YOUTUBE_AUTOPLAY_NEXT = "youtube_autoplay_next_enabled"
        const val KEY_YOUTUBE_SUBTITLES = "youtube_subtitles_enabled"
        const val KEY_YOUTUBE_MEDIA_SELECTION_BEHAVIOR = "youtube_media_selection_behavior"
        const val KEY_TELEGRAM_MEDIA_SELECTION_BEHAVIOR = "telegram_media_selection_behavior"
        const val KEY_NEXT_UP_ENABLED = "next_up_enabled"
        const val KEY_NEXT_UP_LEAD_SECONDS = "next_up_lead_seconds"
        const val KEY_NEXT_UP_AUTOPLAY_EPISODES = "next_up_autoplay_episodes"
        const val KEY_NEXT_UP_AUTOPLAY_COLLECTIONS = "next_up_autoplay_collections"
        const val KEY_NEXT_UP_OVERLAY_ENABLED = "next_up_overlay_enabled"
        const val KEY_NEXT_UP_MINIMAL_ENABLED = "next_up_minimal_enabled"
        const val KEY_NEXT_UP_STILL_WATCHING = "next_up_still_watching_episodes"
        val NEXT_UP_LEAD_SECONDS = setOf(10, 20, 30, 60)
        val NEXT_UP_STILL_WATCHING_VALUES = setOf(0, 2, 3, 5)
        val NEXT_UP_CONFIRMATION_TIMEOUT_VALUES = setOf(10, 30, 60, 120, 0)
        const val KEY_SLEEP_AUTO_START = "sleep_auto_start"
        const val KEY_SLEEP_WARNING_MINUTES = "sleep_warning_minutes"
        const val KEY_SLEEP_DAILY_STOP = "sleep_daily_stop_minute"
        const val SLEEP_DAILY_STOP_OFF = -1
        const val SLEEP_AUTO_START_OFF = "off"
        const val SLEEP_AUTO_START_END = "end"
        const val SLEEP_AUTO_START_INACTIVITY = "inactivity"
        val SLEEP_AUTO_START_KEYS = listOf(SLEEP_AUTO_START_OFF, "30", "60", "90", "120", SLEEP_AUTO_START_END, SLEEP_AUTO_START_INACTIVITY)
        val SLEEP_WARNING_VALUES = listOf(0, 1, 2, 5)
        const val SLEEP_WARNING_DEFAULT = 1
        const val KEY_YOUTUBE_FEEDS = "youtube_feed_keys"
        const val KEY_YOUTUBE_MAX_VIDEO_HEIGHT = "youtube_max_video_height"
        const val KEY_YOUTUBE_VIDEO_PRESET = "youtube_video_preset"
        const val KEY_YOUTUBE_NETWORK_ENGINE = "youtube_network_engine"
        const val KEY_YOUTUBE_BUFFER = "youtube_buffer"
        val YOUTUBE_FEED_KEYS = setOf("home", "subscriptions", "channels", "history", "playlists", "shorts", "music", "news", "gaming", "live", "kids")
        val DEFAULT_YOUTUBE_FEEDS = listOf("home", "subscriptions", "channels", "history", "playlists", "shorts", "music", "news", "gaming", "live", "kids")
        const val KEY_SCREENSAVER_ENABLED = "screensaver_enabled"
        const val KEY_SCREENSAVER_TIMEOUT_MINUTES = "screensaver_timeout_minutes"
        const val KEY_SCREENSAVER_MODE = "screensaver_mode"
        const val KEY_SCREENSAVER_SHOW_CLOCK = "screensaver_show_clock"
        const val KEY_SCREENSAVER_SHOW_DATE = "screensaver_show_date"
        const val KEY_SCREENSAVER_24H_CLOCK = "screensaver_24h_clock"
        const val KEY_CLOCK_SETTINGS = "clock_settings"
        const val KEY_SUBTITLE_APPEARANCE = "subtitle_appearance"
        const val KEY_PLAYBACK_BOOKMARKS = "playback_bookmarks"
        const val KEY_NIGHT_SCHEDULE = "night_schedule"
        const val KEY_LYRICS_VISIBLE = "lyrics_visible"
        const val KEY_PLAYER_BACK_MINIMIZES = "player_back_minimizes"
        const val KEY_NETWORK_BUFFER = "network_buffer"
        const val KEY_TELETEXT_SUBTITLES = "teletext_subtitles"
        const val KEY_HBBTV_CONSENT = "hbbtv_consent"
        const val KEY_LYRICS_ONLINE = "lyrics_online"
        const val KEY_GAPLESS_MUSIC = "gapless_music"
        private val clockJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        const val KEY_SCREENSAVER_USE_ARTWORK = "screensaver_use_artwork"
        const val KEY_SCREENSAVER_ARTWORK_INTERVAL_SECONDS = "screensaver_artwork_interval_seconds"
        const val KEY_YOUTUBE_FEEDS_CHANNELS_OFFERED = "youtube_feed_channels_offered"
        const val KEY_YOUTUBE_START_FEED = "youtube_start_feed_key"
        const val KEY_SCREENSAVER_DIM_PERCENT = "screensaver_dim_percent"
        const val KEY_SCREENSAVER_QUALITY = "screensaver_quality"
        const val KEY_TVH_ENABLED = "tvh_enabled"
        const val KEY_TVH_HOST = "tvh_host"
        const val KEY_TVH_LOGIN_VERIFIED = "tvh_login_verified"
        const val KEY_TVH_LOGIN_STATE = "tvh_login_state"
        const val KEY_PLEX_LOGIN_VERIFIED = "plex_login_verified"
        const val KEY_LOGIN_REJECTED = "login_rejected_profiles"
        const val KEY_METADATA_EDITORS = "metadata_editor_logins"
        const val KEY_TVH_PORT = "tvh_port"
        const val KEY_TVH_HTSP_PORT = "tvh_htsp_port"
        const val KEY_TVH_HTTPS = "tvh_https"
        const val KEY_TVH_USERNAME = "tvh_username"
        const val KEY_TVH_STREAM_PROFILE = "tvh_stream_profile"
        const val KEY_TVH_MAC = "tvh_mac"
        const val KEY_TVH_AUTO_WAKE = "tvh_auto_wake_enabled"
        const val KEY_TVH_SHOW_ON_HOME = "tvh_show_on_home"
        const val KEY_TVH_DEINTERLACE_MODE = "tvh_deinterlace_mode"
        const val KEY_TVH_DEINTERLACE_FILTER = "tvh_deinterlace_filter"
        const val DEFAULT_TVH_PORT = 9981
        const val KEY_CLIENT_ID = "client_identifier"
        const val KEY_RECENT_SEARCHES = "recent_searches"
    }
}

/** See [AppPreferences.tvheadendLoginState]. */
enum class TvheadendLoginState { UNKNOWN, VERIFIED, REJECTED }

/** Stored state wins; otherwise the legacy boolean (false → unknown), otherwise verified. */
internal fun storedTvheadendLoginState(stored: String?, legacyVerified: Boolean?): TvheadendLoginState =
    stored?.let { name -> TvheadendLoginState.entries.firstOrNull { it.name == name } }
        ?: when (legacyVerified) {
            false -> TvheadendLoginState.UNKNOWN
            else -> TvheadendLoginState.VERIFIED
        }

/** A recorded zero-copy failure only holds for the app version (versionCode) that recorded it. */
internal fun mpvZeroCopyLockActive(failed: Boolean, recordedVersionCode: Int, currentVersionCode: Int): Boolean =
    failed && recordedVersionCode == currentVersionCode

/** The overview has no list view: its rows are artwork rows only. */
internal val OVERVIEW_VIEW_MODES = setOf(HomeRowDefinition.DISPLAY_POSTER, HomeRowDefinition.DISPLAY_LANDSCAPE)

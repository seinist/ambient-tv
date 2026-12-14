package com.ambient.tv.ui.home

import com.ambient.tv.data.browse.BrowseDiskStore
import com.ambient.tv.data.browse.BrowseScopes
import com.ambient.tv.data.browse.BrowseScopeInputs
import com.ambient.tv.data.browse.browseScopeHash
import com.ambient.tv.data.browse.displayArtworkUrl
import com.ambient.tv.data.browse.displayOnly
import com.ambient.tv.data.browse.encodeBrowseJson
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.ui.common.ContentRowData
import com.ambient.tv.ui.common.MediaTileStyle
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** A small offline display copy. No stream URLs, bearer tokens, or signed image URLs. */
@Serializable
internal data class HomeRowDisplaySnapshot(
    val id: String,
    val title: String,
    val style: String,
    val showDescription: Boolean,
    val items: List<MediaItem>,
) {
    fun asRow(): ContentRowData? {
        if (items.isEmpty()) return null
        return ContentRowData(title, items, runCatching { MediaTileStyle.valueOf(style) }.getOrDefault(MediaTileStyle.LANDSCAPE),
            id, showDescription)
    }
}

/**
 * The backdrop Home opened on last time, shown the moment Home starts again (before any row is
 * ready) so a cold start begins with the familiar scene instead of placeholders. Display data
 * only: artwork URLs are stripped of credentials like every saved shelf.
 */
@Serializable
internal data class HomeStartScene(
    val key: String,
    val title: String,
    val artworkUrl: String? = null,
    val artworkIsLogo: Boolean = false,
) {
    fun asHero(): HomeHeroContent = HomeHeroContent(key = key, title = title, artworkUrl = artworkUrl,
        artworkIsLogo = artworkIsLogo)

    companion object {
        fun of(hero: HomeHeroContent): HomeStartScene? = hero.artworkUrl
            ?.takeUnless { hero.artworkIsLogo }
            ?.let { HomeStartScene(hero.key, hero.title, it) }
    }
}

@Serializable
internal data class ScopedHomeStartScene(val scene: HomeStartScene, val scope: String)

/**
 * Radio Browser and TMDB Home feeds do not use a persistent media-server catalogue.
 * Keep their last successfully fetched display rows so a cold start never needs an API
 * response before showing the posters. Provider + language scopes prevent stale accounts
 * or languages sharing cached data. Writes use BrowseDiskStore's idle/background worker.
 */
@Singleton
class HomeRowSnapshots @Inject constructor(
    private val disk: BrowseDiskStore,
    private val scopes: BrowseScopes,
    private val preferences: AppPreferences,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun namespace(system: String): String = buildString {
        append("home-rows-v1:")
        append(scopes.forProvider(system))
        if (system == "trailers") {
            append(':')
            append(preferences.trailerLanguage)
        }
    }

    suspend fun read(system: String, allowedIds: Set<String>): List<ContentRowData> {
        if (allowedIds.isEmpty()) return emptyList()
        val scope = namespace(system)
        val rows = disk.readKeys(scope, allowedIds).values.mapNotNull { raw ->
            runCatching { json.decodeFromString<HomeRowDisplaySnapshot>(raw).asRow() }.getOrNull()
        }
        return if (namespace(system) == scope) rows else emptyList()
    }

    internal fun mediaIdentities(): Map<String, String> = buildMap {
        if (preferences.isConfigured) put("plex", scopes.forProvider("plex"))
        if (preferences.isJellyfinConfigured) put("jellyfin", scopes.forProvider("jellyfin"))
        if (preferences.isEmbyConfigured) put("emby", scopes.forProvider("emby"))
    }

    internal fun startSceneScope(identity: String, locale: String): String {
        val layout = listOf(identity, preferences.homeRows, preferences.plexHiddenSectionKeys.sorted(),
            preferences.jellyfinHiddenSectionKeys.sorted(), preferences.embyHiddenSectionKeys.sorted(),
            preferences.trailerLanguage, preferences.allContinueSystems.sorted()).joinToString("\u0000")
        return browseScopeHash("home-scene", BrowseScopeInputs.Other(layout), locale)
    }

    internal suspend fun readStartScene(): ScopedHomeStartScene? =
        disk.read(START_SCENE_SCOPE, START_SCENE_KEY)[START_SCENE_KEY]?.let { raw ->
            runCatching { json.decodeFromString<ScopedHomeStartScene>(raw) }.getOrNull()
        }?.takeIf { it.scene.artworkUrl != null }

    internal fun saveStartScene(scene: HomeStartScene, scope: String) {
        disk.put(START_SCENE_SCOPE, START_SCENE_KEY, { true }) {
            val artwork = displayArtworkUrl(scene.artworkUrl)
            encodeBrowseJson(json, ScopedHomeStartScene(scene.copy(artworkUrl = artwork), scope))
        }
    }

    /** A successful empty response stores a tombstone; a failed fetch leaves the old row. */
    fun save(system: String, id: String, row: ContentRowData?) {
        val scope = namespace(system)
        val snapshot = HomeRowDisplaySnapshot(
            id = id, title = row?.title.orEmpty(), style = (row?.style ?: MediaTileStyle.LANDSCAPE).name,
            showDescription = row?.showDescription ?: false, items = row?.items.orEmpty().take(24),
        )
        disk.put(scope, id, { namespace(system) == scope }) {
            encodeBrowseJson(json, snapshot.copy(items = snapshot.items.map { it.displayOnly() }))
        }
    }

    private companion object {
        const val START_SCENE_SCOPE = "home-start-scene-v2"
        const val START_SCENE_KEY = "hero"
    }
}

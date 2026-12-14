package com.ambient.tv.data.emby

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.mediabrowser.MediaBrowserChapter
import com.ambient.tv.data.mediabrowser.MediaBrowserItem
import com.ambient.tv.data.mediabrowser.MediaBrowserRepository
import com.ambient.tv.domain.model.PlaybackSegment
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EmbyRepository @Inject constructor(
    private val api: EmbyApiService,
    urls: EmbyUrlBuilder,
    cache: EmbyMediaCache,
    private val preferences: AppPreferences,
    json: kotlinx.serialization.json.Json,
    disk: com.ambient.tv.data.browse.BrowseDiskStore,
    scopes: com.ambient.tv.data.browse.BrowseScopes,
    browseReconnects: javax.inject.Provider<com.ambient.tv.data.browse.BrowseReconnects>,
) : MediaBrowserRepository(
    EmbyMediaBrowserApi(api), urls, cache, preferences, disk, scopes, browseReconnects,
    provider = "emby", serverName = "Emby", homeItemFields = HOME_ITEM_FIELDS, libraryItemFields = LIBRARY_ITEM_FIELDS,
) {
    override val configuredUserId: String? get() = preferences.embyUserId

    override fun isChapter(chapter: MediaBrowserChapter): Boolean = chapter.markerType.let { it == null || it == "Chapter" }

    override suspend fun playbackSegments(item: MediaBrowserItem, ratingKey: String): List<PlaybackSegment> =
        com.ambient.tv.domain.model.playbackSegmentsFromMarkers(item.chapters.map {
            it.markerType to if (it.startTicks < 0) -1L else it.startTicks / 10_000L
        })

    override val editor = com.ambient.tv.data.metadata.MediaBrowserMetadataEditor(
        api = object : com.ambient.tv.data.metadata.MediaBrowserEditApi {
            override suspend fun remoteSearch(type: String, body: com.ambient.tv.data.metadata.MediaBrowserRemoteSearchQuery) = api.remoteSearch(type, body)
            override suspend fun applyRemoteSearch(id: String, body: kotlinx.serialization.json.JsonObject) = api.applyRemoteSearch(id, body)
            override suspend fun remoteImages(id: String, type: String, includeAllLanguages: Boolean) = api.getRemoteImageChoices(id, type, includeAllLanguages = includeAllLanguages)
            override suspend fun downloadRemoteImage(id: String, type: String, imageUrl: String) = api.downloadRemoteImage(id, type, imageUrl)
            override suspend fun imageInfos(id: String) = api.getImageInfos(id)
            override suspend fun moveImage(id: String, type: String, index: Int, newIndex: Int) = api.moveImage(id, type, index, newIndex)
            override suspend fun itemJson(id: String) = api.getItemJson(id, userId())
            override suspend fun updateItem(id: String, body: kotlinx.serialization.json.JsonObject) = api.updateItem(id, body)
        },
        json = json,
        rights = com.ambient.tv.data.metadata.MetadataEditRights(
            preferences,
            loginKey = { preferences.activeEmbyServerId?.let { server -> preferences.embyUserId?.let { "emby:$server:$it" } } },
            probe = { api.getUser(userId()).policy?.isAdministrator == true },
        ),
        raw = ::raw,
    )


    private companion object {
        // Home cards do not need playback streams, cast lists or full detail metadata. Asking
        // Emby for those fields made a small preview take tens of seconds on larger servers.
        const val HOME_ITEM_FIELDS = "Overview,Genres,ProviderIds,DateCreated,PremiereDate,Studios,ChildCount,RecursiveItemCount,${EmbyApiService.CARD_FIELDS}"
        // Cast and stream details are fetched on demand by the detail screen. Keeping those
        // fields out of library pages prevents large local libraries timing out before page 1.
        const val LIBRARY_ITEM_FIELDS = "$HOME_ITEM_FIELDS,Width,Height"
    }
}

package com.ambient.tv.data.emby

import com.ambient.tv.data.mediabrowser.MediaBrowserApi
import com.ambient.tv.data.mediabrowser.MediaBrowserItem
import com.ambient.tv.data.mediabrowser.MediaBrowserItemsResponse
import com.ambient.tv.data.mediabrowser.MediaBrowserPlaybackInfoRequest
import com.ambient.tv.data.mediabrowser.MediaBrowserPlaybackInfoResponse
import com.ambient.tv.data.mediabrowser.MediaBrowserPlaybackProgress
import com.ambient.tv.data.mediabrowser.MediaBrowserRemoteImages
import com.ambient.tv.data.mediabrowser.MediaBrowserUserDataUpdate
import com.ambient.tv.domain.model.PlexServerIdentity

/** Emby's endpoints for the shared repository; every call carries the user in its path. */
internal class EmbyMediaBrowserApi(private val api: EmbyApiService) : MediaBrowserApi {
    override val itemFields: String get() = EmbyApiService.ITEM_FIELDS
    override suspend fun getIdentity(): PlexServerIdentity =
        api.getPublicSystemInfo().let { PlexServerIdentity(machineIdentifier = it.id, version = it.version, claimed = true) }
    override suspend fun getUserViews(userId: String): MediaBrowserItemsResponse = api.getUserViews(userId)
    override suspend fun getItems(userId: String, parentId: String?, recursive: Boolean, includeItemTypes: String?, fields: String, sortBy: String?, sortOrder: String?, searchTerm: String?, personIds: String?, startIndex: Int?, limit: Int?, enableUserData: Boolean, enableImages: Boolean, enableTotalRecordCount: Boolean, isPlayed: Boolean?, genres: String?): MediaBrowserItemsResponse =
        api.getItems(userId = userId, parentId = parentId, recursive = recursive, includeItemTypes = includeItemTypes, fields = fields, sortBy = sortBy, sortOrder = sortOrder, searchTerm = searchTerm, personIds = personIds, startIndex = startIndex, limit = limit, enableUserData = enableUserData, enableImages = enableImages, enableTotalRecordCount = enableTotalRecordCount, isPlayed = isPlayed, genres = genres)
    override suspend fun getNextUp(userId: String, fields: String): MediaBrowserItemsResponse = api.getNextUp(userId, fields = fields)
    override suspend fun getGenres(userId: String, parentId: String): MediaBrowserItemsResponse = api.getGenres(userId, parentId)
    override suspend fun getResumeItems(userId: String, fields: String): MediaBrowserItemsResponse = api.getResumeItems(userId, fields = fields)
    override suspend fun getItem(id: String, userId: String): MediaBrowserItem = api.getItem(id, userId)
    override suspend fun getSimilar(id: String, userId: String, fields: String): MediaBrowserItemsResponse = api.getSimilar(id, userId, fields = fields)
    override suspend fun getRemoteImages(id: String): MediaBrowserRemoteImages = api.getRemoteImages(id)
    override suspend fun getThemeSongs(id: String, userId: String): MediaBrowserItemsResponse = api.getThemeSongs(id, userId)
    override suspend fun getPlaybackInfo(id: String, body: MediaBrowserPlaybackInfoRequest): MediaBrowserPlaybackInfoResponse = api.getPlaybackInfo(id, body)
    override suspend fun reportPlaybackStart(body: MediaBrowserPlaybackProgress) = api.reportPlaybackStart(body)
    override suspend fun reportPlaybackProgress(body: MediaBrowserPlaybackProgress) = api.reportPlaybackProgress(body)
    override suspend fun reportPlaybackStopped(body: MediaBrowserPlaybackProgress) = api.reportPlaybackStopped(body)
    override suspend fun getLocalTrailers(id: String, userId: String): List<MediaBrowserItem> = api.getLocalTrailers(id, userId)
    override suspend fun markPlayed(userId: () -> String, id: String) = api.markPlayed(userId(), id)
    override suspend fun markUnplayed(userId: () -> String, id: String) = api.markUnplayed(userId(), id)
    override suspend fun updateUserData(userId: () -> String, id: String, body: MediaBrowserUserDataUpdate) {
        api.updateUserData(userId(), id, body)
    }
}

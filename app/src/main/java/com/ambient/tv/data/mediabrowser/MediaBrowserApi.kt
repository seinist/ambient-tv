package com.ambient.tv.data.mediabrowser

import com.ambient.tv.domain.model.PlexServerIdentity

/**
 * The server calls both Emby-family repositories make. Each server maps them onto its own
 * endpoints; the Retrofit interfaces stay separate and unchanged.
 */
interface MediaBrowserApi {
    /** The fields a request for complete items asks for. */
    val itemFields: String
    suspend fun getIdentity(): PlexServerIdentity
    suspend fun getUserViews(userId: String): MediaBrowserItemsResponse
    suspend fun getItems(
        userId: String,
        parentId: String? = null,
        recursive: Boolean = false,
        includeItemTypes: String? = null,
        fields: String,
        sortBy: String? = null,
        sortOrder: String? = null,
        searchTerm: String? = null,
        personIds: String? = null,
        startIndex: Int? = null,
        limit: Int? = null,
        enableUserData: Boolean = true,
        enableImages: Boolean = true,
        enableTotalRecordCount: Boolean = true,
        isPlayed: Boolean? = null,
        genres: String? = null,
    ): MediaBrowserItemsResponse
    suspend fun getNextUp(userId: String, fields: String): MediaBrowserItemsResponse
    suspend fun getGenres(userId: String, parentId: String): MediaBrowserItemsResponse
    suspend fun getResumeItems(userId: String, fields: String): MediaBrowserItemsResponse
    suspend fun getItem(id: String, userId: String): MediaBrowserItem
    suspend fun getSimilar(id: String, userId: String, fields: String): MediaBrowserItemsResponse
    suspend fun getLocalTrailers(id: String, userId: String): List<MediaBrowserItem>
    suspend fun getRemoteImages(id: String): MediaBrowserRemoteImages
    suspend fun getThemeSongs(id: String, userId: String): MediaBrowserItemsResponse
    suspend fun getPlaybackInfo(id: String, body: MediaBrowserPlaybackInfoRequest): MediaBrowserPlaybackInfoResponse
    suspend fun reportPlaybackStart(body: MediaBrowserPlaybackProgress)
    suspend fun reportPlaybackProgress(body: MediaBrowserPlaybackProgress)
    suspend fun reportPlaybackStopped(body: MediaBrowserPlaybackProgress)
    /** The user id is asked for only by a server, or a fallback, that needs it. */
    suspend fun markPlayed(userId: () -> String, id: String)
    suspend fun markUnplayed(userId: () -> String, id: String)
    suspend fun updateUserData(userId: () -> String, id: String, body: MediaBrowserUserDataUpdate)
}

package com.ambient.tv.data.jellyfin

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class JellyfinSystemInfo(
    @SerialName("ServerName") val serverName: String = "Jellyfin",
    @SerialName("Version") val version: String = "",
    @SerialName("Id") val id: String = "",
)

@Serializable
data class JellyfinQuickConnectResult(
    @SerialName("Authenticated") val authenticated: Boolean = false,
    @SerialName("Secret") val secret: String = "",
    @SerialName("Code") val code: String = "",
)

@Serializable
data class JellyfinQuickConnectRequest(
    @SerialName("Secret") val secret: String,
)

@Serializable
data class JellyfinSegmentsResponse(@SerialName("Items") val items: List<JellyfinSegment> = emptyList())
@Serializable
data class JellyfinSegment(
    @SerialName("Type") val type: String = "",
    @SerialName("StartTicks") val startTicks: Long = -1,
    @SerialName("EndTicks") val endTicks: Long = -1,
)

// Shapes shared with the other Emby-family server.
typealias JellyfinAuthRequest = com.ambient.tv.data.mediabrowser.MediaBrowserAuthRequest
typealias JellyfinAuthResponse = com.ambient.tv.data.mediabrowser.MediaBrowserAuthResponse
typealias JellyfinUser = com.ambient.tv.data.mediabrowser.MediaBrowserUser
typealias JellyfinItemsResponse = com.ambient.tv.data.mediabrowser.MediaBrowserItemsResponse
typealias JellyfinItem = com.ambient.tv.data.mediabrowser.MediaBrowserItem
typealias JellyfinNameId = com.ambient.tv.data.mediabrowser.MediaBrowserNameId
typealias JellyfinPerson = com.ambient.tv.data.mediabrowser.MediaBrowserPerson
typealias JellyfinUserData = com.ambient.tv.data.mediabrowser.MediaBrowserUserData
typealias JellyfinMediaSource = com.ambient.tv.data.mediabrowser.MediaBrowserMediaSource
typealias JellyfinMediaStream = com.ambient.tv.data.mediabrowser.MediaBrowserMediaStream
typealias JellyfinPlaybackInfoRequest = com.ambient.tv.data.mediabrowser.MediaBrowserPlaybackInfoRequest
typealias JellyfinPlaybackInfoResponse = com.ambient.tv.data.mediabrowser.MediaBrowserPlaybackInfoResponse
typealias JellyfinPlaybackProgress = com.ambient.tv.data.mediabrowser.MediaBrowserPlaybackProgress
typealias JellyfinUserDataUpdate = com.ambient.tv.data.mediabrowser.MediaBrowserUserDataUpdate
typealias JellyfinChapter = com.ambient.tv.data.mediabrowser.MediaBrowserChapter
typealias JellyfinTrickplay = com.ambient.tv.data.mediabrowser.MediaBrowserTrickplay
typealias JellyfinRemoteImages = com.ambient.tv.data.mediabrowser.MediaBrowserRemoteImages
typealias JellyfinRemoteImage = com.ambient.tv.data.mediabrowser.MediaBrowserRemoteImage

package com.ambient.tv.data.emby

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class EmbySystemInfo(
    @SerialName("ServerName") val serverName: String = "Emby",
    @SerialName("Version") val version: String = "",
    @SerialName("Id") val id: String = "",
)

@Serializable
data class EmbyConnectPin(
    @SerialName("Id") val id: String = "",
    @SerialName("Pin") val pin: String = "",
    @SerialName("DeviceId") val deviceId: String = "",
    @SerialName("IsExpired") val isExpired: Boolean = false,
    @SerialName("IsConfirmed") val isConfirmed: Boolean = false,
)

@Serializable
data class EmbyConnectAuth(
    @SerialName("UserId") val userId: String = "",
    @SerialName("AccessToken") val accessToken: String = "",
)

@Serializable
data class EmbyConnectServer(
    @SerialName("SystemId") val systemId: String = "",
    @SerialName("Name") val name: String = "",
    @SerialName("Url") val url: String? = null,
    @SerialName("LocalAddress") val localAddress: String? = null,
    @SerialName("AccessKey") val accessKey: String? = null,
    @SerialName("ExchangeToken") val exchangeToken: String? = null,
)

@Serializable
data class EmbyConnectExchange(
    @SerialName("LocalUserId") val localUserId: String = "",
    @SerialName("AccessToken") val accessToken: String = "",
)

// Shapes shared with the other Emby-family server.
typealias EmbyAuthRequest = com.ambient.tv.data.mediabrowser.MediaBrowserAuthRequest
typealias EmbyAuthResponse = com.ambient.tv.data.mediabrowser.MediaBrowserAuthResponse
typealias EmbyUser = com.ambient.tv.data.mediabrowser.MediaBrowserUser
typealias EmbyItemsResponse = com.ambient.tv.data.mediabrowser.MediaBrowserItemsResponse
typealias EmbyItem = com.ambient.tv.data.mediabrowser.MediaBrowserItem
typealias EmbyNameId = com.ambient.tv.data.mediabrowser.MediaBrowserNameId
typealias EmbyPerson = com.ambient.tv.data.mediabrowser.MediaBrowserPerson
typealias EmbyUserData = com.ambient.tv.data.mediabrowser.MediaBrowserUserData
typealias EmbyMediaSource = com.ambient.tv.data.mediabrowser.MediaBrowserMediaSource
typealias EmbyMediaStream = com.ambient.tv.data.mediabrowser.MediaBrowserMediaStream
typealias EmbyPlaybackInfoRequest = com.ambient.tv.data.mediabrowser.MediaBrowserPlaybackInfoRequest
typealias EmbyPlaybackInfoResponse = com.ambient.tv.data.mediabrowser.MediaBrowserPlaybackInfoResponse
typealias EmbyPlaybackProgress = com.ambient.tv.data.mediabrowser.MediaBrowserPlaybackProgress
typealias EmbyUserDataUpdate = com.ambient.tv.data.mediabrowser.MediaBrowserUserDataUpdate
typealias EmbyChapter = com.ambient.tv.data.mediabrowser.MediaBrowserChapter
typealias EmbyTrickplay = com.ambient.tv.data.mediabrowser.MediaBrowserTrickplay
typealias EmbyRemoteImages = com.ambient.tv.data.mediabrowser.MediaBrowserRemoteImages
typealias EmbyRemoteImage = com.ambient.tv.data.mediabrowser.MediaBrowserRemoteImage

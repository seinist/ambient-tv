package com.ambient.tv.data.emby

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.data.mediabrowser.MediaBrowserUrlBuilder
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EmbyUrlBuilder @Inject constructor(
    private val preferences: AppPreferences,
    private val tokenStore: TokenStore,
    performanceProfileResolver: com.ambient.tv.ui.performance.PerformanceProfileResolver,
) : MediaBrowserUrlBuilder(preferences, performanceProfileResolver, EmbyBackend, listOf("api_key", "ApiKey"), "master.m3u8") {
    override val host: String get() = preferences.embyHost
    override val useHttps: Boolean get() = preferences.embyUseHttps
    override val port: Int get() = preferences.embyPort
    override val basePath: String get() = preferences.embyBasePath
    override val userId: String? get() = preferences.embyUserId
    override val token: String? get() = tokenStore.embyToken
}

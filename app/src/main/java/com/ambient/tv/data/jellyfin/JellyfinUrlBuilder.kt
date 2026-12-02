package com.ambient.tv.data.jellyfin

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.data.mediabrowser.MediaBrowserUrlBuilder
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class JellyfinUrlBuilder @Inject constructor(
    private val preferences: AppPreferences,
    private val tokenStore: TokenStore,
    performanceProfileResolver: com.ambient.tv.ui.performance.PerformanceProfileResolver,
) : MediaBrowserUrlBuilder(preferences, performanceProfileResolver, JellyfinBackend, listOf("ApiKey"), "main.m3u8") {
    override val host: String get() = preferences.jellyfinHost
    override val useHttps: Boolean get() = preferences.jellyfinUseHttps
    override val port: Int get() = preferences.jellyfinPort
    override val basePath: String get() = preferences.jellyfinBasePath
    override val userId: String? get() = preferences.jellyfinUserId
    override val token: String? get() = tokenStore.jellyfinToken
}

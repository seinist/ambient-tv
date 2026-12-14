package com.ambient.tv.server

import android.content.Context
import com.ambient.tv.data.jellyfin.JellyfinRepository
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.wol.MacAddressResolver
import com.ambient.tv.wol.WolManager
import com.ambient.tv.vpn.WireGuardRouteController
import com.ambient.tv.connectivity.ResumeConnectivityMonitor
import com.ambient.tv.di.SharedOkHttp
import javax.inject.Provider
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class JellyfinConnectionManager @Inject constructor(
    @ApplicationContext context: Context,
    preferences: AppPreferences,
    hosts: com.ambient.tv.connectivity.HostConnectivity,
    browseReconnects: com.ambient.tv.data.browse.BrowseReconnects,
    repository: JellyfinRepository,
    wolManager: WolManager,
    macResolver: MacAddressResolver,
    wireGuardRoute: WireGuardRouteController,
    resumeConnectivity: Provider<ResumeConnectivityMonitor>,
    @SharedOkHttp connectionPool: ConnectionPool,
    @SharedOkHttp dispatcher: Dispatcher,
) : MediaBrowserConnectionManager(
    context, preferences, hosts, browseReconnects, repository, wolManager, macResolver,
    resumeConnectivity, connectionPool, dispatcher,
    system = "jellyfin",
    settings = object : MediaBrowserConnectionSettings {
        override val activeServerId: String? get() = preferences.activeJellyfinServerId
        override val configured: Boolean get() = preferences.isJellyfinConfigured
        override val host: String get() = preferences.jellyfinHost
        override val port: Int get() = preferences.jellyfinPort
        override val useHttps: Boolean get() = preferences.jellyfinUseHttps
        override val basePath: String get() = preferences.jellyfinBasePath
        override val macAddress: String? get() = preferences.jellyfinMacAddress
        override val wireGuardEnabled: Boolean get() = preferences.wireGuardJellyfinEnabled
        override val autoWakeEnabled: Boolean get() = preferences.jellyfinAutoWakeEnabled
        override fun updateActiveServerMac(mac: String) = preferences.updateActiveJellyfinServerMac(mac)
        override suspend fun ensureWireGuard(): Result<Unit> = wireGuardRoute.ensureForJellyfin()
    },
)

package com.ambient.tv.server

import android.content.Context
import com.ambient.tv.data.emby.EmbyRepository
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
class EmbyConnectionManager @Inject constructor(
    @ApplicationContext context: Context,
    preferences: AppPreferences,
    hosts: com.ambient.tv.connectivity.HostConnectivity,
    browseReconnects: com.ambient.tv.data.browse.BrowseReconnects,
    repository: EmbyRepository,
    wolManager: WolManager,
    macResolver: MacAddressResolver,
    wireGuardRoute: WireGuardRouteController,
    resumeConnectivity: Provider<ResumeConnectivityMonitor>,
    @SharedOkHttp connectionPool: ConnectionPool,
    @SharedOkHttp dispatcher: Dispatcher,
) : MediaBrowserConnectionManager(
    context, preferences, hosts, browseReconnects, repository, wolManager, macResolver,
    resumeConnectivity, connectionPool, dispatcher,
    system = "emby",
    settings = object : MediaBrowserConnectionSettings {
        override val activeServerId: String? get() = preferences.activeEmbyServerId
        override val configured: Boolean get() = preferences.isEmbyConfigured
        override val host: String get() = preferences.embyHost
        override val port: Int get() = preferences.embyPort
        override val useHttps: Boolean get() = preferences.embyUseHttps
        override val basePath: String get() = preferences.embyBasePath
        override val macAddress: String? get() = preferences.embyMacAddress
        override val wireGuardEnabled: Boolean get() = preferences.wireGuardEmbyEnabled
        override val autoWakeEnabled: Boolean get() = preferences.embyAutoWakeEnabled
        override fun updateActiveServerMac(mac: String) = preferences.updateActiveEmbyServerMac(mac)
        override suspend fun ensureWireGuard(): Result<Unit> = wireGuardRoute.ensureForEmby()
    },
)

package com.ambient.tv.connectivity

import com.ambient.tv.data.dlna.DlnaStore
import com.ambient.tv.data.dlna.dlnaWakeEndpoint
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.server.EmbyConnectionManager
import com.ambient.tv.server.JellyfinConnectionManager
import com.ambient.tv.server.ServerConnectionManager
import com.ambient.tv.server.TvheadendConnectionManager
import com.ambient.tv.vpn.WireGuardRouteController
import com.ambient.tv.wol.MachineWake
import com.ambient.tv.wol.ManualWakeRequest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

/**
 * What the network panel's buttons do. Every action belongs to the operation, so closing the
 * panel never cancels it; a wake always runs once per machine for all its services.
 */
@Singleton
class NetworkPanelActions @Inject constructor(
    private val gate: UnreachableServerGate,
    private val connectionActions: ConnectionStatusActions,
    private val hosts: HostConnectivity,
    private val manualWake: MachineWake,
    private val preferences: AppPreferences,
    private val dlna: DlnaStore,
    private val wireGuard: WireGuardRouteController,
    private val plex: ServerConnectionManager,
    private val jellyfin: JellyfinConnectionManager,
    private val emby: EmbyConnectionManager,
    private val tvheadend: TvheadendConnectionManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Wake the machine; its media services reconnect afterwards (a NAS or PC only wakes). */
    fun wake(server: ServerStatus) {
        server.mediaSystems.firstOrNull()?.let { gate.retrySystem(it); return }
        server.services.firstNotNullOfOrNull { manualRequest(it.system) }?.let(manualWake::wake)
    }

    fun cancel(server: ServerStatus) = connectionActions.cancelMachine(server.machine)

    /** Check the server again: media services reconnect (waking only where their rule allows). */
    fun check(server: ServerStatus) {
        val media = server.mediaSystems
        if (media.isNotEmpty()) gate.retrySystems(media.toSet())
        else scope.launch { server.services.forEach { hosts.verifySystem(it.system) } }
    }

    /** Passive: every machine and every media service is asked once; nothing is woken. */
    fun checkAll() {
        scope.launch {
            val machines = hosts.endpoints().distinctBy { it.machine }
            listOf(
                async { if (preferences.hasPlexEndpoint) plex.checkInBackground(force = true) },
                async { if (preferences.isJellyfinConfigured) jellyfin.checkInBackground(force = true) },
                async { if (preferences.isEmbyConfigured) emby.checkInBackground(force = true) },
                async { if (preferences.hasTvheadendEndpoint) tvheadend.checkInBackground(force = true, bypassAuthCooldown = true) },
            ).awaitAll()
            machines.map { endpoint -> async { hosts.verifySystem(endpoint.system) } }.awaitAll()
            gate.refresh()
        }
    }

    fun connectVpn() { scope.launch { wireGuard.ensureActive() } }

    fun disconnectVpn() = wireGuard.disconnect()

    private fun manualRequest(system: String): ManualWakeRequest? {
        val vpnHosts = wireGuard.tunnelHosts().mapTo(mutableSetOf(), NetworkEndpointKeys::host)
        fun viaVpn(host: String) = host.takeIf { NetworkEndpointKeys.host(it) in vpnHosts }
        return when {
            system.startsWith("files:") -> preferences.fileSources.firstOrNull { "files:${it.id}" == system }
                ?.takeIf { it.wolMac.isNotBlank() }?.let { source ->
                    ManualWakeRequest("files", system, source.name, source.host, source.wolMac, source.port,
                        source.wolBroadcast, source.wolPort, source.host.takeIf { source.wireGuard })
                }
            system.startsWith("dlna:") -> dlna.servers().firstOrNull { "dlna:${it.id}" == system }
                ?.takeIf { it.wolMac.isNotBlank() }?.let { server ->
                    val endpoint = dlnaWakeEndpoint(server) ?: return null
                    ManualWakeRequest("dlna", system, server.name, endpoint.first, server.wolMac, endpoint.second,
                        wireGuardHost = viaVpn(endpoint.first))
                }
            system.startsWith("moonlight:") && com.ambient.tv.moonlight.MoonlightFeature.nativeAvailable ->
                preferences.moonlightHosts.firstOrNull { "moonlight:${it.id}" == system }
                    ?.takeIf { it.macAddress.isNotBlank() }?.let { host ->
                        ManualWakeRequest("moonlight", system, host.name.ifBlank { host.host }, host.host, host.macAddress,
                            host.port, wireGuardHost = viaVpn(host.host))
                    }
            else -> null
        }
    }
}

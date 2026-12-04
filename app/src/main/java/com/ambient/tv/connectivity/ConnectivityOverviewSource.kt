package com.ambient.tv.connectivity

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.server.EmbyConnectionManager
import com.ambient.tv.server.JellyfinConnectionManager
import com.ambient.tv.server.ServerConnectionManager
import com.ambient.tv.server.ServerConnectionState
import com.ambient.tv.server.TvheadendConnectionManager
import com.ambient.tv.vpn.WireGuardRouteController
import com.ambient.tv.vpn.WireGuardRouteState
import com.ambient.tv.wol.MachineWakeProgress
import com.ambient.tv.wol.MachineWakeSessions
import com.ambient.tv.wol.WolManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Gathers network, VPN, machine health, service connections and bundled wakes into one
 * [ConnectivityOverview] for the header icon and the network panel. It only reads: no probe,
 * no wake and no VPN start happen here.
 */
@Singleton
class ConnectivityOverviewSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val hosts: HostConnectivity,
    private val plex: ServerConnectionManager,
    private val jellyfin: JellyfinConnectionManager,
    private val emby: EmbyConnectionManager,
    private val tvheadend: TvheadendConnectionManager,
    private val wireGuard: WireGuardRouteController,
    private val wolManager: WolManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val network = MutableStateFlow(NetworkStatus())
    /** Bumps on saved settings changes (servers, MACs, names, VPN switches, sign-ins). */
    private val settingsRevision = MutableStateFlow(0L)
    private val homeOnly = MutableStateFlow<Set<String>>(emptySet())
    /** Advances once a second while a wake runs, so its remaining time counts down. */
    private val clock = MutableStateFlow(0L)
    private var started = false
    private val sharedPreferences by lazy {
        context.getSharedPreferences("ambient_settings", Context.MODE_PRIVATE)
    }
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        settingsRevision.value = settingsRevision.value + 1
    }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshNetwork()
        override fun onLost(network: Network) = refreshNetwork()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refreshNetwork()
    }

    private data class Signals(
        val network: NetworkStatus,
        val vpn: WireGuardRouteState,
        val health: Map<String, HostObservation>,
        val services: Map<String, ServerConnectionState>,
        val waking: Map<String, MachineWakeProgress>,
        val homeOnly: Set<String>,
        val settings: Long,
        val clock: Long,
    )

    @Synchronized
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    fun start() {
        if (started) return
        started = true
        sharedPreferences.registerOnSharedPreferenceChangeListener(settingsListener)
        context.getSystemService(ConnectivityManager::class.java)?.let { cm ->
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .build()
            runCatching { cm.registerNetworkCallback(request, networkCallback) }
                .onFailure { com.ambient.tv.diagnostics.DiagnosticLog.warn("network", "overview callback: ${it.message}") }
        }
        refreshNetwork()
        val services = combine(plex.state, jellyfin.state, emby.state, tvheadend.state) { p, j, e, t ->
            mapOf("plex" to p, "jellyfin" to j, "emby" to e, "tvheadend" to t)
        }
        val signals = combine(
            combine(network, wireGuard.status, hosts.states, ::Triple),
            services,
            MachineWakeSessions.progress,
            combine(homeOnly, settingsRevision, clock, ::Triple),
        ) { (net, vpn, health), serviceStates, waking, (unreachable, settings, tick) ->
            Signals(net, vpn, health, serviceStates, waking, unreachable, settings, tick)
        }
        scope.launch {
            signals.conflate().map(::build).distinctUntilChanged().collect(NetworkOverview::publish)
        }
        // Whether a home-network server can be reached at all only changes with the network or settings.
        scope.launch {
            combine(network, settingsRevision, wireGuard.status) { _, _, _ -> Unit }
                .debounce(400)
                .collect { homeOnly.value = unreachableMachines() }
        }
        scope.launch {
            while (isActive) {
                delay(1_000)
                if (MachineWakeSessions.progress.value.isNotEmpty() ||
                    NetworkOverview.state.value.servers.any { it.wakeRemainingSeconds != null }
                ) clock.value = clock.value + 1
            }
        }
    }

    private fun build(signals: Signals): ConnectivityOverview {
        val endpoints = hosts.endpoints()
        val configured = buildMap {
            if (preferences.hasPlexEndpoint) put("plex", signals.services.getValue("plex"))
            if (preferences.jellyfinEnabled && preferences.jellyfinHost.isNotBlank()) put("jellyfin", signals.services.getValue("jellyfin"))
            if (preferences.embyEnabled && preferences.embyHost.isNotBlank()) put("emby", signals.services.getValue("emby"))
            if (preferences.hasTvheadendEndpoint) put("tvheadend", signals.services.getValue("tvheadend"))
        }
        return buildConnectivityOverview(OverviewInputs(
            network = signals.network,
            vpnState = signals.vpn,
            vpnUsed = wireGuard.anySystemEnabled(),
            endpoints = endpoints,
            health = signals.health.mapValues { it.value.health },
            services = configured,
            loginRejected = loginProblemSystems(preferences).toSet(),
            waking = signals.waking,
            macs = serviceMacs(),
            vpnHosts = wireGuard.tunnelHosts().mapTo(mutableSetOf(), NetworkEndpointKeys::host),
            homeOnly = signals.homeOnly,
            names = serverNames(endpoints, preferences),
            nowMs = System.currentTimeMillis(),
            autoWake = buildSet {
                if (preferences.autoWakeEnabled) add("plex")
                if (preferences.jellyfinAutoWakeEnabled) add("jellyfin")
                if (preferences.embyAutoWakeEnabled) add("emby")
                if (preferences.tvheadendAutoWakeEnabled) add("tvheadend")
                preferences.fileSources.filter { it.wolAuto }.forEach { add("files:${it.id}") }
            },
        ))
    }

    private fun serviceMacs(): Map<String, String> = buildMap {
        preferences.macAddress?.let { put("plex", it) }
        preferences.jellyfinMacAddress?.let { put("jellyfin", it) }
        preferences.embyMacAddress?.let { put("emby", it) }
        preferences.tvheadendMacAddress?.let { put("tvheadend", it) }
        preferences.fileSources.forEach { put("files:${it.id}", it.wolMac) }
        if (com.ambient.tv.moonlight.MoonlightFeature.nativeAvailable) preferences.moonlightHosts.forEach { put("moonlight:${it.id}", it.macAddress) }
    }.filterValues { com.ambient.tv.wol.canonicalWolMacKey(it) != null }

    /** Machines on a private address that no local network or tunnel of this device can reach. */
    private suspend fun unreachableMachines(): Set<String> = hosts.endpoints()
        .filter { it.system in MEDIA_SYSTEMS || it.system.startsWith("files:") }
        .groupBy { it.machine }
        .filterValues { endpoints ->
            endpoints.all { endpoint ->
                val viaVpn = wireGuard.tunnelHosts().any { NetworkEndpointKeys.host(it) == NetworkEndpointKeys.host(endpoint.host) }
                runCatching {
                    wolManager.serverUnreachableFromHere(endpoint.host, endpoint.host.takeIf { viaVpn })
                }.getOrDefault(false)
            }
        }.keys

    @Suppress("DEPRECATION") // allNetworks: the synchronous snapshot of every physical network.
    private fun refreshNetwork() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        var best: NetworkTransport = NetworkTransport.NONE
        var internet = false
        cm.allNetworks.forEach { candidate ->
            val caps = cm.getNetworkCapabilities(candidate) ?: return@forEach
            // Ambient TV's own WireGuard tunnel is shown as the VPN, not as the connection.
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@forEach
            val transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
                else -> NetworkTransport.OTHER
            }
            if (transport.ordinal < best.ordinal) best = transport
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) internet = true
        }
        network.value = NetworkStatus(best, internet)
    }
}

/**
 * Name of a server: the user's own name, else the name a media server on it reports (Plex,
 * Jellyfin, Emby), else a NAS source's name; the host address is the last resort.
 */
internal fun serverNames(endpoints: List<HostEndpoint>, preferences: AppPreferences): Map<String, String> {
    val custom = preferences.serverNames
    val reported = buildMap<String, String> {
        preferences.activeServerProfile()?.name?.takeIf(String::isNotBlank)?.let { put("plex", it) }
        preferences.activeJellyfinServerProfile()?.name?.takeIf(String::isNotBlank)?.let { put("jellyfin", it) }
        preferences.activeEmbyServerProfile()?.name?.takeIf(String::isNotBlank)?.let { put("emby", it) }
        preferences.fileSources.forEach { source -> source.name.takeIf(String::isNotBlank)?.let { put("files:${source.id}", it) } }
        if (com.ambient.tv.moonlight.MoonlightFeature.nativeAvailable) preferences.moonlightHosts.forEach { host ->
            host.name.takeIf(String::isNotBlank)?.let { put("moonlight:${host.id}", it) }
        }
    }
    val order = MEDIA_SYSTEMS.take(3)
    return endpoints.groupBy { it.machine }.mapValues { (machine, members) ->
        custom[machine]
            ?: order.firstNotNullOfOrNull { system -> reported[system]?.takeIf { members.any { it.system == system } } }
            ?: members.firstNotNullOfOrNull { reported[it.system] }
            ?: members.first().host
    }
}

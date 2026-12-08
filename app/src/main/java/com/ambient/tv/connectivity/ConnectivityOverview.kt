package com.ambient.tv.connectivity

import com.ambient.tv.server.ServerConnectionFailure
import com.ambient.tv.server.ServerConnectionState
import com.ambient.tv.vpn.WireGuardRouteState
import com.ambient.tv.wol.MachineWakeProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How this device is connected right now, independent of Ambient TV's own VPN tunnel. */
enum class NetworkTransport { ETHERNET, WIFI, CELLULAR, OTHER, NONE }

data class NetworkStatus(
    val transport: NetworkTransport = NetworkTransport.OTHER,
    /** Android validated Internet access on a physical network (web services work). */
    val internet: Boolean = true,
)

enum class VpnPhase { OFF, CONNECTING, UP, FAILED, NOT_SET_UP }

data class VpnStatus(
    val phase: VpnPhase = VpnPhase.OFF,
    /** At least one server or source is routed through WireGuard. */
    val used: Boolean = false,
    val message: String? = null,
)

/**
 * One word per server state, the same in the header icon, the network panel, the menu and the
 * settings. A server is the physical machine; its services follow it.
 */
enum class ServerPhase { READY, CHECKING, WAKING, STARTING, ASLEEP, OFFLINE, HOME_ONLY, WAITING_VPN, PROBLEM, UNKNOWN }

data class ServiceStatus(
    /** Connectivity key: plex, jellyfin, emby, tvheadend, romm, files:<id>, dlna:<id>, moonlight:<id>. */
    val system: String,
    val phase: ServerPhase,
    /** Why a service failed, already in the user's words; null when it simply follows its server. */
    val problem: String? = null,
    val loginRejected: Boolean = false,
)

data class ServerStatus(
    val machine: String,
    val name: String,
    val host: String,
    val mac: String?,
    val phase: ServerPhase,
    val services: List<ServiceStatus>,
    val viaVpn: Boolean,
    /** Running wake of this machine (bundled for all its services), if any. */
    val wake: MachineWakeProgress? = null,
    /** Seconds left of a wake reported by a service connect (when no bundled wake runs). */
    val wakeRemainingSeconds: Int? = null,
    /** A service on it wakes it automatically when it connects (the server's wake rule). */
    val autoWake: Boolean = false,
) {
    val canWake: Boolean get() = !mac.isNullOrBlank()
    val loginSystems: List<String> get() = services.filter { it.loginRejected }.map { it.system }
    /** Media services first: their connect wakes and reconnects the whole machine. */
    val mediaSystems: List<String> get() = services.map { it.system }.filter { it in MEDIA_SYSTEMS }
}

/** What the header icon shows; ordered by urgency. */
enum class NetworkAttention { NONE, OFFLINE, BUSY, PROBLEM, NO_NETWORK }

data class ConnectivityOverview(
    val network: NetworkStatus = NetworkStatus(),
    val vpn: VpnStatus = VpnStatus(),
    val servers: List<ServerStatus> = emptyList(),
) {
    val attention: NetworkAttention = when {
        network.transport == NetworkTransport.NONE -> NetworkAttention.NO_NETWORK
        (vpn.used && (vpn.phase == VpnPhase.FAILED || vpn.phase == VpnPhase.NOT_SET_UP)) ||
            servers.any { it.phase == ServerPhase.PROBLEM } -> NetworkAttention.PROBLEM
        (vpn.used && vpn.phase == VpnPhase.CONNECTING) ||
            servers.any { it.phase == ServerPhase.WAKING || it.phase == ServerPhase.STARTING } -> NetworkAttention.BUSY
        servers.any { it.phase in OFFLINE_PHASES } -> NetworkAttention.OFFLINE
        else -> NetworkAttention.NONE
    }
}

internal val MEDIA_SYSTEMS = listOf("plex", "jellyfin", "emby", "tvheadend")
/** The live state of one source's service (plex, jellyfin, emby, tvheadend, romm ...); null when it is not tracked. */
internal fun ConnectivityOverview.servicePhase(system: String): ServerPhase? =
    servers.firstNotNullOfOrNull { server -> server.services.firstOrNull { it.system == system }?.phase }
        ?.takeUnless { it == ServerPhase.UNKNOWN }

/** The one word for a server state, shared by the network panel and the settings lists. */
internal fun ServerPhase.labelRes(): Int = when (this) {
    ServerPhase.READY -> com.ambient.tv.R.string.network_server_ready
    ServerPhase.CHECKING -> com.ambient.tv.R.string.network_server_checking
    ServerPhase.WAKING -> com.ambient.tv.R.string.network_server_waking
    ServerPhase.STARTING -> com.ambient.tv.R.string.network_server_starting
    ServerPhase.ASLEEP -> com.ambient.tv.R.string.network_server_asleep
    ServerPhase.OFFLINE -> com.ambient.tv.R.string.network_server_offline
    ServerPhase.HOME_ONLY -> com.ambient.tv.R.string.network_server_home_only
    ServerPhase.WAITING_VPN -> com.ambient.tv.R.string.network_server_waiting_vpn
    ServerPhase.PROBLEM -> com.ambient.tv.R.string.network_server_problem
    ServerPhase.UNKNOWN -> com.ambient.tv.R.string.network_server_unknown
}

/**
 * Reachable servers out of all, for the one-line summary of the network panel; null when the
 * line would say nothing new (no server, or a single one whose row already names its state).
 */
internal fun ConnectivityOverview.serverSummary(): Pair<Int, Int>? {
    val ready = servers.count { it.phase == ServerPhase.READY }
    return when {
        servers.isEmpty() -> null
        servers.size == 1 && ready == 0 -> null
        else -> ready to servers.size
    }
}

internal val OFFLINE_PHASES = setOf(ServerPhase.ASLEEP, ServerPhase.OFFLINE, ServerPhase.HOME_ONLY, ServerPhase.WAITING_VPN)

/** Everything [buildConnectivityOverview] needs, gathered without Android types. */
internal data class OverviewInputs(
    val network: NetworkStatus,
    val vpnState: WireGuardRouteState,
    val vpnUsed: Boolean,
    val endpoints: List<HostEndpoint>,
    val health: Map<String, HostHealth>,
    /** Connection state of each configured media service by key (plex, jellyfin, emby, tvheadend). */
    val services: Map<String, ServerConnectionState>,
    val loginRejected: Set<String>,
    val waking: Map<String, MachineWakeProgress>,
    /** Saved Wake-on-LAN MAC by service key. */
    val macs: Map<String, String>,
    /** Normalized lower-case hosts routed through WireGuard. */
    val vpnHosts: Set<String>,
    /** Machines this device cannot reach at all from the current network (home network only). */
    val homeOnly: Set<String>,
    /** Display name by machine key (custom name, else the name a media server reports). */
    val names: Map<String, String>,
    val nowMs: Long,
    /** Service keys whose automatic wake is on. */
    val autoWake: Set<String> = emptySet(),
)

/** Saved profiles of the active server duplicate it; the overview lists each service once. */
private fun overviewSystem(system: String): Boolean =
    system in MEDIA_SYSTEMS || system == "romm" ||
        system.startsWith("files:") || system.startsWith("dlna:") || system.startsWith("moonlight:")

private fun ServerConnectionState.servicePhase(): ServerPhase? = when (this) {
    ServerConnectionState.NotConfigured -> null
    ServerConnectionState.Checking, ServerConnectionState.Connecting -> ServerPhase.CHECKING
    ServerConnectionState.SendingWakePacket -> ServerPhase.WAKING
    is ServerConnectionState.Waking -> if (serviceStarting) ServerPhase.STARTING else ServerPhase.WAKING
    is ServerConnectionState.Online -> ServerPhase.READY
    ServerConnectionState.Offline, ServerConnectionState.WakeTimedOut -> ServerPhase.OFFLINE
    is ServerConnectionState.Error -> if (cause == ServerConnectionFailure.VPN) ServerPhase.WAITING_VPN else ServerPhase.PROBLEM
}

internal fun vpnStatus(state: WireGuardRouteState, used: Boolean): VpnStatus = when (state) {
    WireGuardRouteState.Idle -> VpnStatus(VpnPhase.OFF, used)
    WireGuardRouteState.Connecting -> VpnStatus(VpnPhase.CONNECTING, used)
    WireGuardRouteState.Up -> VpnStatus(VpnPhase.UP, used)
    is WireGuardRouteState.Failed -> VpnStatus(
        if (state.missingConfig) VpnPhase.NOT_SET_UP else VpnPhase.FAILED, used, state.message.takeIf(String::isNotBlank),
    )
}

/** Pure: one state per server from all the evidence the app already collects. */
internal fun buildConnectivityOverview(inputs: OverviewInputs): ConnectivityOverview {
    val vpn = vpnStatus(inputs.vpnState, inputs.vpnUsed)
    val noNetwork = inputs.network.transport == NetworkTransport.NONE
    val byMachine = inputs.endpoints.filter { overviewSystem(it.system) }
        .distinctBy { it.system }
        .groupBy { it.machine }
    val servers = byMachine.map { (machine, endpoints) ->
        val health = inputs.health[machine] ?: HostHealth.UNKNOWN
        val viaVpn = endpoints.any { NetworkEndpointKeys.host(it.host) in inputs.vpnHosts }
        val vpnBlocked = viaVpn && vpn.phase != VpnPhase.UP && vpn.phase != VpnPhase.OFF
        val mac = endpoints.firstNotNullOfOrNull { inputs.macs[it.system]?.takeIf(String::isNotBlank) }
        val wake = inputs.waking[machine]
        val services = endpoints.sortedBy { endpoint ->
            MEDIA_SYSTEMS.indexOf(endpoint.system).let { if (it < 0) MEDIA_SYSTEMS.size else it }
        }.map { endpoint ->
            val login = endpoint.system in inputs.loginRejected
            val state = inputs.services[endpoint.system]
            val phase = when {
                login -> ServerPhase.PROBLEM
                state != null -> state.servicePhase() ?: ServerPhase.UNKNOWN
                health == HostHealth.ONLINE -> ServerPhase.READY
                health == HostHealth.OFFLINE -> ServerPhase.OFFLINE
                else -> ServerPhase.UNKNOWN
            }
            val problem = (state as? ServerConnectionState.Error)?.message?.takeIf { phase == ServerPhase.PROBLEM && it.isNotBlank() }
            ServiceStatus(endpoint.system, phase, problem, login)
        }
        val phases = services.map { it.phase }
        val asleepOrOffline = when {
            machine in inputs.homeOnly -> ServerPhase.HOME_ONLY
            mac != null -> ServerPhase.ASLEEP
            else -> ServerPhase.OFFLINE
        }
        val phase = when {
            noNetwork -> ServerPhase.OFFLINE
            wake != null || ServerPhase.WAKING in phases -> ServerPhase.WAKING
            ServerPhase.STARTING in phases -> ServerPhase.STARTING
            health == HostHealth.ONLINE || ServerPhase.READY in phases ->
                if (ServerPhase.PROBLEM in phases) ServerPhase.PROBLEM else ServerPhase.READY
            ServerPhase.WAITING_VPN in phases || (vpnBlocked && health != HostHealth.ONLINE) -> ServerPhase.WAITING_VPN
            ServerPhase.CHECKING in phases -> ServerPhase.CHECKING
            health == HostHealth.OFFLINE || ServerPhase.OFFLINE in phases -> asleepOrOffline
            ServerPhase.PROBLEM in phases -> ServerPhase.PROBLEM
            else -> ServerPhase.UNKNOWN
        }
        // A service that only follows its machine shows the machine's word (Asleep, not Offline).
        val settled = services.map { service ->
            if (service.phase == ServerPhase.OFFLINE && phase in OFFLINE_PHASES) service.copy(phase = phase) else service
        }
        val remaining = if (wake == null) inputs.services.filterKeys { key -> endpoints.any { it.system == key } }
            .values.filterIsInstance<ServerConnectionState.Waking>()
            .filter { it.totalSeconds > 0 }
            .maxOfOrNull { (it.totalSeconds - it.elapsedSeconds).coerceAtLeast(0) }
        else ((wake.startedAtMs + wake.budgetMs - inputs.nowMs).coerceAtLeast(0L) / 1000).toInt()
        val first = endpoints.first()
        ServerStatus(
            machine = machine,
            name = inputs.names[machine]?.takeIf(String::isNotBlank) ?: first.host,
            host = first.host,
            mac = mac,
            phase = phase,
            services = settled,
            viaVpn = viaVpn,
            wake = wake,
            wakeRemainingSeconds = remaining,
            autoWake = endpoints.any { it.system in inputs.autoWake },
        )
    }.sortedWith(compareBy<ServerStatus> { serverUrgency(it.phase) }.thenBy { it.name.lowercase() })
    return ConnectivityOverview(inputs.network, vpn, servers)
}

/** Problems first in the panel: what needs an action stands on top. */
private fun serverUrgency(phase: ServerPhase): Int = when (phase) {
    ServerPhase.PROBLEM -> 0
    ServerPhase.WAITING_VPN -> 1
    ServerPhase.WAKING, ServerPhase.STARTING -> 2
    ServerPhase.ASLEEP, ServerPhase.OFFLINE, ServerPhase.HOME_ONLY -> 3
    ServerPhase.CHECKING -> 4
    ServerPhase.UNKNOWN -> 5
    ServerPhase.READY -> 6
}

/** Host comparison shared by the overview and its tests. */
internal object NetworkEndpointKeys {
    fun host(value: String): String =
        com.ambient.tv.network.NetworkEndpoint.normalizeHost(value).lowercase().trimEnd('.')
}

/** The latest overview for every screen; updated by [ConnectivityOverviewSource]. */
object NetworkOverview {
    private val mutable = MutableStateFlow(ConnectivityOverview())
    val state: StateFlow<ConnectivityOverview> = mutable.asStateFlow()
    internal fun publish(overview: ConnectivityOverview) { mutable.value = overview }
}

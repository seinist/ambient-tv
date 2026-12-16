package com.ambient.tv.wol

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import com.ambient.tv.R
import com.ambient.tv.notifications.*
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.network.NetworkEndpoint
import com.ambient.tv.vpn.WireGuardRouteController
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WolManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val wireGuardRoute: WireGuardRouteController,
) {

    private val burstCoalescer = WakeBurstCoalescer()
    private val wakeState = context.getSharedPreferences(WAKE_STATE_PREFS, Context.MODE_PRIVATE)

    init {
        // The app restarts itself (e.g. to activate a system library) while a wake may still run:
        // the new process must still know that the machine was just woken, or its services that
        // are still starting (503, refused) count as unreachable (log 2026-12-16).
        restoreLastWakeBurst(wakeState.getLong(KEY_LAST_WAKE_BURST_AT, 0L), System.currentTimeMillis())
    }
    /** Follow-up bursts outlive the caller's wait loop; they are tiny and end on their own. */
    private val followUps = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Pending follow-up bursts per NIC, so an answering machine stops them at once. */
    private val followUpJobs = java.util.concurrent.ConcurrentHashMap<String, MutableSet<Job>>()

    /**
     * The machine with this NIC answered: drop its pending follow-up bursts. Without this they
     * kept going for ~20 s while a sibling service (same machine) was still starting, so a server
     * that was already on still received magic packets.
     */
    fun machineAnswered(macAddress: String?) {
        val key = macAddress?.let(::canonicalWolMacKey) ?: return
        followUpJobs.remove(key)?.forEach { it.cancel() }
    }

    /**
     * Sends one reliable WOL burst per physical NIC. The MAC address is canonicalized before
     * coalescing, so the same NIC entered for Plex, Jellyfin and TVHeadend is woken only once.
     *
     * If several enabled systems with the same MAC use WireGuard, their wake targets are merged
     * into this one burst. This keeps per-system split routing intact without issuing duplicate
     * wake cycles for the same physical machine.
     */
    suspend fun sendWakeBurst(
        macAddress: String,
        broadcastAddress: String = "255.255.255.255",
        port: Int = 9,
        packetCount: Int = DEFAULT_PACKET_COUNT,
        packetDelayMs: Long = DEFAULT_PACKET_DELAY_MS,
        coalesceWindowMs: Long = DEFAULT_COALESCE_WINDOW_MS,
        wireGuardHost: String? = null,
        network: android.net.Network? = null,
        routeAlive: () -> Boolean = { true },
        retry: Boolean = false,
        /** The server's address: a private IP outside every local network is not woken at all. */
        targetHost: String? = null,
    ): Result<Unit> {
        val macKey = canonicalWolMacKey(macAddress)
            ?: return Result.failure(IllegalArgumentException(context.getString(com.ambient.tv.R.string.wol_invalid_mac, macAddress)))
        val macBytes = macKey.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val wireGuardHosts = if (network != null) listOfNotNull(wireGuardHost) else matchingWireGuardHosts(macKey, wireGuardHost)
        val initiatingJob = currentCoroutineContext()[Job]
        // Delayed bursts belong to the wake attempt, not the process lifetime. Cancelling the
        // shared connect (or finishing it) must also stop its scheduled Magic Packets.
        val wakeStillActive = { (initiatingJob?.isActive != false) && routeAlive() }

        // Check before coalescing too: an earlier successful wake says nothing about today's route.
        if (!withContext(Dispatchers.IO) { wakeNetworkAvailable(network, wireGuardHosts, wakeStillActive) }) {
            WolSendLog.shared.record(macKey, sent = false)
            return Result.failure(networkUnavailable(macAddress))
        }
        targetHost?.let(NetworkEndpoint::extractHost)?.trim()?.takeIf { it.isNotBlank() }?.let { host ->
            if (!canReachLocally(host, broadcastAddress, wireGuardHosts, network))
                return Result.failure(notOnLocalNetwork(host))
        }
        lastWakeBurstAtMs = System.currentTimeMillis()
        wakeState.edit().putLong(KEY_LAST_WAKE_BURST_AT, lastWakeBurstAtMs).apply()

        val burst: suspend () -> Result<Unit> = {
            sendMagicPacketBurst(
                macBytes = macBytes,
                displayMacAddress = macAddress,
                broadcastAddress = broadcastAddress,
                port = port,
                packetCount = packetCount,
                packetDelayMs = packetDelayMs,
                wireGuardHosts = wireGuardHosts,
                network = network, routeAlive = wakeStillActive,
            )
        }
        val cycle: suspend () -> Result<Unit> = {
            burst().also { sent ->
                WolSendLog.shared.record(macKey, sent.isSuccess)
                // Diagnose wakes from a log export (log 2026-12-13 had no trace of the wake at all).
                com.ambient.tv.diagnostics.DiagnosticLog.info("wol", "magic packets for ${macKey.takeLast(4)}: " +
                    (if (sent.isSuccess) "sent" else "failed (${sent.exceptionOrNull()?.message})") +
                    (if (wireGuardHosts.isNotEmpty()) " via WireGuard" else "") + (if (retry) " (retry)" else ""))
                // UDP has no delivery guarantee (a congested tunnel, a NIC still settling into
                // standby): repeat the burst while callers wait, once per wake cycle and NIC.
                if (sent.isSuccess) {
                    val job = followUps.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        FOLLOW_UP_DELAYS_MS.forEach { wait ->
                            delay(wait)
                            if (!wakeStillActive() || burst().isFailure) return@launch
                        }
                    }
                    val jobs = followUpJobs.computeIfAbsent(macKey) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
                    jobs += job
                    job.invokeOnCompletion { jobs -= job }
                    job.start()
                }
            }
        }
        // A retry follows a full wait window without an answer, so it bypasses coalescing: it must
        // reach the NIC even if another system's first burst for that machine is still recent.
        val result = if (retry) cycle().map { WakeBurstOutcome.SENT }
        else burstCoalescer.run(if (network == null) macKey else "$macKey:$network:$broadcastAddress:$port", coalesceWindowMs, cycle)
        result.onSuccess { outcome ->
            if (outcome == WakeBurstOutcome.COALESCED) {
                Timber.d("WOL burst for $macAddress shared with a recent wake request for the same NIC")
            }
        }
        return result.map { }
    }

    /** LAN needs no Internet validation: an isolated Ethernet/Wi-Fi network can still wake a NAS. */
    @Suppress("DEPRECATION")
    private fun wakeNetworkAvailable(network: Network?, hosts: List<String>, alive: () -> Boolean): Boolean {
        if (!alive()) return false
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return (network?.let { listOf(it) } ?: connectivity.allNetworks.toList()).any { candidate ->
            val caps = connectivity.getNetworkCapabilities(candidate) ?: return@any false
            val links = connectivity.getLinkProperties(candidate) ?: return@any false
            if (links.linkAddresses.none { it.address is Inet4Address && !it.address.isLoopbackAddress }) return@any false
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                wireGuardRoute.ownsCompanionNetwork(links) && hosts.any { wireGuardRoute.wakeTargets(it).isNotEmpty() }
            } else {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }
        }
    }

    /**
     * False only when [host] is a private IPv4 address that none of this device's local networks
     * contains and no WireGuard wake target or directed broadcast covers it (see
     * [wolLocalBroadcastCanReach]): a Magic Packet from here cannot arrive.
     */
    suspend fun canReachLocally(
        host: String?,
        broadcastAddress: String = "255.255.255.255",
        wireGuardHosts: List<String> = emptyList(),
        network: Network? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        wolLocalBroadcastCanReach(
            host = host?.let(NetworkEndpoint::extractHost)?.trim(),
            broadcastAddress = broadcastAddress,
            hasWireGuardTarget = wireGuardHosts.any { wireGuardRoute.wakeTargets(it).isNotEmpty() },
            localSubnets = localIpv4Subnets(network),
        )
    }

    /**
     * Whether a Magic Packet for [macAddress] can leave this device toward [targetHost] right
     * now: a Wi-Fi/Ethernet network (or an active WireGuard wake route) exists, and a private
     * server lies in one of the local networks. On mobile data without a tunnel this is false,
     * so no wake countdown starts for a packet that cannot be sent. With [report] the reason is
     * posted as the usual WOL notice.
     */
    suspend fun wakePossible(
        macAddress: String?,
        targetHost: String?,
        wireGuardHost: String? = null,
        broadcastAddress: String = "255.255.255.255",
        report: Boolean = false,
    ): Boolean {
        val macKey = macAddress?.let(::canonicalWolMacKey) ?: return false
        val wireGuardHosts = matchingWireGuardHosts(macKey, wireGuardHost)
        if (!withContext(Dispatchers.IO) { wakeNetworkAvailable(null, wireGuardHosts) { true } }) {
            if (report) networkUnavailable(macAddress)
            return false
        }
        val host = targetHost?.let(NetworkEndpoint::extractHost)?.trim()?.takeIf { it.isNotBlank() } ?: return true
        if (!canReachLocally(host, broadcastAddress, wireGuardHosts)) {
            if (report) notOnLocalNetwork(host)
            return false
        }
        return true
    }

    /**
     * A private server outside every local network of this device, without a WireGuard route:
     * nothing (no connection, no wake) can reach it from here, e.g. on mobile data.
     */
    suspend fun serverUnreachableFromHere(host: String?, wireGuardHost: String? = null): Boolean {
        val target = host?.let(NetworkEndpoint::extractHost)?.trim()?.takeIf { it.isNotBlank() } ?: return false
        if (privateIpv4Bytes(target) == null) return false
        // Another VPN app (e.g. the WireGuard app to the home router) may route the home network:
        // then the server is reachable and only a connection attempt can say otherwise.
        if (withContext(Dispatchers.IO) { routedByOtherVpn(target) }) return false
        return !canReachLocally(target, wireGuardHosts = listOfNotNull(wireGuardHost))
    }

    /** A VPN network that is not Ambient TV's own tunnel has a route to [host]. */
    @Suppress("DEPRECATION")
    private fun routedByOtherVpn(host: String): Boolean {
        val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return connectivity.allNetworks.any { candidate ->
            val caps = connectivity.getNetworkCapabilities(candidate) ?: return@any false
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@any false
            val links = connectivity.getLinkProperties(candidate) ?: return@any false
            // A full tunnel (0.0.0.0/0, e.g. to the home router) counts as well: probing decides.
            !wireGuardRoute.ownsCompanionNetwork(links) && links.routes.any { route -> route.matches(address) }
        }
    }

    /** IPv4 addresses with prefix of this device's Wi-Fi/Ethernet networks (or [network]). */
    @Suppress("DEPRECATION")
    private fun localIpv4Subnets(network: Network?): List<Pair<ByteArray, Int>> {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        return (network?.let { listOf(it) } ?: connectivity.allNetworks.toList()).flatMap { candidate ->
            val caps = connectivity.getNetworkCapabilities(candidate) ?: return@flatMap emptyList()
            if (network == null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@flatMap emptyList()
            connectivity.getLinkProperties(candidate)?.linkAddresses.orEmpty()
                .filter { it.address is Inet4Address && !it.address.isLoopbackAddress }
                .map { it.address.address to it.prefixLength }
        }
    }

    private fun notOnLocalNetwork(host: String): WolNotOnLocalNetworkException {
        AppNotifications.post(AppNotice(
            key = "wol-not-local:$host",
            message = R.string.wol_not_local_network,
            subject = host,
            args = listOf(host),
            phase = NoticePhase.ERROR,
            kind = NoticeKind.WAKE,
        ))
        return WolNotOnLocalNetworkException(host)
    }

    private fun networkUnavailable(mac: String): IllegalStateException {
        AppNotifications.post(AppNotice(
            key = "wol-network:${canonicalWolMacKey(mac)}",
            message = R.string.wol_network_unavailable,
            subject = mac,
            phase = NoticePhase.ERROR,
            kind = NoticeKind.WAKE,
        ))
        return IllegalStateException(context.getString(R.string.wol_network_unavailable))
    }

    private fun matchingWireGuardHosts(macKey: String, requestedHost: String?): List<String> = buildList {
        requestedHost?.let(::add)

        if (preferences.wireGuardPlexEnabled && canonicalWolMacKey(preferences.macAddress) == macKey) {
            add(preferences.host)
        }
        if (preferences.wireGuardJellyfinEnabled && canonicalWolMacKey(preferences.jellyfinMacAddress) == macKey) {
            add(preferences.jellyfinHost)
        }
        if (preferences.wireGuardEmbyEnabled && canonicalWolMacKey(preferences.embyMacAddress) == macKey) {
            add(preferences.embyHost)
        }
        if (preferences.wireGuardTvheadendEnabled && canonicalWolMacKey(preferences.tvheadendMacAddress) == macKey) {
            add(preferences.tvheadendHost)
        }
        preferences.fileSources.forEach { source ->
            if (source.wireGuard && source.kind != "local" &&
                canonicalWolMacKey(source.wolMac) == macKey &&
                source.host.isNotBlank()
            ) {
                add(source.host)
            }
        }
    }.map(NetworkEndpoint::extractHost)
        .map(String::trim)
        .filter(String::isNotBlank)
        .distinctBy { it.lowercase() }

    /** Prefer the actual LAN for IPv4 broadcasts. The default route on a phone may be
     * cellular (or VPN) even while Wi-Fi is connected and the server lives on that LAN. */
    @Suppress("DEPRECATION") // getAllNetworks is the synchronous snapshot of non-default networks.
    private fun preferredLanNetwork(): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return cm.allNetworks.mapNotNull { candidate ->
            val caps = cm.getNetworkCapabilities(candidate) ?: return@mapNotNull null
            val links = cm.getLinkProperties(candidate) ?: return@mapNotNull null
            if (links.linkAddresses.none { it.address is Inet4Address && !it.address.isLoopbackAddress })
                return@mapNotNull null
            val priority = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
                else -> return@mapNotNull null
            }
            priority to candidate
        }.minByOrNull { it.first }?.second
    }

    private suspend fun sendMagicPacketBurst(
        macBytes: ByteArray,
        displayMacAddress: String,
        broadcastAddress: String,
        port: Int,
        packetCount: Int,
        packetDelayMs: Long,
        wireGuardHosts: List<String>,
        network: android.net.Network?,
        routeAlive: () -> Boolean,
    ): Result<Unit> {
        require(packetCount > 0) { "packetCount must be positive" }
        require(packetDelayMs >= 0) { "packetDelayMs must not be negative" }
        return try {
            val sentPackets = withContext(Dispatchers.IO) {
                val packet = ByteArray(6 + 16 * 6)
                for (i in 0 until 6) packet[i] = 0xFF.toByte()
                for (i in 0 until 16) System.arraycopy(macBytes, 0, packet, 6 + i * 6, 6)

                val extras = wireGuardHosts
                    .flatMap(wireGuardRoute::wakeTargets)
                    .distinctBy { it.lowercase() }
                val targets = (listOf(broadcastAddress) + extras)
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .distinctBy { it.lowercase() }

                val lanNetwork = if (network == null) preferredLanNetwork() else null
                var sentPackets = 0
                var firstError: Throwable? = null
                repeat(packetCount) { index ->
                    if (!wakeNetworkAvailable(network, wireGuardHosts, routeAlive)) throw networkUnavailable(displayMacAddress)
                    targets.forEach { target ->
                        runCatching {
                            DatagramSocket().use { socket ->
                                if (!wakeNetworkAvailable(network, wireGuardHosts, routeAlive)) throw networkUnavailable(displayMacAddress)
                                // The local broadcast uses Ethernet/Wi-Fi, never the phone's
                                // cellular default. VPN wake targets still use Android's VPN routes.
                                (network ?: lanNetwork.takeIf { target == broadcastAddress })?.bindSocket(socket)
                                socket.broadcast = true
                                socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName(target), port))
                            }
                        }.onSuccess {
                            sentPackets++
                        }.onFailure { error ->
                            if (firstError == null) firstError = error
                        }
                    }
                    if (index < packetCount - 1) delay(packetDelayMs)
                }
                if (sentPackets == 0) throw firstError ?: IllegalStateException("No WOL packet was sent")
                sentPackets
            }
            Timber.d("WOL burst ($sentPackets sends across one wake cycle) sent to $displayMacAddress via $broadcastAddress:$port")
            Result.success(Unit)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            if (wolSendBlockedBySystem(error)) {
                // EPERM: Android's network firewall blocks this app (standby, Doze, background
                // restriction), e.g. while the TV is off. Not a fault of the target or the packet.
                Timber.i("WOL burst not sent: Android blocks network access for the app right now (%s)", error.message)
            } else Timber.w(error, "Failed to send WOL burst")
            Result.failure(error)
        }
    }

    companion object {
        /** Last wake burst for any system; servers answer 401 or 503 while they start up. */
        @Volatile var lastWakeBurstAtMs: Long = 0L
            internal set
        private const val WAKE_STATE_PREFS = "ambient_wol_state"
        private const val KEY_LAST_WAKE_BURST_AT = "last_wake_burst_at"

        /** A wake sent by an earlier process of this app, still recent enough to explain a starting service. */
        internal fun restoreLastWakeBurst(storedAtMs: Long, nowMs: Long) {
            if (storedAtMs <= 0L || storedAtMs > nowMs) return
            if (nowMs - storedAtMs >= com.ambient.tv.server.RECENT_WAKE_MS) return
            if (storedAtMs > lastWakeBurstAtMs) lastWakeBurstAtMs = storedAtMs
        }
        private const val DEFAULT_PACKET_COUNT = 3
        private const val DEFAULT_PACKET_DELAY_MS = 200L
        // Share overlapping requests, but let a later explicit retry send a fresh burst.
        private const val DEFAULT_COALESCE_WINDOW_MS = 5_000L
        private val FOLLOW_UP_DELAYS_MS = listOf(8_000L, 12_000L)
    }
}

/** sendto() EPERM: the system firewall rejected the app's packet, not the network or the host. */
internal fun wolSendBlockedBySystem(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(6).any { cause ->
        cause is java.io.IOException && cause.message?.contains("EPERM") == true
    }

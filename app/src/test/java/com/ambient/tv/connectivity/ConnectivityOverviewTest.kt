package com.ambient.tv.connectivity

import com.ambient.tv.domain.model.PlexServerIdentity
import com.ambient.tv.server.ServerConnectionFailure
import com.ambient.tv.server.ServerConnectionState
import com.ambient.tv.vpn.WireGuardRouteState
import com.ambient.tv.wol.MachineWakeProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectivityOverviewTest {
    private val machine = "mac:aabbccddeeff"
    private val endpoints = listOf(
        HostEndpoint("plex", "192.168.1.10", 32400, machine),
        HostEndpoint("jellyfin", "192.168.1.10", 8096, machine),
        HostEndpoint("tvheadend", "192.168.1.10", 9981, machine),
        HostEndpoint("files:nas", "192.168.1.10", 2049, machine),
        // A saved Live TV profile of the active Plex server is not listed twice.
        HostEndpoint("plex:profile", "192.168.1.10", 32400, machine),
        HostEndpoint("moonlight:pc", "192.168.1.20", 47989, "host:192.168.1.20"),
    )
    private val online = ServerConnectionState.Online(PlexServerIdentity(machineIdentifier = null, version = null, claimed = false))

    private fun inputs(
        health: Map<String, HostHealth> = emptyMap(),
        services: Map<String, ServerConnectionState> = emptyMap(),
        waking: Map<String, MachineWakeProgress> = emptyMap(),
        network: NetworkStatus = NetworkStatus(NetworkTransport.WIFI, internet = true),
        vpnState: WireGuardRouteState = WireGuardRouteState.Idle,
        vpnUsed: Boolean = false,
        vpnHosts: Set<String> = emptySet(),
        loginRejected: Set<String> = emptySet(),
        homeOnly: Set<String> = emptySet(),
    ) = OverviewInputs(
        network = network, vpnState = vpnState, vpnUsed = vpnUsed, endpoints = endpoints, health = health,
        services = services, loginRejected = loginRejected, waking = waking,
        macs = mapOf("plex" to "AA:BB:CC:DD:EE:FF"), vpnHosts = vpnHosts, homeOnly = homeOnly,
        names = mapOf(machine to "Heimserver"), nowMs = 1_000_000L,
    )

    private fun ConnectivityOverview.home() = servers.single { it.machine == machine }

    @Test
    fun `one row per machine with every service once, named by its server`() {
        val overview = buildConnectivityOverview(inputs(health = mapOf(machine to HostHealth.ONLINE),
            services = mapOf("plex" to online, "jellyfin" to online, "tvheadend" to online)))
        assertEquals(2, overview.servers.size)
        val home = overview.home()
        assertEquals("Heimserver", home.name)
        assertEquals(listOf("plex", "jellyfin", "tvheadend", "files:nas"), home.services.map { it.system })
        assertEquals(ServerPhase.READY, home.phase)
        assertEquals(NetworkAttention.NONE, buildConnectivityOverview(inputs(
            health = mapOf(machine to HostHealth.ONLINE, "host:192.168.1.20" to HostHealth.ONLINE),
            services = mapOf("plex" to online))).attention)
    }

    @Test
    fun `a sleeping machine with a MAC is asleep for all its services`() {
        val overview = buildConnectivityOverview(inputs(health = mapOf(machine to HostHealth.OFFLINE),
            services = mapOf("plex" to ServerConnectionState.WakeTimedOut, "jellyfin" to ServerConnectionState.Offline)))
        val home = overview.home()
        assertEquals(ServerPhase.ASLEEP, home.phase)
        assertTrue(home.services.all { it.phase == ServerPhase.ASLEEP })
        assertTrue(home.canWake)
        assertEquals(NetworkAttention.OFFLINE, overview.attention)
    }

    @Test
    fun `a bundled wake shows the machine waking with its remaining time`() {
        val wake = MachineWakeProgress(machine, startedAtMs = 1_000_000L - 20_000L, budgetMs = 180_000L, packetsSent = 1, packets = 3)
        val overview = buildConnectivityOverview(inputs(health = mapOf(machine to HostHealth.OFFLINE),
            services = mapOf("plex" to ServerConnectionState.Offline), waking = mapOf(machine to wake)))
        assertEquals(ServerPhase.WAKING, overview.home().phase)
        assertEquals(160, overview.home().wakeRemainingSeconds)
        assertEquals(NetworkAttention.BUSY, overview.attention)
    }

    @Test
    fun `a rejected sign-in is a problem of an otherwise reachable server`() {
        val overview = buildConnectivityOverview(inputs(health = mapOf(machine to HostHealth.ONLINE),
            services = mapOf("plex" to online, "jellyfin" to ServerConnectionState.Error("401")),
            loginRejected = setOf("jellyfin")))
        val home = overview.home()
        assertEquals(ServerPhase.PROBLEM, home.phase)
        assertEquals(listOf("jellyfin"), home.loginSystems)
        assertEquals(NetworkAttention.PROBLEM, overview.attention)
    }

    @Test
    fun `a failed tunnel makes its servers wait for the VPN instead of looking dead`() {
        val overview = buildConnectivityOverview(inputs(
            services = mapOf("plex" to ServerConnectionState.Error("handshake", ServerConnectionFailure.VPN)),
            vpnState = WireGuardRouteState.Failed("handshake"), vpnUsed = true, vpnHosts = setOf("192.168.1.10")))
        assertEquals(ServerPhase.WAITING_VPN, overview.home().phase)
        assertTrue(overview.home().viaVpn)
        assertEquals(VpnPhase.FAILED, overview.vpn.phase)
        assertEquals(NetworkAttention.PROBLEM, overview.attention)
    }

    @Test
    fun `a missing VPN setup is reported as not set up`() {
        val overview = buildConnectivityOverview(inputs(
            vpnState = WireGuardRouteState.Failed("missing", missingConfig = true), vpnUsed = true))
        assertEquals(VpnPhase.NOT_SET_UP, overview.vpn.phase)
    }

    @Test
    fun `outside the home network a server is only reachable at home, without network it is offline`() {
        val away = buildConnectivityOverview(inputs(health = mapOf(machine to HostHealth.OFFLINE),
            services = mapOf("plex" to ServerConnectionState.Offline), homeOnly = setOf(machine)))
        assertEquals(ServerPhase.HOME_ONLY, away.home().phase)
        val none = buildConnectivityOverview(inputs(network = NetworkStatus(NetworkTransport.NONE, internet = false),
            services = mapOf("plex" to online)))
        assertEquals(ServerPhase.OFFLINE, none.home().phase)
        assertEquals(NetworkAttention.NO_NETWORK, none.attention)
    }

    @Test
    fun `a server wakes automatically when one of its services does`() {
        val base = inputs(health = mapOf(machine to HostHealth.ONLINE))
        assertFalse(buildConnectivityOverview(base).home().autoWake)
        assertTrue(buildConnectivityOverview(base.copy(autoWake = setOf("tvheadend"))).home().autoWake)
    }

    @Test
    fun `problems are listed before ready servers`() {
        val overview = buildConnectivityOverview(inputs(
            health = mapOf(machine to HostHealth.OFFLINE, "host:192.168.1.20" to HostHealth.ONLINE),
            services = mapOf("plex" to ServerConnectionState.Offline)))
        assertEquals(machine, overview.servers.first().machine)
        assertFalse(overview.servers.last().phase == ServerPhase.ASLEEP)
    }

    @Test
    fun serverSummaryCountsReachableServersAndStaysSilentWhenARowSaysItAll() {
        fun server(id: String, phase: ServerPhase) =
            ServerStatus(machine = id, name = id, host = id, mac = null, phase = phase, services = emptyList(), viaVpn = false)
        org.junit.Assert.assertNull(ConnectivityOverview().serverSummary())
        org.junit.Assert.assertNull(ConnectivityOverview(servers = listOf(server("a", ServerPhase.ASLEEP))).serverSummary())
        assertEquals(1 to 1, ConnectivityOverview(servers = listOf(server("a", ServerPhase.READY))).serverSummary())
        assertEquals(1 to 3, ConnectivityOverview(servers = listOf(server("a", ServerPhase.READY),
            server("b", ServerPhase.OFFLINE), server("c", ServerPhase.WAKING))).serverSummary())
    }

    @Test
    fun servicePhaseFindsATrackedSourceAndIgnoresUnknownOnes() {
        val overview = ConnectivityOverview(servers = listOf(ServerStatus(machine = "nas", name = "NAS", host = "nas", mac = null,
            phase = ServerPhase.READY, viaVpn = false, services = listOf(
                ServiceStatus("plex", ServerPhase.READY), ServiceStatus("emby", ServerPhase.OFFLINE), ServiceStatus("romm", ServerPhase.UNKNOWN)))))
        assertEquals(ServerPhase.READY, overview.servicePhase("plex"))
        assertEquals(ServerPhase.OFFLINE, overview.servicePhase("emby"))
        org.junit.Assert.assertNull(overview.servicePhase("romm"))
        org.junit.Assert.assertNull(overview.servicePhase("jellyfin"))
    }
}

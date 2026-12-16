package com.ambient.tv.notifications

import com.ambient.tv.connectivity.HostHealth
import com.ambient.tv.server.ServerConnectionState
import com.ambient.tv.server.ServerConnectionFailure
import com.ambient.tv.vpn.WireGuardRouteState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionNotificationsRulesTest {
    @Test
    fun onlyTypedVpnFailuresAreBlockedEvenWhenErrorTextMentionsVpn() {
        assertEquals(ConnectivityDependency.VPN, connectionDependency(
            ServerConnectionState.Error("Could not connect", ServerConnectionFailure.VPN),
            true, WireGuardRouteState.Failed("Could not connect"),
        ))
        assertEquals(null, connectionDependency(
            ServerConnectionState.Error("The server named VPN rejected this login"),
            true, WireGuardRouteState.Failed("Could not connect"),
        ))
        assertEquals(null, connectionDependency(ServerConnectionState.Offline, false, WireGuardRouteState.Connecting))
    }

    @Test
    fun connectingVpnBlocksOnlyItsPendingServices() {
        assertEquals(ConnectivityDependency.VPN, connectionDependency(ServerConnectionState.Checking, true, WireGuardRouteState.Connecting))
        assertEquals(null, connectionDependency(ServerConnectionState.Checking, false, WireGuardRouteState.Connecting))
        assertEquals(null, connectionDependency(ServerConnectionState.Error("Login failed"), true, WireGuardRouteState.Connecting))
    }

    @Test
    fun serviceStartingIsNoLongerAMachineWake() {
        assertTrue(isMachineWaking(ServerConnectionState.SendingWakePacket))
        assertTrue(isMachineWaking(ServerConnectionState.Waking(5, 60)))
        assertFalse(isMachineWaking(ServerConnectionState.Waking(5, 60, serviceStarting = true)))
        assertFalse(isMachineWaking(ServerConnectionState.Connecting))
    }

    @Test
    fun onlyTransitionsToOnlineCount() {
        val previous = mapOf("a" to HostHealth.OFFLINE, "b" to HostHealth.ONLINE, "c" to HostHealth.UNKNOWN)
        val current = mapOf("a" to HostHealth.ONLINE, "b" to HostHealth.ONLINE, "c" to HostHealth.OFFLINE, "d" to HostHealth.ONLINE)
        assertEquals(setOf("a", "d"), machinesNowOnline(previous, current).toSet())
    }

    @Test
    fun eachFailedServiceKeepsItsOwnReason() {
        assertEquals(null, groupedFailureReason(emptyList()))
        assertEquals("HTTP 503", groupedFailureReason(listOf("Jellyfin" to "HTTP 503", "Emby" to "HTTP 503")))
        // Log 2026-12-16: Jellyfin's 503 was shown as the reason for TVHeadend too.
        assertEquals("Jellyfin: HTTP 503 · TVHeadend: no connection",
            groupedFailureReason(listOf("Jellyfin" to "HTTP 503", "TVHeadend" to "no connection")))
    }

    @Test
    fun aMachineErrorRowNamesOnlyItsFailedServices() {
        fun entry(id: Long, notice: AppNotice) = NoticeEntry(id, notice, id, id, id)
        val rows = connectivityRows(listOf(
            entry(1, AppNotice("wake:mac:a", 0, systems = listOf("plex", "jellyfin", "tvheadend"),
                phase = NoticePhase.SUCCESS, kind = NoticeKind.WAKE, machine = "mac:a")),
            entry(2, AppNotice("connection:mac:a", 0, systems = listOf("jellyfin"),
                phase = NoticePhase.ERROR, kind = NoticeKind.CONNECTION, machine = "mac:a")),
        ))
        assertEquals(listOf("jellyfin"), rows.single().notice.systems)
        assertEquals(NoticePhase.ERROR, rows.single().notice.phase)
    }
}

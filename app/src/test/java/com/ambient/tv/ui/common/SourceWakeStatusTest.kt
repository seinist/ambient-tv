package com.ambient.tv.ui.common

import com.ambient.tv.connectivity.ConnectivityOverview
import com.ambient.tv.connectivity.ServerPhase
import com.ambient.tv.connectivity.ServerStatus
import com.ambient.tv.connectivity.ServiceStatus
import com.ambient.tv.wol.MachineWakeProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceWakeStatusTest {
    private fun server(phase: ServerPhase, plex: ServerPhase = phase, wake: MachineWakeProgress? = null,
        remaining: Int? = null, problem: String? = null) = ServerStatus(
        machine = "m1", name = "Mediaserver", host = "10.0.0.2", mac = "aa:bb", phase = phase,
        services = listOf(ServiceStatus("plex", plex, problem), ServiceStatus("files:nas", phase)),
        viaVpn = false, wake = wake, wakeRemainingSeconds = remaining)

    @Test fun wakingServerReportsProgressFromItsBudget() {
        val overview = ConnectivityOverview(servers = listOf(server(ServerPhase.WAKING,
            wake = MachineWakeProgress("m1", startedAtMs = 10_000, budgetMs = 60_000, packetsSent = 2, packets = 3))))
        val status = sourceWakeStatus(overview, listOf("Plex"), nowMs = 30_500)!!
        assertFalse(status.starting)
        assertEquals("plex", status.system)
        assertEquals(2, status.attempt)
        assertEquals(3, status.attempts)
        // 39.5 s left, shown rounded up.
        assertEquals(40, status.remainingSeconds)
        assertNull(sourceWakeStatus(overview, listOf("plex"), nowMs = 200_000)!!.remainingSeconds)
        // Another service of the same machine (NAS) shares the wake.
        assertEquals("files:nas", sourceWakeStatus(overview, listOf("files:nas"), 30_500)!!.system)
    }

    @Test fun serviceWakeWithoutBundledProgressUsesItsRemainingSeconds() {
        val overview = ConnectivityOverview(servers = listOf(server(ServerPhase.WAKING, remaining = 25)))
        val status = sourceWakeStatus(overview, listOf("plex"), 0)!!
        assertEquals(25, status.remainingSeconds)
        assertEquals(0, status.attempts)
    }

    @Test fun startingServiceAfterTheWakeIsNotCancellable() {
        val overview = ConnectivityOverview(servers = listOf(server(ServerPhase.STARTING, plex = ServerPhase.STARTING)))
        val status = sourceWakeStatus(overview, listOf("plex"), 0)!!
        assertTrue(status.starting)
        assertNull(status.remainingSeconds)
        // A service of that machine that already answers is not "starting".
        val ready = ConnectivityOverview(servers = listOf(server(ServerPhase.STARTING, plex = ServerPhase.READY)))
        assertNull(sourceWakeStatus(ready, listOf("plex"), 0))
    }

    @Test fun nothingWhileReadyOfflineOrUnrelated() {
        assertNull(sourceWakeStatus(ConnectivityOverview(servers = listOf(server(ServerPhase.READY))), listOf("plex"), 0))
        assertNull(sourceWakeStatus(ConnectivityOverview(servers = listOf(server(ServerPhase.ASLEEP))), listOf("plex"), 0))
        assertNull(sourceWakeStatus(ConnectivityOverview(servers = listOf(server(ServerPhase.WAKING))), listOf("jellyfin"), 0))
        assertNull(sourceWakeStatus(ConnectivityOverview(servers = listOf(server(ServerPhase.WAKING))), emptyList(), 0))
    }

    @Test fun failureReasonIsTakenFromTheService() {
        val overview = ConnectivityOverview(servers = listOf(server(ServerPhase.ASLEEP, problem = "Keine Antwort nach 3 Weckversuchen")))
        assertEquals("Keine Antwort nach 3 Weckversuchen", sourceProblem(overview, listOf("plex")))
        assertNull(sourceProblem(overview, listOf("jellyfin")))
    }
}

package com.ambient.tv.livetv

import com.ambient.tv.connectivity.ConnectivityOverview
import com.ambient.tv.connectivity.HostHealth
import com.ambient.tv.connectivity.NetworkStatus
import com.ambient.tv.connectivity.NetworkTransport
import com.ambient.tv.connectivity.ServerPhase
import com.ambient.tv.connectivity.ServerStatus
import com.ambient.tv.connectivity.VpnPhase
import com.ambient.tv.connectivity.VpnStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTvHomeOnlyTest {
    private fun overview(phase: ServerPhase) = ConnectivityOverview(
        NetworkStatus(NetworkTransport.CELLULAR, internet = true), VpnStatus(VpnPhase.NOT_SET_UP),
        listOf(ServerStatus("mac:aa", "Server", "192.168.178.34", "aa", phase, emptyList(), viaVpn = false)),
    )

    @Test fun homeOnlyMachineSkipsTheRead() =
        assertTrue(liveTvHomeOnly("mac:aa", HostHealth.UNKNOWN, overview(ServerPhase.HOME_ONLY)))

    @Test fun aMachineThatAnsweredIsReadAnyway() =
        assertFalse(liveTvHomeOnly("mac:aa", HostHealth.ONLINE, overview(ServerPhase.HOME_ONLY)))

    @Test fun otherPhasesAndUnknownMachinesAreRead() {
        assertFalse(liveTvHomeOnly("mac:aa", HostHealth.OFFLINE, overview(ServerPhase.ASLEEP)))
        assertFalse(liveTvHomeOnly(null, HostHealth.UNKNOWN, overview(ServerPhase.HOME_ONLY)))
    }
}

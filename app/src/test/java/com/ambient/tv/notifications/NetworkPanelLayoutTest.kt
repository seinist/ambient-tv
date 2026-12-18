package com.ambient.tv.notifications

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.ambient.tv.R
import com.ambient.tv.connectivity.ConnectivityOverview
import com.ambient.tv.connectivity.NetworkStatus
import com.ambient.tv.connectivity.NetworkTransport
import com.ambient.tv.connectivity.ServerPhase
import com.ambient.tv.connectivity.ServerStatus
import com.ambient.tv.connectivity.ServiceStatus
import com.ambient.tv.connectivity.VpnPhase
import com.ambient.tv.connectivity.VpnStatus
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The network panel lists each server once with one action; details and events live on its page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "de-rDE-w411dp-h891dp-port-mdpi")
class NetworkPanelLayoutTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class FakeControls : NetworkPanelControls {
        val calls = mutableListOf<String>()
        override fun wake(server: ServerStatus) { calls += "wake:" + server.machine }
        override fun cancel(server: ServerStatus) { calls += "cancel:" + server.machine }
        override fun check(server: ServerStatus) { calls += "check:" + server.machine }
        override fun checkAll() { calls += "checkAll" }
        override fun connectVpn() { calls += "connectVpn" }
        override fun disconnectVpn() { calls += "disconnectVpn" }
    }

    private val asleep = ServerStatus(
        machine = "nas", name = "NAS", host = "192.168.1.10", mac = "aa:bb:cc:dd:ee:ff",
        phase = ServerPhase.ASLEEP, services = listOf(ServiceStatus("plex", ServerPhase.ASLEEP)), viaVpn = false,
    )
    private val rejected = ServerStatus(
        machine = "gamepc", name = "Spiele-PC", host = "192.168.1.20", mac = null,
        phase = ServerPhase.PROBLEM,
        services = listOf(ServiceStatus("moonlight:1", ServerPhase.PROBLEM, loginRejected = true)), viaVpn = true,
    )
    private val waitingVpn = ServerStatus(
        machine = "remote", name = "Ferienhaus", host = "10.0.0.5", mac = null,
        phase = ServerPhase.WAITING_VPN, services = listOf(ServiceStatus("jellyfin", ServerPhase.WAITING_VPN)), viaVpn = true,
    )

    private fun overview() = ConnectivityOverview(
        NetworkStatus(NetworkTransport.ETHERNET, internet = true),
        VpnStatus(VpnPhase.OFF, used = true),
        listOf(asleep, rejected, waitingVpn),
    )

    private val wakeNotice = AppNotice(
        key = "wake:nas", message = R.string.notice_waking, subject = "NAS", systems = listOf("plex"),
        phase = NoticePhase.WORKING, kind = NoticeKind.WAKE, machine = "nas",
    )
    private val history = ConnectivitySnapshot(sessionId = 1, entries = listOf(NoticeEntry(1, wakeNotice, 0, 0, 0)))

    private var inputModes: androidx.compose.ui.input.InputModeManager? = null

    private fun show(controls: NetworkPanelControls, logins: MutableList<String> = mutableListOf(), handheld: Boolean = true) {
        rule.setContent {
            inputModes = androidx.compose.ui.platform.LocalInputModeManager.current
            CompositionLocalProvider(LocalHandheldUi provides handheld) {
                AmbientTvTheme {
                    NetworkPanelContent(overview(), history, reduced = true, controls = controls, onClose = {},
                        onOpenVpnSettings = {}, onOpenSystemSettings = { logins += it }, onOpenServerSettings = {})
                }
            }
        }
    }

    @Test fun rowActionsFollowTheServerState() {
        assertEquals(ServerRowAction.WAKE, serverRowAction(asleep, canOpenLogin = true))
        assertEquals(ServerRowAction.SIGN_IN, serverRowAction(rejected, canOpenLogin = true))
        assertNull(serverRowAction(rejected, canOpenLogin = false))
        // The VPN chip carries Connect once; a waiting server repeats nothing.
        assertNull(serverRowAction(waitingVpn, canOpenLogin = true))
        assertEquals(ServerRowAction.CANCEL, serverRowAction(asleep.copy(phase = ServerPhase.WAKING), true))
        assertEquals(ServerRowAction.CHECK, serverRowAction(asleep.copy(phase = ServerPhase.OFFLINE), true))
    }

    @Test fun overviewShowsOneRowAndOneActionPerServerAndOneVpnConnect() {
        val controls = FakeControls()
        val logins = mutableListOf<String>()
        show(controls, logins)
        rule.onNodeWithTag("network-status-chips").assertIsDisplayed()
        rule.onAllNodesWithTag("network-vpn-connect").fetchSemanticsNodes().let { assertEquals(1, it.size) }
        rule.onNodeWithTag("network-wake:nas").performScrollTo().performClick()
        rule.onNodeWithTag("network-login:gamepc").performScrollTo().performClick()
        rule.onNodeWithText("Moonlight: Anmeldung abgelehnt", substring = true).assertIsDisplayed()
        // Technical details and per-server settings are not repeated in the overview.
        rule.onNodeWithText("Adresse: 192.168.1.10").assertDoesNotExist()
        rule.onNodeWithTag("network-server-settings:nas").assertDoesNotExist()
        // In the panel's foot, outside the scrolling list.
        rule.onNodeWithTag("network-check-all").performClick()
        rule.runOnIdle {
            assertEquals(listOf("wake:nas", "checkAll"), controls.calls)
            assertEquals(listOf("moonlight:1"), logins)
        }
    }

    @Test fun serverPageHoldsDetailsAndItsOwnEventsAndBackReturns() {
        show(FakeControls())
        rule.onNodeWithTag("network-server-open:nas").performScrollTo().performClick()
        rule.onNodeWithText("Netzwerk").assertDoesNotExist()
        rule.onNodeWithTag("network-server-page:nas").assertIsDisplayed()
        rule.onNodeWithText("Adresse: 192.168.1.10").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("MAC: aa:bb:cc:dd:ee:ff").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("network-server-settings:nas").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("connection-history:machine:nas").performScrollTo().assertIsDisplayed()
        // Events are read-only here: the row's own cancel stays on the page's single action.
        rule.onNodeWithTag("connection-cancel:machine:nas").assertDoesNotExist()
        rule.onNodeWithTag("network-server-open:gamepc").assertDoesNotExist()
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithTag("network-server-open:gamepc").performScrollTo().assertIsDisplayed()
    }

    @Test fun historyIsASubPageWithoutActions() {
        show(FakeControls())
        // In the panel's foot, outside the scrolling list.
        rule.onNodeWithTag("network-history").performClick()
        rule.onNodeWithTag("connection-history:machine:nas").assertIsDisplayed()
        rule.onNodeWithTag("connection-cancel:machine:nas").assertDoesNotExist()
        rule.onNodeWithTag("network-server-open:nas").assertDoesNotExist()
    }

    /** A TV screen: the drawer takes 38 % of 960 dp, as on a real set. */
    @Config(qualifiers = "de-rDE-w960dp-h540dp-land-mdpi")
    @Test fun tvBackFromAServerPageFocusesItsRow() {
        show(FakeControls(), handheld = false)
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithTag("network-server-open:gamepc").performScrollTo().performClick()
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithTag("network-server-page:gamepc").assertExists()
        // The test's click is a touch; a TV remote keeps key mode, where rows take focus.
        rule.runOnIdle { inputModes?.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        rule.onNodeWithTag("network-server-open:gamepc").assertIsFocused()
    }
}

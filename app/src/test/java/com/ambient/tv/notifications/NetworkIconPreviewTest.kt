package com.ambient.tv.notifications

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import com.ambient.tv.data.local.ClockSettings
import com.ambient.tv.ui.common.LocalClockSettings
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.ambient.tv.connectivity.ConnectivityOverview
import com.ambient.tv.connectivity.NetworkOverview
import com.ambient.tv.connectivity.NetworkStatus
import com.ambient.tv.connectivity.NetworkTransport
import com.ambient.tv.connectivity.ServerPhase
import com.ambient.tv.connectivity.ServerStatus
import com.ambient.tv.connectivity.VpnPhase
import com.ambient.tv.connectivity.VpnStatus
import com.ambient.tv.ui.common.HeaderActionClockGapTv
import com.ambient.tv.ui.common.HeaderClock
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders the TV header corner (network glyph beside the clock) for review; CI uploads the PNGs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "de-rDE-w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NetworkIconPreviewTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @After fun tearDown() = NetworkOverview.publish(ConnectivityOverview())

    private val wifi = NetworkStatus(NetworkTransport.WIFI, internet = true)
    private fun server(phase: ServerPhase) =
        ServerStatus("mac:aa", "Server", "192.168.178.34", "aa", phase, emptyList(), viaVpn = false)

    private val clock = mutableStateOf(ClockSettings())

    @Test fun headerCornerStates() {
        NetworkOverview.publish(ConnectivityOverview(wifi, servers = listOf(server(ServerPhase.READY))))
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides false, LocalConnectionStatusUi provides ConnectionStatusUiState(),
                LocalClockSettings provides clock.value) {
                // TV: key input mode, so the icon can take focus as it does with a remote.
                val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
                androidx.compose.runtime.SideEffect { inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
                AmbientTvTheme {
                    Box(Modifier.testTag("preview").size(520.dp, 96.dp)
                        .background(Brush.linearGradient(listOf(Color(0xFF1B2433), Color(0xFF0B0F16))))) {
                        Text("Home", Modifier.align(Alignment.CenterStart).padding(start = 24.dp), color = Color.White)
                        Row(Modifier.align(Alignment.TopEnd).padding(top = 24.dp, end = 24.dp),
                            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.Top) {
                            NetworkStatusIcon()
                            Spacer(Modifier.width(HeaderActionClockGapTv))
                            HeaderClock(leadingPadding = 0.dp)
                            NetworkStatusIcon(Modifier.padding(start = 8.dp), slot = ClockSettings.NETWORK_ICON_AFTER)
                        }
                    }
                }
            }
        }
        save("network-icon-1-wifi")
        rule.runOnIdle { NetworkOverview.publish(ConnectivityOverview(wifi, servers = listOf(server(ServerPhase.ASLEEP)))) }
        save("network-icon-2-server-asleep")
        rule.runOnIdle { NetworkOverview.publish(ConnectivityOverview(NetworkStatus(NetworkTransport.CELLULAR, internet = true),
            VpnStatus(VpnPhase.UP, used = true), listOf(server(ServerPhase.PROBLEM)))) }
        save("network-icon-3-mobile-vpn-problem")
        rule.runOnIdle { NetworkOverview.publish(ConnectivityOverview(wifi, servers = listOf(server(ServerPhase.READY)))) }
        rule.runOnIdle { clock.value = ClockSettings(networkIcon = ClockSettings.NETWORK_ICON_AFTER) }
        save("network-icon-5-right-of-clock")
        rule.runOnIdle { clock.value = ClockSettings() }
        rule.runOnIdle { NetworkOverview.publish(ConnectivityOverview(wifi, servers = listOf(server(ServerPhase.READY)))) }
        rule.onNodeWithTag("network-status-icon").performSemanticsAction(SemanticsActions.RequestFocus)
        save("network-icon-4-focused")
    }

    private fun save(name: String) {
        rule.waitForIdle()
        val bitmap = rule.onNodeWithTag("preview").captureToImage().asAndroidBitmap()
        val file = File("build/reports/input-artwork/$name.png")
        requireNotNull(file.parentFile).mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}

package com.ambient.tv.notifications

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.ambient.tv.connectivity.ConnectivityOverview
import com.ambient.tv.connectivity.NetworkOverview
import com.ambient.tv.connectivity.NetworkStatus
import com.ambient.tv.connectivity.NetworkTransport
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "de-rDE-w320dp-h680dp-port-mdpi")
class NetworkStatusIconTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @After fun tearDown() {
        NetworkOverview.publish(ConnectivityOverview())
        rule.activity.getSharedPreferences("ambient_settings", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun iconOpensTheNetworkPanel() {
        NetworkOverview.publish(ConnectivityOverview(NetworkStatus(NetworkTransport.WIFI, internet = true)))
        val statusUi = ConnectionStatusUiState()
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true, LocalConnectionStatusUi provides statusUi) {
                AmbientTvTheme { NetworkStatusIcon() }
            }
        }
        rule.onNodeWithTag("network-status-icon").assertIsDisplayed().performClick()
        rule.runOnIdle { assertTrue(statusUi.isDetailsOpen) }
    }

    @Test fun onlyWhenSomethingIsOffHidesTheIconWhileAllIsWell() {
        rule.activity.getSharedPreferences("ambient_settings", android.content.Context.MODE_PRIVATE).edit()
            .putString(AppPreferences.KEY_NETWORK_ICON_MODE, AppPreferences.NETWORK_ICON_ISSUES).commit()
        NetworkOverview.publish(ConnectivityOverview(NetworkStatus(NetworkTransport.WIFI, internet = true)))
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true, LocalConnectionStatusUi provides ConnectionStatusUiState()) {
                AmbientTvTheme { NetworkStatusIcon() }
            }
        }
        rule.onNodeWithTag("network-status-icon").assertDoesNotExist()
        rule.runOnIdle { NetworkOverview.publish(ConnectivityOverview(NetworkStatus(NetworkTransport.NONE, internet = false))) }
        rule.onNodeWithTag("network-status-icon").assertIsDisplayed()
    }
}

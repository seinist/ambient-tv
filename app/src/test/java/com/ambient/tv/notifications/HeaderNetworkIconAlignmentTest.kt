package com.ambient.tv.notifications

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.ambient.tv.connectivity.ConnectivityOverview
import com.ambient.tv.connectivity.NetworkOverview
import com.ambient.tv.connectivity.NetworkStatus
import com.ambient.tv.connectivity.NetworkTransport
import com.ambient.tv.data.local.ClockSettings
import com.ambient.tv.ui.common.LocalClockSettings
import com.ambient.tv.ui.common.PageHeader
import com.ambient.tv.ui.common.PageUtilityBar
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.settings.SettingsHeaderRow
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The network icon sits on the header chips' centre line on every TV top bar: list pages,
 * detail rails and Settings alike, on either side of the clock. Detail rails and Settings
 * used to pin it to the top edge, so it sat visibly higher than on list pages.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1200dp-h720dp-land-mdpi")
class HeaderNetworkIconAlignmentTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @After fun tearDown() { NetworkOverview.publish(ConnectivityOverview()) }

    private fun clock(slot: String) = ClockSettings(
        display = ClockSettings.DISPLAY_EVERYWHERE,
        size = ClockSettings.SIZE_LARGE,
        networkIcon = slot,
    )

    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** Shows [content] and checks the icon against [chipTag] for both sides of the clock. */
    private fun checkBothSlots(chipTag: String, what: String, content: @Composable () -> Unit) {
        NetworkOverview.publish(ConnectivityOverview(NetworkStatus(NetworkTransport.WIFI, internet = true)))
        val slot = mutableStateOf(ClockSettings.NETWORK_ICON_BEFORE)
        rule.setContent {
            CompositionLocalProvider(
                LocalConnectionStatusUi provides ConnectionStatusUiState(),
                LocalClockSettings provides clock(slot.value),
            ) { AmbientTvTheme { Column { content() } } }
        }
        for (placement in ClockSettings.networkIconPlacements) {
            rule.runOnIdle { slot.value = placement }
            rule.waitForIdle()
            val chip = bounds(chipTag)
            val icon = bounds("network-status-icon")
            assertEquals("$what ($placement): network icon must share the chips' centre line",
                chip.center.y, icon.center.y, 1.01f)
        }
    }

    @Test fun detailRailMatchesChips() {
        checkBothSlots("utility-header-settings", "Detail rail") { PageUtilityBar(onBack = {}, onSettings = {}) }
    }

    @Test fun listHeaderMatchesChips() {
        checkBothSlots("page-action", "List header") {
            PageHeader(actions = { TvChip("Browse", modifier = Modifier.testTag("page-action"), onClick = {}) }) {
                Text("Library")
            }
        }
    }

    @Test fun settingsUsesTheSameActionToNetworkGapAsAListHeader() {
        NetworkOverview.publish(ConnectivityOverview(NetworkStatus(NetworkTransport.WIFI, internet = true)))
        val clockVisible = mutableStateOf(true)
        rule.setContent {
            CompositionLocalProvider(
                LocalConnectionStatusUi provides ConnectionStatusUiState(),
                LocalClockSettings provides clock(ClockSettings.NETWORK_ICON_BEFORE),
            ) {
                AmbientTvTheme {
                    Column {
                        PageHeader(
                            showClock = clockVisible.value,
                            actions = { TvChip("Browse", modifier = Modifier.testTag("page-action"), onClick = {}) },
                        ) { Text("Library") }
                        SettingsHeaderRow(clockVisible = clockVisible.value) {
                            Box(Modifier.weight(1f))
                            TvChip("Search", modifier = Modifier.testTag("settings-action"), onClick = {})
                        }
                    }
                }
            }
        }
        for (shown in listOf(true, false)) {
            rule.runOnIdle { clockVisible.value = shown }
            val icons = rule.onAllNodesWithTag("network-status-icon", useUnmergedTree = true)
                .fetchSemanticsNodes().map { it.boundsInRoot }.sortedBy { it.top }
            assertEquals(2, icons.size)
            val systemGap = icons.first().left - bounds("page-action").right
            val settingsGap = icons.last().left - bounds("settings-action").right
            assertEquals("Clock visible: $shown", systemGap, settingsGap, 1.01f)
        }
    }

    @Test fun settingsHeaderMatchesChips() {
        checkBothSlots("settings-action", "Settings header") {
            SettingsHeaderRow(clockVisible = true) {
                Box(Modifier.size(32.dp))
                TvChip("Search", modifier = Modifier.testTag("settings-action"), onClick = {})
            }
        }
    }
}

package com.ambient.tv.ui.detail

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import com.ambient.tv.connectivity.ConnectivityOverview
import com.ambient.tv.connectivity.NetworkOverview
import com.ambient.tv.connectivity.NetworkStatus
import com.ambient.tv.connectivity.NetworkTransport
import com.ambient.tv.notifications.ConnectionStatusUiState
import com.ambient.tv.notifications.LocalConnectionStatusUi
import org.junit.After
import com.ambient.tv.R
import com.ambient.tv.data.local.ClockSettings
import com.ambient.tv.domain.model.CastMember
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.model.MediaTag
import com.ambient.tv.ui.common.LocalClockSettings
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1280dp-h720dp-land-mdpi")
class LockedDetailPreviewTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var inputModeManager: InputModeManager

    private fun enterRemoteInputMode() {
        // A TV-shaped Robolectric window can still start in Android touch mode.
        // NetworkStatusIcon uses foundation clickable, which takes remote focus in
        // keyboard mode; do not make it always focusable in production for this test.
        rule.runOnIdle { assertTrue(inputModeManager.requestInputMode(InputMode.Keyboard)) }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(InputMode.Keyboard, inputModeManager.inputMode) }
    }

    @After fun resetNetwork() = NetworkOverview.publish(ConnectivityOverview())

    @Test fun networkBeforeClockReturnsToRetryEvenWhileChecking() = auditNetworkReturn(ClockSettings.NETWORK_ICON_BEFORE)

    @Test fun networkAfterClockReturnsToRetryEvenWhileChecking() = auditNetworkReturn(ClockSettings.NETWORK_ICON_AFTER)

    private fun auditNetworkReturn(slot: String) {
        val checking = mutableStateOf(false)
        val status = ConnectionStatusUiState()
        NetworkOverview.publish(ConnectivityOverview(NetworkStatus(NetworkTransport.WIFI, internet = true)))
        rule.setContent {
            CompositionLocalProvider(
                LocalHandheldUi provides false,
                LocalClockSettings provides ClockSettings(display = ClockSettings.DISPLAY_EVERYWHERE, networkIcon = slot),
                LocalConnectionStatusUi provides status,
            ) {
                inputModeManager = LocalInputModeManager.current
                AmbientTvTheme {
                    LockedDetailPreview(item(), checking.value, removed = false,
                        onRetry = { checking.value = true }, onBack = {}, onOpenSettings = {})
                }
            }
        }
        rule.waitForIdle()
        enterRemoteInputMode()
        val retry = rule.onNode(hasText(rule.activity.getString(R.string.offline_detail_retry)) and hasClickAction())
        retry.assertIsFocused()
        val network = rule.onNodeWithTag("network-status-icon")
        network.performSemanticsAction(SemanticsActions.RequestFocus)
        network.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        retry.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        val busy = rule.onNode(hasText(rule.activity.getString(R.string.offline_detail_checking)) and hasClickAction())
        busy.assertIsFocused()
        network.performSemanticsAction(SemanticsActions.RequestFocus)
        network.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle {
            org.junit.Assert.assertTrue(status.isDetailsOpen)
            status.closeDetails()
        }
        network.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        busy.assertIsFocused()
        // If the user last selected Back on the card, the header must restore that exact action.
        busy.performKeyInput { pressKey(Key.DirectionRight) }
        val back = rule.onNode(hasText(rule.activity.getString(R.string.back)) and hasClickAction() and !hasTestTag("utility-header-back"))
        back.assertIsFocused()
        network.performSemanticsAction(SemanticsActions.RequestFocus)
        network.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        back.assertIsFocused()
    }

    @Test fun networkReturnFallsBackToRetryWhenWakeActionDisappears() {
        val canWake = mutableStateOf(true)
        NetworkOverview.publish(ConnectivityOverview(NetworkStatus(NetworkTransport.WIFI, internet = true)))
        rule.setContent {
            CompositionLocalProvider(
                LocalHandheldUi provides false,
                LocalClockSettings provides ClockSettings(display = ClockSettings.DISPLAY_OFF),
                LocalConnectionStatusUi provides ConnectionStatusUiState(),
            ) {
                inputModeManager = LocalInputModeManager.current
                AmbientTvTheme {
                    LockedDetailPreview(item(), checking = false, removed = false, canWake = canWake.value,
                        onRetry = {}, onBack = {}, onOpenSettings = {}, onPlayWhenReady = {})
                }
            }
        }
        rule.waitForIdle()
        enterRemoteInputMode()
        val wake = rule.onNode(hasText(rule.activity.getString(R.string.offline_wake)) and hasClickAction())
        wake.performSemanticsAction(SemanticsActions.RequestFocus)
        wake.assertIsFocused()
        val network = rule.onNodeWithTag("network-status-icon")
        network.performSemanticsAction(SemanticsActions.RequestFocus)
        network.assertIsFocused()
        rule.runOnIdle { canWake.value = false }
        network.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNode(hasText(rule.activity.getString(R.string.offline_detail_retry)) and hasClickAction()).assertIsFocused()
    }

    @Test fun cachedMetadataIsReadableButNoPlaybackPeopleOrCollectionActionsExist() {
        val checking = mutableStateOf(false)
        var retries = 0
        var backs = 0
        rule.setContent {
            CompositionLocalProvider(
                LocalHandheldUi provides false,
                LocalClockSettings provides ClockSettings(display = ClockSettings.DISPLAY_OFF),
            ) {
                AmbientTvTheme {
                    LockedDetailPreview(item(), checking.value, removed = false,
                        onRetry = { retries++; checking.value = true }, onBack = { backs++ }, onOpenSettings = {})
                }
            }
        }
        rule.waitForIdle()
        rule.onAllNodesWithText("Cached film")[0].assertIsDisplayed()
        rule.onNodeWithText("A saved synopsis.").assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.offline_detail_connection_required)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.detail_play)).assertDoesNotExist()
        rule.onNodeWithText(rule.activity.getString(R.string.detail_resume)).assertDoesNotExist()
        rule.onNodeWithText(rule.activity.getString(R.string.detail_cast)).assertDoesNotExist()
        rule.onNodeWithText("Cached author").assertDoesNotExist()
        rule.onNodeWithText("Cached collection").assertDoesNotExist()

        // Android's performClick injects touch. TV Surface uses pointer input for focus;
        // activate the focused control through the remote path this test is verifying.
        rule.onNode(hasText(rule.activity.getString(R.string.offline_detail_retry)) and hasClickAction())
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(1, retries) }
        rule.onNode(hasText(rule.activity.getString(R.string.offline_detail_checking)) and hasClickAction())
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(1, retries) }
        rule.onNode(hasText(rule.activity.getString(R.string.offline_detail_checking)) and hasClickAction())
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        rule.onNode(hasText(rule.activity.getString(R.string.back)) and hasClickAction() and !hasTestTag("utility-header-back"))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(1, backs) }
    }

    @Test fun aPersonWithoutAPortraitKeepsTheirNameRoleAndNavigation() {
        val opened = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides false) {
                AmbientTvTheme {
                    CastSection(item(), onBrowseActor = { id, _ -> opened += id }, restoreFocusKey = null, onFocused = {})
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Cached author").assertIsDisplayed()
        rule.onNodeWithText("Writer").assertIsDisplayed()
        val author = rule.onNode(hasText("Cached author") and hasClickAction())
        author.performTouchInput { click() }
        author.assertIsFocused()
        rule.runOnIdle { assertEquals(emptyList<String>(), opened) }
        author.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(listOf("author"), opened) }
    }

    private fun item() = MediaItem(
        ratingKey = "movie", title = "Cached film", type = "movie", index = null,
        thumbUrl = null, artUrl = null, year = 2024, summary = "A saved synopsis.", tagline = null,
        durationMs = 5_400_000, viewOffsetMs = 120_000, parentTitle = null, parentRatingKey = null,
        grandparentTitle = null, grandparentRatingKey = null, contentRating = null, rating = null, studio = null,
        cast = listOf(CastMember("author", "Cached author", "Writer", null)),
        collections = listOf(MediaTag("collection", "Cached collection")),
    )
}

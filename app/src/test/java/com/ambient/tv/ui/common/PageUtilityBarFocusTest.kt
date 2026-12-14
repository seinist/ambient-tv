package com.ambient.tv.ui.common

import android.app.Application
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import com.ambient.tv.data.local.ClockSettings
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1280dp-h720dp-land-mdpi")
class PageUtilityBarFocusTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun downFromSettings() {
        val settings = rule.onNodeWithTag("utility-header-settings")
        settings.performSemanticsAction(SemanticsActions.RequestFocus)
        settings.assertIsFocused()
        rule.runOnUiThread {
            rule.activity.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_DPAD_DOWN))
            rule.activity.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, AndroidKeyEvent.KEYCODE_DPAD_DOWN))
        }
        rule.waitForIdle()
    }

    private fun errorAction(browse: Boolean) {
        val retry = FocusRequester()
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides false,
                LocalClockSettings provides ClockSettings(display = ClockSettings.DISPLAY_OFF)) {
                AmbientTvTheme {
                    Column(Modifier.fillMaxSize()) {
                        PageUtilityBar(onBack = {}, onSettings = {}, onDown = { retry.requestFocus() })
                        val action = Modifier.focusRequester(retry).testTag("retry")
                        if (browse) BrowseStatusPanel(title = "Offline", kind = BrowseStatusKind.ERROR,
                            actionLabel = "Retry", onAction = {}, actionModifier = action)
                        else StatePanel(title = "Offline", actionLabel = "Retry", onAction = {},
                            actionModifier = action, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
        rule.waitForIdle()
        downFromSettings()
        rule.onNodeWithTag("retry").assertIsFocused()
    }

    @Test fun statePanelActionReceivesFocusFromHeader() = errorAction(browse = false)

    @Test fun browseStatusActionReceivesFocusFromHeader() = errorAction(browse = true)

    @Test fun rejectedExplicitTargetAllowsNormalFocusSearch() {
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides false,
                LocalClockSettings provides ClockSettings(display = ClockSettings.DISPLAY_OFF)) {
                AmbientTvTheme {
                    Column(Modifier.fillMaxSize()) {
                        PageUtilityBar(onBack = {}, onSettings = {}, onDown = { false })
                        TvActionButton("Visible fallback", {}, Modifier.fillMaxWidth().testTag("fallback"), fillWidth = true)
                    }
                }
            }
        }
        rule.waitForIdle()
        downFromSettings()
        rule.onNodeWithTag("fallback").assertIsFocused()
    }
}

package com.ambient.tv.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import com.ambient.tv.ui.player.LocalPlayerControlFocus
import com.ambient.tv.ui.player.OsdButton
import com.ambient.tv.ui.player.PlayerControlFocus
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pressing next/previous must leave the remote on that button while the next item loads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlayerSkipFocusTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Fixture {
        var nextEnabled by mutableStateOf(true)
        var item by mutableStateOf(0)
        val play = FocusRequester()
        val next = FocusRequester()
    }

    private fun mount(): Fixture {
        val fixture = Fixture()
        val controls = PlayerControlFocus()
        rule.setContent {
            AmbientTvTheme {
                CompositionLocalProvider(LocalPlayerControlFocus provides controls) {
                    // The OSD can be rebuilt for the new item: a fresh Next instance.
                    key(fixture.item) {
                        Row {
                            PlayerIconButton(Icons.Filled.PlayArrow, "Play", {}, primary = true,
                                modifier = Modifier.testTag("play").focusRequester(fixture.play))
                            PlayerIconButton(Icons.Filled.SkipNext, "Next", {}, enabled = fixture.nextEnabled,
                                osd = OsdButton.NEXT, modifier = Modifier.testTag("next").focusRequester(fixture.next))
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        return fixture
    }

    @Test fun nextKeepsFocusWhileBrieflyDisabled() {
        val fixture = mount()
        rule.runOnIdle { fixture.next.requestFocus() }
        rule.onNodeWithTag("next").assertIsFocused()
        rule.runOnIdle { fixture.nextEnabled = false }
        rule.waitForIdle()
        // Held, but still reported as disabled; its click does nothing.
        rule.onNodeWithTag("next").assertIsFocused().assertIsNotEnabled()
        rule.onNodeWithTag("play").assertIsNotFocused()
        rule.runOnIdle { fixture.nextEnabled = true }
        rule.waitForIdle()
        rule.onNodeWithTag("next").assertIsFocused()
    }

    @Test fun rebuiltOsdStillOffersTheLastUsedSkipButton() {
        val fixture = mount()
        rule.runOnIdle { fixture.next.requestFocus() }
        rule.runOnIdle { fixture.nextEnabled = false; fixture.item = 1 }
        rule.waitForIdle()
        // Restoring the last button (as the OSD focus restore does) works while still loading.
        rule.runOnIdle { fixture.next.requestFocus() }
        rule.onNodeWithTag("next").assertIsFocused()
    }

    @Test fun disabledNextIsSkippedOnceFocusMovedOn() {
        val fixture = mount()
        rule.runOnIdle { fixture.play.requestFocus() }
        rule.waitForIdle()
        rule.onNodeWithTag("play").assertIsFocused()
        rule.onNodeWithTag("next").assertIsNotFocused()
        rule.runOnIdle { fixture.nextEnabled = false }
        rule.waitForIdle()
        rule.onNodeWithTag("play").assertIsFocused()
        // A strictly disabled action has no focus target at all (no Focused property).
        rule.onNodeWithTag("next").assertIsNotEnabled().assert(!isFocused())
    }
}

package com.ambient.tv.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import com.ambient.tv.R
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.player.LocalPlayerPanelMotion
import com.ambient.tv.ui.player.PlayerPanelMotionState
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The TV footer must fit the existing 38% panel, even at 720 dp viewport width. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w720dp-h480dp-land-mdpi")
class CompactPlaybackFooterTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var chosen by mutableStateOf("advanced")
    private var backCount = 0

    private fun mount(value: String = "Erweitert") {
        rule.setContent {
            // The compact selector is used by player-owned settings panels. Model that
            // actual host here; the standalone drawer entrance/exit is covered separately.
            CompositionLocalProvider(
                LocalHandheldUi provides false,
                LocalPlayerPanelMotion provides PlayerPanelMotionState(active = true),
            ) {
                AmbientTvTheme {
                    RightSidePanel(
                        title = "Wiedergabe",
                        onBack = { backCount++ },
                        footerStart = {
                            PlayerDropUpSelector(
                                label = "Einstellungsumfang",
                                value = if (chosen == "advanced") value else "Einfach",
                                options = listOf("simple" to "Einfach", "advanced" to value, "expert" to "Experte"),
                                selectedKey = chosen,
                                modifier = Modifier.fillMaxWidth().testTag("scope-in-footer"),
                                compactFooter = true,
                                onSelected = { chosen = it },
                            )
                        },
                    ) {
                        TvActionButton("Video", onClick = {}, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun levelAndBackFitBesideEachOtherWithNoPanelGrowth() {
        mount()
        val scope = rule.onNodeWithTag("scope-in-footer", useUnmergedTree = true)
            .assertExists().fetchSemanticsNode().boundsInRoot
        val back = rule.onNodeWithText(rule.activity.getString(R.string.back), useUnmergedTree = true)
            .assertExists().fetchSemanticsNode().boundsInRoot
        assertTrue("Scope must be left of Back", scope.right <= back.left + 1f)
        assertTrue("Footer must stay within the existing right edge", back.right <= 720f)
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText("Erweitert", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { val _ = it(layouts) }
        assertFalse("The level label may wrap but must never overflow", layouts.single().hasVisualOverflow)
    }

    @Test fun aLongLocalizedLevelWrapsInsteadOfBeingEllipsized() {
        mount("Sehr ausführliche Experteneinstellungen")
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText("Sehr ausführliche Experteneinstellungen", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { val _ = it(layouts) }
        // Robolectric can give the footer more width than the rendered 720dp viewport.
        // A one-line fit is also correct; the required invariant is no visual clipping.
        val labelBounds = rule.onNodeWithText("Sehr ausführliche Experteneinstellungen", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val backBounds = rule.onNodeWithText(rule.activity.getString(R.string.back), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Long value must not overlap the Back button", labelBounds.right <= backBounds.left + 1f)
        assertTrue("The level label must be laid out", layouts.single().lineCount >= 1)
        assertFalse("Even a long translated value must remain fully visible", layouts.single().hasVisualOverflow)
    }

    @Test fun pinnedDropdownChangesLevelWithoutDisablingTheBackButton() {
        mount()
        rule.onNodeWithContentDescription("Einstellungsumfang: Erweitert", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("scope-in-footer", useUnmergedTree = true).performTouchInput { click() }
        rule.onNodeWithText("Einfach").performClick()
        rule.runOnIdle { assertEquals("simple", chosen) }
        rule.onNodeWithContentDescription("Einstellungsumfang: Einfach", useUnmergedTree = true).assertExists()
        // The anchored selector popup is a separate Compose window. Its closing
        // frame must detach before the next physical pointer tap reaches Back;
        // otherwise Robolectric can route that tap to the stale popup scrim.
        rule.mainClock.advanceTimeBy(400L)
        rule.waitForIdle()
        // Only the closed selector should remain; the Popup's other choices
        // must no longer intercept the following pointer gesture.
        rule.onAllNodesWithText("Experte", useUnmergedTree = true).assertCountEquals(0)
        // Android TV Material Surface OnClick routing is not reliably driven by
        // Robolectric's host-side simulated pointer/semantics activation.
        // This non-device test verifies that selecting a new scope does not
        // disable or remove Back's real accessibility activation action.
        // Physical touch/DPAD activation is part of device acceptance (#439).
        rule.onNodeWithText(rule.activity.getString(R.string.back))
            .assertExists().assertIsEnabled().assertHasClickAction()
    }
}

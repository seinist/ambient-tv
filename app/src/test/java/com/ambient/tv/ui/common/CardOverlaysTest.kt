package com.ambient.tv.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1280dp-h720dp-land-mdpi")
class CardOverlaysTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun stripIsFullOnceWatchedAndKeepsARewatchPosition() {
        assertEquals(1f, cardWatchStripProgress(watched = true, progress = null))
        assertEquals(1f, cardWatchStripProgress(watched = true, progress = 1f))
        assertEquals(.3f, cardWatchStripProgress(watched = true, progress = .3f))
        assertEquals(.42f, cardWatchStripProgress(watched = false, progress = .42f))
        assertNull(cardWatchStripProgress(watched = false, progress = null))
        assertNull(cardWatchStripProgress(watched = false, progress = 0f))
        assertNull(cardWatchStripProgress(watched = false, progress = Float.NaN))
    }

    @Test fun checkWhenWatchedCountOtherwiseAndSmallerOnCompactCards() {
        rule.setContent {
            AmbientTvTheme {
                Column {
                    Box(Modifier.size(168.dp, 252.dp).testTag("row")) { CardWatchOverlay(watched = true, progress = null) }
                    Box(Modifier.size(104.dp, 156.dp).testTag("grid")) { CardWatchOverlay(watched = true, progress = null) }
                    Box(Modifier.size(168.dp, 252.dp)) { CardWatchOverlay(watched = false, progress = .5f, episodesLeft = 3) }
                    // A watched series never shows its old episode count next to the check.
                    Box(Modifier.size(168.dp, 252.dp)) { CardWatchOverlay(watched = true, progress = null, episodesLeft = 7) }
                }
            }
        }
        val watched = rule.activity.getString(com.ambient.tv.R.string.media_watched_badge)
        rule.onAllNodesWithContentDescription(watched).assertCountEquals(3)
        rule.onAllNodesWithText("3").assertCountEquals(1)
        rule.onAllNodesWithText("7").assertCountEquals(0)
        val rowCheck = rule.onNodeWithTag("row").onChildren().filterToOne(hasContentDescription(watched)).getBoundsInRoot()
        val gridCheck = rule.onNodeWithTag("grid").onChildren().filterToOne(hasContentDescription(watched)).getBoundsInRoot()
        assertEquals(22f, (rowCheck.right - rowCheck.left).value, .5f)
        assertEquals(22f * .8f, (gridCheck.right - gridCheck.left).value, .5f)
        // Compact marks stay anchored in their corner.
        assertEquals(104f - 7f * .8f, gridCheck.right.value, .5f)
    }
}

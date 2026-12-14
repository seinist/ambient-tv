package com.ambient.tv.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Switching from a Settings area to a child page must not collapse the TV header. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1200dp-h720dp-land-mdpi")
class SettingsHeaderLabelTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun areaSubpageAndAddCatalogKeepTheSameHeaderTitleAndActionBaseline() {
        val title = mutableStateOf("Settings")
        val path = mutableStateOf("Sources")
        rule.setContent {
            AmbientTvTheme {
                SettingsHeaderRow(clockVisible = false, modifier = Modifier.testTag("settings-header")) {
                    SettingsShellTitle(title.value, path.value, Modifier.weight(1f).testTag("settings-title"))
                    TvChip("Search", modifier = Modifier.testTag("settings-search"), onClick = {})
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Sources").assertExists()
        val areaTitle = rule.onNodeWithTag("settings-title").fetchSemanticsNode().boundsInRoot
        val areaActionTop = rule.onNodeWithTag("settings-search").fetchSemanticsNode().boundsInRoot.top

        rule.runOnIdle { title.value = "Plex"; path.value = "Settings › Sources › Plex" }
        rule.waitForIdle()
        rule.onNodeWithText("Settings › Sources › Plex").assertExists()
        val pageTitle = rule.onNodeWithTag("settings-title").fetchSemanticsNode().boundsInRoot
        val pageActionTop = rule.onNodeWithTag("settings-search").fetchSemanticsNode().boundsInRoot.top
        assertEquals("The title keeps its position on a page", areaTitle.top, pageTitle.top, 1.01f)
        assertEquals("The title block keeps its height on a page", areaTitle.height, pageTitle.height, 1.01f)
        assertEquals("Opening a page must not move the header actions", areaActionTop, pageActionTop, 1.01f)

        rule.runOnIdle { title.value = "Add system"; path.value = "Settings › Sources › Add system" }
        rule.waitForIdle()
        val catalogTitle = rule.onNodeWithTag("settings-title").fetchSemanticsNode().boundsInRoot
        assertEquals("The add catalog shares the same title position", areaTitle.top, catalogTitle.top, 1.01f)
    }
}

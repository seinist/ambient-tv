package com.ambient.tv.ui.games

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import com.ambient.tv.R
import com.ambient.tv.games.GameStateEntry
import com.ambient.tv.games.GameStateKind
import com.ambient.tv.ui.mobile.LocalHandheldUi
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w393dp-h852dp-port-mdpi")
class GameStateActionsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val entry = GameStateEntry("m1", GameStateKind.MANUAL, 1L, "core", "build")

    private fun showDialog(onLoad: () -> Unit, onDelete: () -> Unit = {}, onRename: (String) -> Unit = {},
        loadAvailable: Boolean = true) {
        rule.setContent {
            // Phone dimensions alone do not select the app's touch controls or dialog layout.
            CompositionLocalProvider(LocalHandheldUi provides true) {
                AmbientTvTheme {
                    var open by remember { mutableStateOf(true) }
                    if (open) GameStateActionsDialog(entry, "State 1",
                        onDismiss = { open = false },
                        onLoad = { open = false; onLoad() },
                        onDelete = { open = false; onDelete() },
                        onRename = { open = false; onRename(it) }, loadAvailable = loadAvailable)
                }
            }
        }
    }

    @Test fun phoneHasExplicitLoadRenameAndDeleteWithDeletionConfirmation() {
        var loads = 0
        var deletes = 0
        showDialog(onLoad = { loads++ }, onDelete = { deletes++ })
        val load = rule.activity.getString(R.string.game_state_load)
        rule.onNodeWithText(load).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_rename)).assertIsDisplayed()
        val delete = rule.activity.getString(R.string.saved_profiles_delete)
        rule.onNodeWithText(delete).assertIsDisplayed().performTouchInput { click() }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(0, deletes); assertEquals(0, loads) }
        val confirmation = rule.activity.getString(R.string.game_state_delete_title, "State 1")
        rule.onNodeWithText(confirmation).assertIsDisplayed()
        rule.onNodeWithText(load).assertDoesNotExist()
        rule.onNodeWithText(delete).assertIsDisplayed().performTouchInput { click() }
        rule.runOnIdle { assertEquals(1, deletes); assertEquals(0, loads) }
        rule.onNodeWithText(confirmation).assertDoesNotExist()
    }

    @Test fun manualLabelIsEditableWithoutLoadingTheGame() {
        var label: String? = null
        var loads = 0
        showDialog(onLoad = { loads++ }, onRename = { label = it })
        val rename = rule.activity.getString(R.string.game_state_rename)
        rule.onNodeWithText(rename).assertIsDisplayed().performTouchInput { click() }
        rule.waitForIdle()
        // Renaming continues in the same dialog: the state stays named, the actions swap.
        rule.onNodeWithText("State 1").assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.files_cancel)).assertIsDisplayed()
        rule.onNodeWithText(rename).assertDoesNotExist()
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_load)).assertDoesNotExist()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        // TvTextField intentionally mounts its editor only after the user taps the name field.
        val name = hasText(rule.activity.getString(R.string.game_state_name))
        rule.onNode((name or hasAnyDescendant(name)) and hasClickAction())
            .assertIsDisplayed().performTouchInput { click() }
        rule.onNode(hasSetTextAction()).assertIsDisplayed().performTextInput("Checkpoint")
        rule.onNodeWithText(rule.activity.getString(R.string.files_save)).assertIsDisplayed()
            .performTouchInput { click() }
        rule.runOnIdle { assertEquals("Checkpoint", label); assertEquals(0, loads) }
        rule.onNodeWithText(rename).assertDoesNotExist()
    }

    @Test fun dialogShowsKindAndOtherCoreInsteadOfOnlyButtons() {
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true) {
                AmbientTvTheme {
                    GameStateActionsDialog(entry, "State 1", onDismiss = {}, onLoad = {}, onDelete = {},
                        onRename = {}, compatible = false)
                }
            }
        }
        rule.onNodeWithText("State 1").assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_kind_manual)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_other_core)).assertIsDisplayed()
    }

    @Test fun unlabelledAutomaticStateDoesNotRepeatItsKind() {
        val auto = entry.copy(kind = GameStateKind.AUTO)
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true) {
                AmbientTvTheme {
                    GameStateActionsDialog(auto, rule.activity.getString(R.string.game_state_auto),
                        onDismiss = {}, onLoad = {}, onDelete = {}, onRename = {})
                }
            }
        }
        rule.onAllNodesWithText(rule.activity.getString(R.string.game_state_auto)).assertCountEquals(1)
    }

    @Test fun unavailableLoadIsDisabledWhileRenameAndDeleteRemainUsable() {
        var loads = 0
        var deletes = 0
        showDialog(onLoad = { loads++ }, onDelete = { deletes++ }, loadAvailable = false)
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_load)).assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_load_unsupported)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_rename)).assertIsDisplayed()
        val delete = rule.activity.getString(R.string.saved_profiles_delete)
        rule.onNodeWithText(delete).assertIsDisplayed().performTouchInput { click() }
        rule.onNodeWithText(delete).assertIsDisplayed().performTouchInput { click() }
        rule.runOnIdle { assertEquals(0, loads); assertEquals(1, deletes) }
    }

    @Test fun changedSessionRestrictionDisablesLoadInAnAlreadyOpenDialog() {
        var loadAvailable by mutableStateOf(true)
        var loads = 0
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true) {
                AmbientTvTheme {
                    GameStateActionsDialog(entry, "State 1", onDismiss = {}, onLoad = { loads++ },
                        onDelete = {}, onRename = {}, loadAvailable = loadAvailable)
                }
            }
        }
        val load = rule.activity.getString(R.string.game_state_load)
        rule.onNodeWithText(load).assertIsDisplayed()
        rule.runOnIdle { loadAvailable = false }
        rule.onNodeWithText(load).assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_rename)).assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, loads) }
    }

    @Test fun stripReportsDialogUntilNestedEditorClosesAndClearsItWhenDisposed() {
        var mounted by mutableStateOf(true)
        val visibility = mutableListOf<Boolean>()
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true) {
                AmbientTvTheme {
                    if (mounted) GameStateStrip(open = true, states = listOf(entry), coreId = "core",
                        title = { "State 1" }, screenshot = { null }, onLoad = {}, onDelete = {},
                        onRename = { _, _ -> }, onClose = {}, canLoad = { false },
                        onDialogVisibilityChanged = { visibility += it })
                }
            }
        }
        rule.onNodeWithText("State 1").performTouchInput { click() }
        rule.runOnIdle { assertEquals(listOf(true), visibility) }
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_rename)).performTouchInput { click() }
        rule.runOnIdle { assertEquals(listOf(true), visibility) }
        rule.onNodeWithText(rule.activity.getString(R.string.files_cancel)).performTouchInput { click() }
        rule.runOnIdle { assertEquals(listOf(true), visibility) }
        rule.runOnIdle { mounted = false }
        rule.runOnIdle { assertEquals(listOf(true, false), visibility) }
    }

    @Test fun rootHostedDialogSurvivesStripUnmountAndLoadsTheSelectedEntry() {
        var stripMounted by mutableStateOf(true)
        var loaded: GameStateEntry? = null
        val visibility = mutableListOf<Boolean>()
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true) {
                AmbientTvTheme {
                    val selection = remember { GameStateStripSelection() }
                    if (stripMounted) GameStateStrip(open = true, states = listOf(entry), coreId = "core",
                        title = { "State 1" }, screenshot = { null }, onLoad = {}, onDelete = {},
                        onRename = { _, _ -> }, onClose = {}, canLoad = { true },
                        selection = selection, hostDialog = false)
                    GameStateStripDialog(selection, open = true, enabled = true, states = listOf(entry),
                        title = { "State 1" }, canLoad = { true }, onLoad = { loaded = it },
                        onDelete = {}, onRename = { _, _ -> }, onClose = {},
                        onDialogVisibilityChanged = { visibility += it })
                }
            }
        }
        rule.onNodeWithText("State 1").performTouchInput { click() }
        rule.runOnIdle { assertEquals(listOf(true), visibility); stripMounted = false }
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_load))
            .assertIsDisplayed().performTouchInput { click() }
        rule.runOnIdle { assertEquals(entry, loaded); assertEquals(listOf(true, false), visibility) }
    }

    @Test fun becomingBusyDismissesStateDialogAndCompletionDoesNotReopenIt() {
        var enabled by mutableStateOf(true)
        var dialog = false
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true) {
                AmbientTvTheme {
                    GameStateStrip(open = true, states = listOf(entry), coreId = "core",
                        title = { "State 1" }, screenshot = { null }, onLoad = {}, onDelete = {},
                        onRename = { _, _ -> }, onClose = {}, canLoad = { true }, enabled = enabled,
                        onDialogVisibilityChanged = { dialog = it })
                }
            }
        }
        rule.onNodeWithText("State 1").performTouchInput { click() }
        rule.runOnIdle { assertTrue(dialog); enabled = false }
        rule.runOnIdle { assertFalse(dialog); enabled = true }
        rule.onNodeWithText(rule.activity.getString(R.string.game_state_load)).assertDoesNotExist()
        rule.runOnIdle { assertFalse(dialog) }
    }

    @Test fun replacementWithSameTimestampClosesStaleActionsButRenameKeepsThemOpen() {
        var current by mutableStateOf(entry.copy(localRevision = "a".repeat(32)))
        var selected: GameStateEntry? = null
        var dialog = false
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides true) {
                AmbientTvTheme {
                    GameStateStrip(open = true, states = listOf(current), coreId = "core",
                        title = { "State 1" }, screenshot = { null }, onLoad = { selected = it },
                        onDelete = {}, onRename = { _, _ -> }, onClose = {}, canLoad = { true },
                        onDialogVisibilityChanged = { dialog = it })
                }
            }
        }
        val load = rule.activity.getString(R.string.game_state_load)
        rule.onNodeWithText("State 1").performTouchInput { click() }
        rule.onNodeWithText(load).assertIsDisplayed()
        rule.runOnIdle { current = current.copy(label = "Renamed") }
        rule.onNodeWithText(load).assertIsDisplayed()
        rule.runOnIdle { current = current.copy(localRevision = "b".repeat(32)) }
        rule.onNodeWithText(load).assertDoesNotExist()
        rule.runOnIdle { assertFalse(dialog); assertEquals(null, selected) }
        rule.onNodeWithText("State 1").performTouchInput { click() }
        rule.onNodeWithText(load).performTouchInput { click() }
        rule.runOnIdle { assertEquals(current, selected) }
    }
}

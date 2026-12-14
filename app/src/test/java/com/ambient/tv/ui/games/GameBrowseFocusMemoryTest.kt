package com.ambient.tv.ui.games

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GameBrowseFocusMemoryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun focusMemoryRestoresBothSectionsAndUpdatedPositions() {
        val restoration = StateRestorationTester(rule)
        var section by mutableStateOf("all")
        lateinit var memory: GameBrowseFocusMemory
        var observed = GameBrowseFocusSelection(null, null)
        restoration.setContent {
            val ids by rememberSaveable(stateSaver = gameBrowseFocusIdsSaver) { mutableStateOf(hashMapOf<String, String>()) }
            val positions by rememberSaveable(stateSaver = gameBrowseFocusPositionsSaver) { mutableStateOf(hashMapOf<String, Int>()) }
            val focusMemory = remember(ids, positions) { GameBrowseFocusMemory(ids, positions) }
            val selection = focusMemory.selection(section)
            SideEffect { memory = focusMemory; observed = selection }
        }
        fun assertSelection(id: String?, index: Int?) {
            rule.runOnIdle { assertEquals(GameBrowseFocusSelection(id, index), observed) }
        }
        assertSelection(null, null)
        rule.runOnIdle { memory.record("all", "a", 9) }
        assertSelection("a", 9)
        rule.runOnIdle { memory.record("all", "a", 2) }
        assertSelection("a", 2)
        rule.runOnIdle { section = "favorites" }
        assertSelection(null, null)
        rule.runOnIdle { memory.record("favorites", "b", 3) }
        assertSelection("b", 3)
        restoration.emulateSavedInstanceStateRestore()
        assertSelection("b", 3)
        rule.runOnIdle { section = "all" }
        assertSelection("a", 2)
        rule.runOnIdle { memory.record("all", "c", 1) }
        assertSelection("c", 1)
        rule.runOnIdle { section = "favorites" }
        assertSelection("b", 3)
    }
}

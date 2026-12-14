package com.ambient.tv.ui.player

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class StatisticsGraphPlacementTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun onlySelectedPageGraphsRemainEligibleAndHiddenCardRetiresAll() {
        val first = StatisticsGraphPagePlacement()
        lateinit var second: StatisticsGraphPagePlacement
        val empty = StatisticsGraphPagePlacement()
        val visible = mutableStateOf(true)
        val mounted = mutableStateOf(true)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AmbientTvTheme {
                if (mounted.value) StatisticsPagedColumn(Modifier.width(240.dp), maxHeight = 180.dp, visible = visible.value) {
                    Box(Modifier.size(40.dp))
                    Box(Modifier.size(160.dp, 100.dp).then(first))
                    StatisticsGraphPageBox(Modifier.width(160.dp)) {
                        val placement = checkNotNull(LocalStatisticsGraphPagePlacement.current)
                        SideEffect { second = placement }
                        Box(Modifier.size(160.dp, 100.dp))
                    }
                    Box(Modifier.size(0.dp).then(empty))
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.runOnIdle {
            assertTrue(first.placed.value)
            assertFalse(second.placed.value)
            assertFalse(empty.placed.value)
        }
        rule.mainClock.advanceTimeBy(3_200)
        rule.waitForIdle()
        rule.runOnIdle {
            assertFalse(first.placed.value)
            assertTrue(second.placed.value)
        }
        // The manual clock is needed only for the timed page transition. External
        // snapshot writes also need Android/Compose idle processing, not just
        // advanceTimeUntil's virtual frame loop on the UI thread.
        rule.mainClock.autoAdvance = true
        rule.runOnIdle { Snapshot.withMutableSnapshot { visible.value = false } }
        rule.waitForIdle()
        rule.runOnIdle {
            assertFalse(first.placed.value)
            assertFalse(second.placed.value)
            assertFalse(empty.placed.value)
            Snapshot.withMutableSnapshot { visible.value = true }
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertFalse(first.placed.value)
            assertTrue(second.placed.value)
            Snapshot.withMutableSnapshot { mounted.value = false }
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertFalse(first.placed.value)
            assertFalse(second.placed.value)
            assertFalse(empty.placed.value)
        }
    }

    @Test fun graphAssignmentsRetireWithoutAnotherMeasurePass() {
        val first = StatisticsGraphPagePlacement()
        val second = StatisticsGraphPagePlacement()
        val replacement = StatisticsGraphPagePlacement()
        val assignments = StatisticsGraphPageAssignments(true)
        assignments.update(listOf(first, second), listOf(1))
        assertFalse(first.placed.value)
        assertTrue(second.placed.value)
        assignments.setVisible(false)
        assertFalse(second.placed.value)
        assignments.setVisible(true)
        assertTrue(second.placed.value)
        assignments.update(listOf(replacement), listOf(0))
        assertFalse(second.placed.value)
        assertTrue(replacement.placed.value)
        assignments.clear()
        assertFalse(replacement.placed.value)
    }
}

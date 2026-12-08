package com.ambient.tv.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1280dp-h720dp-land-mdpi")
class ArtworkAheadRecompositionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val rowCompositions = IntArray(2)
    private val requesters = List(2) { FocusRequester() }

    @Composable
    private fun AheadRow(index: Int) {
        SideEffect { rowCompositions[index]++ }
        val state = rememberLazyListState()
        val (aheadFocus, active) = rememberRowAheadActive(state)
        ArtworkAheadScope(state, active, modelAt = { null }) {
            LazyRow(state = state, modifier = aheadFocus) {
                items(3) { item ->
                    Box(Modifier.size(40.dp)
                        .then(if (item == 0) Modifier.focusRequester(requesters[index]) else Modifier)
                        .focusable())
                }
            }
        }
    }

    @Test fun movingFocusBetweenRowsDoesNotRecomposeThem() {
        rule.setContent { Column { AheadRow(0); AheadRow(1) } }
        rule.runOnIdle { requesters[0].requestFocus() }
        rule.waitForIdle()
        val settled = rowCompositions.copyOf()
        assertTrue(settled.all { it >= 1 })

        repeat(3) {
            rule.runOnIdle { requesters[1].requestFocus() }
            rule.waitForIdle()
            rule.runOnIdle { requesters[0].requestFocus() }
            rule.waitForIdle()
        }

        assertEquals(settled.toList(), rowCompositions.toList())
    }

    @Test fun rowCardsReportTheirSizeToTheColumnOfRows() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val column = ArtworkAhead(context)
        val row = ArtworkAhead(context, parent = column)
        assertTrue(!column.sized)
        row.record(320, 180, rgb565 = false)
        assertTrue(row.sized)
        assertTrue(column.sized)
    }
}

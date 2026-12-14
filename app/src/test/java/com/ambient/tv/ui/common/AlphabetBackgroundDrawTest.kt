package com.ambient.tv.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w960dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlphabetBackgroundDrawTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun changingColorOnlyRedrawsAndMatchesStandardRoundedBackground() {
        val color = mutableStateOf(Color.Red.copy(alpha = .24f))
        var compositions = 0
        rule.setContent {
            Row {
                ReferenceBox(color)
                androidx.compose.runtime.key("draw-only") {
                    DrawOnlyBox(color = { color.value }, onComposition = { compositions++ })
                }
            }
        }
        fun comparePixels() {
            val reference = rule.onNodeWithTag("reference-parent").captureToImage().toPixelMap()
            val candidate = rule.onNodeWithTag("candidate-parent").captureToImage().toPixelMap()
            assertEquals(reference.width, candidate.width)
            assertEquals(reference.height, candidate.height)
            for (y in 0 until reference.height) for (x in 0 until reference.width) {
                val a = reference[x, y]
                val b = candidate[x, y]
                assertTrue("pixel ($x,$y): $a vs $b",
                    kotlin.math.abs(a.red - b.red) <= 1f / 255f &&
                    kotlin.math.abs(a.green - b.green) <= 1f / 255f &&
                    kotlin.math.abs(a.blue - b.blue) <= 1f / 255f)
            }
        }
        comparePixels()
        var initial = 0
        rule.runOnIdle { initial = compositions }
        rule.runOnIdle { color.value = Color.Blue.copy(alpha = .8f) }
        comparePixels()
        rule.runOnIdle { assertEquals(initial, compositions) }
    }

    // Keep the reference composition's state read in its own restart scope.
    // Otherwise an inline Row/Box scope invalidates the probe's parent as well.
    @androidx.compose.runtime.Composable
    private fun ReferenceBox(color: State<Color>) {
        Box(Modifier.size(40.dp, 80.dp).background(Color.Black).testTag("reference-parent")) {
            Box(Modifier.size(40.dp, 80.dp).background(color.value, RoundedCornerShape(9.dp)))
        }
    }

    @androidx.compose.runtime.Composable
    private fun DrawOnlyBox(color: () -> Color, onComposition: () -> Unit) {
        SideEffect { onComposition() }
        Box(Modifier.size(40.dp, 80.dp).background(Color.Black).testTag("candidate-parent")) {
            Box(Modifier.size(40.dp, 80.dp).alphabetAnimatedBackground(RoundedCornerShape(9.dp), color))
        }
    }
}

package com.ambient.tv.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.ambient.tv.util.createAndroidComposeRule
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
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
class AmbientScreensaverLightsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun cachedStaticResourcesMatchOriginalGeometryAcrossPhaseAndBrightness() {
        val phase = mutableFloatStateOf(0f)
        val brightness = mutableFloatStateOf(1f)
        val reference = mutableStateOf(true)
        val primary = Color(0xFFBD87F1)
        val secondary = Color(0xFF31CAA6)
        rule.setContent {
            val b = brightness.floatValue
            Box(Modifier.testTag("comparison")) {
                Canvas(Modifier.size(180.dp, 100.dp).drawWithContent {
                    if (reference.value) drawContent()
                }.background(Color.Black).testTag("reference")) {
                    val t = phase.floatValue
                    drawRect(Color(0xFF080B10).copy(alpha = b))
                    val p1 = Offset(size.width * (0.28f + 0.14f * sin(t)), size.height * (0.42f + 0.18f * cos(t)))
                    val p2 = Offset(size.width * (0.72f + 0.12f * cos(t)), size.height * (0.56f + 0.15f * sin(t * 2)))
                    val r1 = (size.minDimension * 0.85f).coerceAtLeast(1f)
                    val r2 = (size.minDimension * 0.78f).coerceAtLeast(1f)
                    drawCircle(Brush.radialGradient(
                        0f to primary.copy(alpha = 0.24f * b),
                        0.35f to primary.copy(alpha = 0.14f * b),
                        0.7f to primary.copy(alpha = 0.045f * b),
                        1f to Color.Transparent, center = p1, radius = r1,
                    ), radius = r1, center = p1)
                    drawCircle(Brush.radialGradient(
                        0f to secondary.copy(alpha = 0.19f * b),
                        0.38f to secondary.copy(alpha = 0.10f * b),
                        0.72f to secondary.copy(alpha = 0.025f * b),
                        1f to Color.Transparent, center = p2, radius = r2,
                    ), radius = r2, center = p2)
                    drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.40f)))
                }
                Box(Modifier.size(180.dp, 100.dp).drawWithContent {
                    if (!reference.value) drawContent()
                }.background(Color.Black).testTag("candidate")
                    .ambientScreensaverLights(primary, secondary, b) { phase.floatValue })
            }
        }
        for (b in listOf(1f, 0.55f, 0.2f)) for (t in listOf(0f, 0.75f, 2.5f, 5.7f)) {
            // Rasterizer dithering can depend on absolute screen coordinates. Compare
            // both implementations at the same origin and phase, not adjacent canvases.
            rule.runOnIdle { phase.floatValue = t; brightness.floatValue = b; reference.value = true }
            val a = rule.onNodeWithTag("comparison").captureToImage().toPixelMap()
            rule.runOnIdle { reference.value = false }
            val c = rule.onNodeWithTag("comparison").captureToImage().toPixelMap()
            assertEquals(a.width, c.width)
            assertEquals(a.height, c.height)
            for (y in 0 until a.height) for (x in 0 until a.width) {
                val first = a[x, y]
                val second = c[x, y]
                // Retain the original strict per-channel quantization tolerance.
                assertTrue("brightness=$b phase=$t pixel ($x,$y): $first vs $second",
                    abs(first.red - second.red) <= 2.01f / 255f &&
                    abs(first.green - second.green) <= 2.01f / 255f &&
                    abs(first.blue - second.blue) <= 2.01f / 255f &&
                    abs(first.alpha - second.alpha) <= 1.01f / 255f)
            }
        }
    }
}

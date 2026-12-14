package com.ambient.tv.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.player.backgroundVideoScrimDrawing
import com.ambient.tv.ui.player.backend.AudioSpectrumAnalyzer
import com.ambient.tv.util.createAndroidComposeRule
import kotlin.math.max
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
class SharedBackdropDrawTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val referenceVisible = mutableStateOf(true)

    // Keep both renderers mounted at the same physical origin. Skia dithering can
    // depend on absolute coordinates; adjacent canvases are not an exact reference.
    private fun Modifier.referenceFrame(reference: Boolean) = drawWithContent {
        if (referenceVisible.value == reference) drawContent()
    }

    private fun assertSamePixels() {
        rule.runOnIdle { referenceVisible.value = true }
        val reference = rule.onNodeWithTag("comparison").captureToImage().toPixelMap()
        rule.runOnIdle { referenceVisible.value = false }
        val candidate = rule.onNodeWithTag("comparison").captureToImage().toPixelMap()
        assertEquals(reference.width, candidate.width)
        assertEquals(reference.height, candidate.height)
        for (y in 0 until reference.height) for (x in 0 until reference.width) {
            assertEquals("pixel ($x,$y)", reference[x, y], candidate[x, y])
        }
    }

    @Test fun pageBackgroundRetainsPixelsAfterPaletteAndSizeChanges() {
        val background = mutableStateOf(Color(0xFF151822))
        val accent = mutableStateOf(Color(0xFFBA89EF))
        val dimensions = mutableStateOf(180.dp to 100.dp)
        val surface = Color(0xFF252A32)
        val raised = Color(0xFF384452)
        rule.setContent {
            val bg = background.value
            val primary = accent.value
            val (w, h) = dimensions.value
            Box(Modifier.testTag("comparison")) {
                Canvas(Modifier.size(w, h).referenceFrame(true).testTag("reference")) {
                    drawRect(bg)
                    if (bg != Color.Black) {
                        val edge = maxOf(size.width, size.height)
                        drawRect(Brush.verticalGradient(listOf(
                            raised.copy(alpha = 0.24f), surface.copy(alpha = 0.10f),
                            bg.copy(alpha = 0.04f), Color.Black.copy(alpha = 0.28f),
                        )))
                        drawRect(Brush.radialGradient(listOf(primary.copy(alpha = 0.13f),
                            primary.copy(alpha = 0.045f), Color.Transparent),
                            center = Offset(size.width * 0.84f, size.height * 0.04f), radius = edge * 0.68f))
                        drawRect(Brush.radialGradient(listOf(raised.copy(alpha = 0.20f),
                            surface.copy(alpha = 0.06f), Color.Transparent),
                            center = Offset(size.width * 0.12f, size.height * 0.92f), radius = edge * 0.52f))
                        drawRect(Brush.radialGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.20f)),
                            center = Offset(size.width * 0.52f, size.height * 0.43f), radius = edge * 0.78f))
                    }
                }
                Spacer(Modifier.size(w, h).referenceFrame(false).testTag("candidate").appBackgroundDrawing(bg, surface, raised, primary))
            }
        }
        assertSamePixels()
        rule.runOnIdle { dimensions.value = 120.dp to 180.dp; accent.value = Color(0xFF19CEA3) }
        assertSamePixels()
        rule.runOnIdle { background.value = Color.Black }
        assertSamePixels()
        rule.runOnIdle { background.value = Color(0xFF293040) }
        assertSamePixels()
    }

    @Test fun scrimRetainsOriginalStopAlphaAtAllAnimationStates() {
        val opacity = mutableFloatStateOf(0f)
        val dim = mutableFloatStateOf(.6f)
        val backing = Color(0xFFDD8643)
        rule.setContent {
            Box(Modifier.testTag("comparison")) {
                Canvas(Modifier.size(180.dp, 100.dp).referenceFrame(true).background(backing).testTag("reference")) {
                    val alpha = opacity.floatValue
                    val darkness = dim.floatValue
                    if (alpha > 0f) {
                        drawRect(Brush.horizontalGradient(listOf(
                            Color.Black.copy(alpha = maxOf(.90f, darkness) * alpha),
                            Color.Black.copy(alpha = darkness * alpha), Color.Black.copy(alpha = darkness * alpha),
                        )))
                        drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .15f * alpha),
                            Color.Transparent, Color.Black.copy(alpha = .35f * alpha))))
                    }
                }
                Spacer(Modifier.size(180.dp, 100.dp).referenceFrame(false).background(backing).testTag("candidate")
                    .backgroundVideoScrimDrawing({ opacity.floatValue }, { dim.floatValue }))
            }
        }
        for (a in listOf(0f, .01f, .37f, .8f, 1f, 0f, 1f)) for (d in listOf(.6f, .75f, .9f)) {
            rule.runOnIdle { opacity.floatValue = a; dim.floatValue = d }
            assertSamePixels()
        }
    }

    @Test fun audioSpectrumRetainsPixelsAfterLevelAndSizeChanges() {
        val bands = mutableStateOf(FloatArray(AudioSpectrumAnalyzer.BAND_COUNT))
        val dimensions = mutableStateOf(180.dp to 100.dp)
        rule.setContent {
            val (w, h) = dimensions.value
            Box(Modifier.testTag("comparison")) {
                Canvas(Modifier.size(w, h).referenceFrame(true).testTag("reference")) {
                    drawRect(Brush.verticalGradient(listOf(Color(0xFF090B10), Color.Black)))
                    val values = bands.value
                    val count = values.size.coerceAtLeast(1)
                    val gap = size.width * 0.0055f
                    val usable = size.width * 0.66f
                    val barW = ((usable - gap * (count - 1)) / count).coerceAtLeast(1f)
                    val startX = (size.width - usable) / 2f
                    val baseline = size.height * .68f
                    val maxH = size.height * .34f
                    repeat(count) { i ->
                        val level = max(.025f, values[i].coerceIn(0f, 1f))
                        val height = maxH * level
                        drawRoundRect(Color.White.copy(alpha = .12f + level * .58f),
                            topLeft = Offset(startX + i * (barW + gap), baseline - height),
                            size = Size(barW, height), cornerRadius = CornerRadius(barW * .28f, barW * .28f))
                    }
                }
                Spacer(Modifier.size(w, h).referenceFrame(false).testTag("candidate").audioSpectrumDrawing { bands.value })
            }
        }
        assertSamePixels()
        for (seed in 0..3) {
            rule.runOnIdle {
                bands.value = FloatArray(AudioSpectrumAnalyzer.BAND_COUNT) { ((it + seed) % 8) / 7f }
                if (seed == 2) dimensions.value = 120.dp to 180.dp
            }
            assertSamePixels()
        }
    }
}

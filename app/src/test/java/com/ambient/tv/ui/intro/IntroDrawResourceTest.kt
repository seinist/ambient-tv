package com.ambient.tv.ui.intro

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlin.math.exp

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w960dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IntroDrawResourceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun exactCacheIncludesEveryInputAndDoesNotRetainFailedConstruction() {
        val memo = IntroDrawMemo<Any>()
        val first = memo.get(Color.Red, Offset.Zero, 50f, .1f) { Any() }
        assertSame(first, memo.get(Color.Red, Offset.Zero, 50f, .1f) { error("cache miss") })
        for ((color, point, radius) in listOf(
            Triple(Color.Blue, Offset.Zero, 50f),
            Triple(Color.Red, Offset(1f, 0f), 50f),
            Triple(Color.Red, Offset.Zero, 51f),
        )) {
            val changed = memo.get(color, point, radius, .1f) { Any() }
            assertNotSame(first, changed)
            assertSame(changed, memo.get(color, point, radius, .1f) { error("cache miss") })
        }
        val alpha = memo.get(Color.Red, Offset.Zero, 50f, .2f) { Any() }
        assertTrue(runCatching { memo.get(Color.Red, Offset.Zero, 50f, .3f) { error("failed") } }.isFailure)
        assertSame(alpha, memo.get(Color.Red, Offset.Zero, 50f, .2f) { error("cache miss") })
    }

    @Test fun slotsAreIndependentAndRetainedPathsAreNotMutated() {
        val resources = IntroDrawResources()
        val point = Offset(20f, 30f)
        val a = resources.light(Color.Red, point, 40f, .1f)
        val b = resources.light(Color.Red, point, 40f, .1f)
        assertNotSame(a, b)
        resources.beginFrame()
        assertSame(a, resources.light(Color.Red, point, 40f, .1f))
        assertSame(b, resources.light(Color.Red, point, 40f, .1f))
        val start = Offset(10f, 30f)
        val middle = Offset(20f, 10f)
        val end = Offset(30f, 30f)
        val path = resources.peakPath(start, middle, end, false)
        val originalBounds = path.getBounds()
        assertSame(path, resources.peakPath(start, middle, Offset.Zero, false))
        val complete = resources.peakPath(start, middle, end, true)
        assertNotSame(path, complete)
        assertEquals(originalBounds, path.getBounds())
        assertSame(complete, resources.peakPath(start, middle, end, true))
    }

    @Test fun cachedLightAndBrandPathMatchOriginalPixelsAcrossFrames() {
        val referenceVisible = mutableStateOf(true)
        val opacity = mutableFloatStateOf(.1f)
        val color = mutableStateOf(Color(0xFFBD87F1))
        val offset = mutableFloatStateOf(0f)
        val width = mutableStateOf(180.dp)
        val complete = mutableStateOf(false)
        rule.setContent {
            val w = width.value
            val resources = remember { IntroDrawResources() }
            Box(Modifier.testTag("comparison")) {
                Canvas(Modifier.size(w, 120.dp).drawWithContent { if (referenceVisible.value) drawContent() }.background(Color.Black).testTag("reference")) {
                    val point = Offset(size.width * .45f + offset.floatValue, size.height * .5f)
                    val radius = size.maxDimension * .5f
                    val alpha = opacity.floatValue
                    val tint = color.value
                    val stops = (0..12).map { i ->
                        val r = i / 12f
                        val floor = exp(-4.5f)
                        val k = ((exp(-4.5f * r * r) - floor) / (1f - floor)).coerceIn(0f, 1f)
                        r to tint.copy(alpha = alpha * k)
                    }.toTypedArray()
                    drawCircle(Brush.radialGradient(*stops, center = point, radius = radius),
                        radius = radius, center = point, blendMode = BlendMode.Plus)
                    val path = Path().apply {
                        moveTo(point.x - 20f, point.y + 20f)
                        lineTo(point.x, point.y - 20f)
                        if (complete.value) lineTo(point.x + 20f, point.y + 20f)
                    }
                    drawPath(path, Color.White, style = Stroke(3f))
                }
                Canvas(Modifier.size(w, 120.dp).drawWithContent { if (!referenceVisible.value) drawContent() }.background(Color.Black).testTag("candidate")) {
                    resources.beginFrame()
                    val point = Offset(size.width * .45f + offset.floatValue, size.height * .5f)
                    val radius = size.maxDimension * .5f
                    drawCircle(resources.light(color.value, point, radius, opacity.floatValue),
                        radius = radius, center = point, blendMode = BlendMode.Plus)
                    drawPath(resources.peakPath(Offset(point.x - 20f, point.y + 20f),
                        Offset(point.x, point.y - 20f), Offset(point.x + 20f, point.y + 20f), complete.value),
                        Color.White, style = Stroke(3f))
                }
            }
        }
        repeat(8) { i ->
            rule.runOnIdle {
                if (i % 2 == 0) {
                    opacity.floatValue = .1f + i * .02f
                    offset.floatValue = i.toFloat()
                    color.value = if (i % 4 == 0) Color(0xFFBD87F1) else Color(0xFF31CAA6)
                    complete.value = i >= 2
                    if (i == 4) width.value = 140.dp
                }
            }
            // Draw both at the same screen origin without recreating the cached resources.
            rule.runOnIdle { referenceVisible.value = true }
            val a = rule.onNodeWithTag("comparison").captureToImage().toPixelMap()
            rule.runOnIdle { referenceVisible.value = false }
            val b = rule.onNodeWithTag("comparison").captureToImage().toPixelMap()
            assertEquals(a.width, b.width)
            assertEquals(a.height, b.height)
            for (y in 0 until a.height) for (x in 0 until a.width)
                assertEquals("frame $i pixel ($x,$y)", a[x, y], b[x, y])
        }
    }
}

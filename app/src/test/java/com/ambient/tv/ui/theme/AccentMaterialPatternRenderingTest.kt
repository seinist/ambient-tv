package com.ambient.tv.ui.theme

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ColorSpace
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.display.uiHdrHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccentMaterialPatternRenderingTest {
    private val gold = Color(0xFFE5A00D)

    @Test fun engravedAndBrushedStructuresAreVisibleAndTileSeamlessly() {
        for (style in listOf(AccentStyle.GUILLOCHE, AccentStyle.ANODIZED)) {
            val stops = accentMaterialStops(gold, style)
            val patterned = render { drawRect(accentBrush(gold, style)) }
            val plain = render { drawRect(Brush.verticalGradient(*stops.toTypedArray())) }
            try {
                assertFalse("$style must show its structure", patterned.sameAs(plain))
                // Both tiles repeat every 24 px horizontally; the gradient only varies vertically.
                for (y in listOf(3, 9, 15, 21)) for (x in 0 until 24) {
                    assertColorEquals("$style at ($x,$y)", patterned.getColor(x, y), patterned.getColor(x + 24, y))
                }
            } finally {
                patterned.recycle()
                plain.recycle()
            }
        }
    }

    @Test fun velvetIsDeepInTheMiddleAndLitAlongEveryEdge() {
        val bitmap = render { drawRect(accentBrush(gold, AccentStyle.VELVET)) }
        try {
            fun lum(x: Int, y: Int) = bitmap.getColor(x, y).luminance()
            val center = lum(WIDTH / 2, HEIGHT / 2)
            for ((x, y) in listOf(1 to HEIGHT / 2, WIDTH - 2 to HEIGHT / 2, WIDTH / 2 to 0, WIDTH / 2 to HEIGHT - 1)) {
                assertTrue("edge ($x,$y) must be lighter than the centre", lum(x, y) > center)
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun newMaterialsRenderOpaqueFiniteSdrAndHdrSurfaces() {
        val accents = listOf(gold, Color.Black, Color.White, uiHdrHighlight(Color(0xFF5DA9FF), 2f))
        val styles = listOf(AccentStyle.SMOKE, AccentStyle.LACQUER, AccentStyle.GUILLOCHE,
            AccentStyle.VELVET, AccentStyle.FILIGREE, AccentStyle.ANODIZED)
        for (accent in accents) for (style in styles) {
            val bitmap = render {
                drawRect(accentBrush(accent, style))
                drawOutline(Outline.Rectangle(Rect(4f, 4f, WIDTH - 4f, HEIGHT - 4f)),
                    accentFocusBorderBrush(accent, style), style = Stroke(3f))
            }
            try {
                for (y in 0 until HEIGHT step 3) for (x in 0 until WIDTH step 5) {
                    val pixel = bitmap.getColor(x, y)
                    assertTrue("$style / $accent at ($x,$y)", pixel.alpha() > .99f && pixel.components.all { it.isFinite() })
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun lacquerCarriesANarrowBrightReflectionNearTheTop() {
        val bitmap = render { drawRect(accentBrush(gold, AccentStyle.LACQUER)) }
        try {
            val band = bitmap.getColor(20, (HEIGHT * .16f).toInt()).luminance()
            assertTrue(band > bitmap.getColor(20, 1).luminance())
            assertTrue(band > bitmap.getColor(20, HEIGHT - 2).luminance())
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun onlyFiligreeDrawsASecondInsetRim() {
        val density = Density(1f)
        val size = Size(WIDTH.toFloat(), HEIGHT.toFloat())
        for (style in AccentStyle.entries.filter { it != AccentStyle.FILIGREE }) {
            assertNull(style.name, accentInnerRim(style, RectangleShape, 2f, size, LayoutDirection.Ltr, density))
        }
        assertNull(accentInnerRim(AccentStyle.FILIGREE, RectangleShape, 2f, Size(6f, 6f), LayoutDirection.Ltr, density))
        assertNull(accentInnerRim(AccentStyle.FILIGREE, RectangleShape, Float.NaN, size, LayoutDirection.Ltr, density))
        val rim = accentInnerRim(AccentStyle.FILIGREE, RoundedCornerShape(6.dp), 2f, size, LayoutDirection.Ltr, density)
        assertNotNull(rim)
        val bitmap = render { drawAccentInnerRim(rim, accentFocusBorderBrush(gold, AccentStyle.FILIGREE), 1f) }
        val hidden = render { drawAccentInnerRim(rim, accentFocusBorderBrush(gold, AccentStyle.FILIGREE), 0f) }
        try {
            // The rim sits inside the outer border (0–2 px) and leaves the centre untouched.
            val inset = checkNotNull(rim).offset.toInt()
            assertTrue(maxOf(bitmap.getColor(WIDTH / 2, inset - 1).alpha(), bitmap.getColor(WIDTH / 2, inset).alpha()) > .2f)
            assertEquals(0f, bitmap.getColor(WIDTH / 2, 0).alpha(), .001f)
            assertEquals(0f, bitmap.getColor(WIDTH / 2, HEIGHT / 2).alpha(), .001f)
            for (y in 0 until HEIGHT) for (x in 0 until WIDTH) assertEquals(0f, hidden.getColor(x, y).alpha(), 0f)
        } finally {
            bitmap.recycle()
            hidden.recycle()
        }
    }

    @Test fun everyGestureDrawsOnEveryMaterialWithinItsBounds() {
        val bounds = Outline.Rectangle(Rect(4f, 4f, WIDTH - 4f, HEIGHT - 4f))
        for (gesture in AccentGesture.entries.filter { it != AccentGesture.HALO }) {
            val paints = AccentMotionPaints(gold, gesture)
            for (style in AccentStyle.entries) {
                val static = render { drawOutline(bounds, accentFocusBorderBrush(gold, style), style = Stroke(3f)) }
                val moving = render {
                    drawOutline(bounds, accentFocusBorderBrush(gold, style), style = Stroke(3f))
                    paints.drawOutline(this, bounds, AccentMotionFrame(.45f, 1f), drawStyle = Stroke(3f))
                }
                try {
                    var difference = 0f
                    for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
                        val a = static.getColor(x, y)
                        val b = moving.getColor(x, y)
                        if (a.alpha() == 0f) assertEquals("$gesture on $style outside its stroke", 0f, b.alpha(), .001f)
                        difference = maxOf(difference, abs(a.red() - b.red()), abs(a.green() - b.green()), abs(a.blue() - b.blue()))
                    }
                    assertTrue("$gesture must be visible on $style", difference > .003f)
                } finally {
                    static.recycle()
                    moving.recycle()
                }
            }
        }
    }

    private fun render(draw: DrawScope.() -> Unit): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.RGBA_F16, true,
            ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB))
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()),
            Size(WIDTH.toFloat(), HEIGHT.toFloat()), draw)
        return bitmap
    }

    private fun android.graphics.Color.luminance(): Float =
        Color(red(), green(), blue(), 1f, androidx.compose.ui.graphics.colorspace.ColorSpaces.LinearExtendedSrgb).luminance()

    private fun assertColorEquals(message: String, expected: android.graphics.Color, actual: android.graphics.Color) {
        assertEquals("$message red", expected.red(), actual.red(), .002f)
        assertEquals("$message green", expected.green(), actual.green(), .002f)
        assertEquals("$message blue", expected.blue(), actual.blue(), .002f)
    }

    private companion object {
        const val WIDTH = 96
        const val HEIGHT = 32
    }
}

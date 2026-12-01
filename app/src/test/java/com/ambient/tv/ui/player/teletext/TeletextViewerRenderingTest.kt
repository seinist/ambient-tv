package com.ambient.tv.ui.player.teletext

import android.app.Application
import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.IntState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.ambient.tv.livetv.teletext.TELETEXT_COLORS
import com.ambient.tv.livetv.teletext.TeletextCell
import com.ambient.tv.livetv.teletext.TeletextRow
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
class TeletextViewerRenderingTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun cachedDrawingMatchesOriginalAcrossBlinkMixAndRowChanges() {
        val rows = mutableStateOf(sampleRows())
        val mix = mutableStateOf(false)
        val tick = mutableIntStateOf(0)
        val referenceVisible = mutableStateOf(false)
        var passes = 0
        val onCompose: () -> Unit = { passes++ }
        rule.setContent {
            Box(Modifier.testTag("comparison")) {
                Candidate(rows.value, mix.value, tick, referenceVisible, onCompose)
                Original(rows.value, mix.value, tick,
                    Modifier.size(400.dp, 300.dp).drawWithContent {
                        if (referenceVisible.value) drawContent()
                    }.testTag("reference"))
            }
        }
        for (mixed in listOf(false, true)) {
            rule.runOnIdle { mix.value = mixed }
            for (change in 0..1) {
                rule.runOnIdle {
                    rows.value = sampleRows().let { if (change == 0) it else
                        it.map { row -> row.copy(cells = row.cells.map { cell -> cell.copy(flash = false) }) } }
                }
                var stable = 0
                rule.runOnIdle { stable = passes }
                for (value in listOf(0, 1, 2, 3)) {
                    rule.runOnIdle { tick.intValue = value; referenceVisible.value = false }
                    val actual = rule.onNodeWithTag("comparison").captureToImage().asAndroidBitmap()
                    rule.runOnIdle { referenceVisible.value = true }
                    val expected = rule.onNodeWithTag("comparison").captureToImage().asAndroidBitmap()
                    assertTrue("mix=$mixed change=$change blink=$value", expected.sameAs(actual))
                    rule.runOnIdle { assertEquals(stable, passes) }
                }
            }
        }
    }

    private fun sampleRows(): List<TeletextRow> = List(25) { row ->
        TeletextRow(List(40) { column ->
            TeletextCell(char = "Äöß£§←■éabc "[column % 12],
                mosaic = if (column % 3 == 0) column % 64 else -1,
                separated = column % 2 == 0, foreground = column % 8, background = row % 8,
                doubleHeight = row == 3, flash = column % 4 == 0, conceal = column % 7 == 0)
        }, doubleHeight = row == 3, hidden = row == 4)
    }

    @Composable
    private fun Candidate(rows: List<TeletextRow>, mix: Boolean, tick: IntState, referenceVisible: State<Boolean>, onCompose: () -> Unit) {
        SideEffect { onCompose() }
        TeletextPageCanvas(rows, mix, tick, Modifier.size(400.dp, 300.dp).drawWithContent {
            if (!referenceVisible.value) drawContent()
        }.testTag("cached"))
    }

    /** Original drawing implementation, deliberately independent of the cached Canvas. */
    @Composable
    private fun Original(rows: List<TeletextRow>, mix: Boolean, tick: IntState, modifier: Modifier) {
        val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER } }
        Canvas(modifier) {
            val blinkOn = tick.intValue % 2 == 0
            val cellW = size.width / 40f
            val cellH = size.height / 25f
            paint.textScaleX = 1f
            paint.textSize = cellH * 0.92f
            val glyph = paint.measureText("M").takeIf { it > 0f } ?: cellW
            paint.textScaleX = (cellW * 0.98f / glyph).coerceIn(0.5f, 2f)
            rows.forEachIndexed { r, row ->
                if (row.hidden) return@forEachIndexed
                val rowHeight = if (row.doubleHeight) cellH * 2 else cellH
                val top = r * cellH
                row.cells.forEachIndexed { c, cell ->
                    val left = c * cellW
                    if (!mix) drawRect(Color(0xFF000000.toInt() or TELETEXT_COLORS[cell.background]), Offset(left, top), Size(cellW + 0.6f, rowHeight + 0.6f))
                    if ((cell.flash && !blinkOn) || cell.conceal) return@forEachIndexed
                    val fg = Color(0xFF000000.toInt() or TELETEXT_COLORS[cell.foreground])
                    val height = if (cell.doubleHeight) cellH * 2 else cellH
                    if (cell.mosaic >= 0) {
                        val sw = cellW / 2f
                        val sh = height / 3f
                        val gap = if (cell.separated) cellW / 8f else 0f
                        for (bit in 0 until 6) if (cell.mosaic and (1 shl bit) != 0) {
                            drawRect(fg, Offset(left + (bit % 2) * sw + gap, top + (bit / 2) * sh + gap),
                                Size(sw - gap + 0.4f, sh - gap + 0.4f))
                        }
                    } else if (cell.char != ' ') {
                        paint.color = android.graphics.Color.rgb(TELETEXT_COLORS[cell.foreground] shr 16 and 0xFF,
                            TELETEXT_COLORS[cell.foreground] shr 8 and 0xFF, TELETEXT_COLORS[cell.foreground] and 0xFF)
                        if (mix) paint.setShadowLayer(cellH * 0.12f, 0f, 0f, android.graphics.Color.BLACK) else paint.clearShadowLayer()
                        drawIntoCanvas { canvas ->
                            val native = canvas.nativeCanvas
                            native.save()
                            native.translate(left + cellW / 2f, top)
                            if (cell.doubleHeight) native.scale(1f, 2f)
                            native.drawText(cell.char.toString(), 0f, cellH * 0.8f, paint)
                            native.restore()
                        }
                    }
                }
            }
        }
    }
}

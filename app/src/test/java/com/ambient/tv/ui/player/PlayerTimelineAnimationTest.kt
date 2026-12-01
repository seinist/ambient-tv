package com.ambient.tv.ui.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.domain.model.VideoChapter
import com.ambient.tv.util.createAndroidComposeRule
import kotlin.random.Random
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
@Config(sdk = [35], application = Application::class, qualifiers = "w960dp-h540dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerTimelineAnimationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun widthMatchesStaticFillRounding() {
        val random = Random(642)
        repeat(20000) {
            val max = random.nextInt(0, 262143)
            val min = random.nextInt(max + 1)
            val progress = if (it % 2 == 0) random.nextFloat() else Float.fromBits(random.nextInt())
            val fraction = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
            assertEquals(Math.round(max * fraction).coerceIn(min, max), playerOsdProgressWidth(min, max, progress))
        }
    }

    @Test fun chapterGapFractionsPreserveOrderEndpointsAndPixelRounding() {
        val random = Random(642)
        repeat(4000) { iteration ->
            val duration = when (iteration % 4) {
                0 -> 0L
                1 -> Long.MAX_VALUE
                else -> random.nextLong(1L, 2_000_000L)
            }
            val chapters = List(random.nextInt(0, 101)) {
                VideoChapter(when (random.nextInt(5)) {
                    0 -> 0L
                    1 -> duration
                    2 -> Long.MIN_VALUE
                    else -> random.nextLong(-1L, 2_000_000L)
                })
            }
            val fractions = seekChapterGapFractions(chapters, duration)
            for (width in listOf(0f, 137f, 1920f, 3840f)) {
                val expected = chapters.filter { it.startMs > 0L && it.startMs < duration }
                    .map { (it.startMs.toDouble() / duration).toFloat().coerceIn(0f, 1f) * width }
                assertEquals(expected.size, fractions.size)
                for (index in fractions.indices) {
                    assertEquals(expected[index].toRawBits(), (fractions[index] * width).toRawBits())
                }
            }
        }
    }

    @Test fun deferredTrackMatchesStaticTrackPixelsWithoutFrameRecomposition() {
        val progress = mutableFloatStateOf(.1f)
        val direction = mutableStateOf(LayoutDirection.Ltr)
        var passes = 0
        val countPass: () -> Unit = { passes++ }
        rule.setContent {
            AmbientTvTheme {
                CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                    Column(Modifier.width(137.dp)) {
                        DeferredTrack(progress, countPass)
                        PlayerOsdProgressTrack(progress.floatValue, Modifier.testTag("static"), height = 8.dp)
                    }
                }
            }
        }
        for (dir in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
            rule.runOnIdle { direction.value = dir }
            rule.waitForIdle()
            var stable = 0
            rule.runOnIdle { stable = passes }
            for (p in listOf(0f, .013f, .1234f, .5f, .789f, 1f, Float.NaN)) {
                rule.runOnIdle { progress.floatValue = p }
                val deferred = rule.onNodeWithTag("deferred").captureToImage().asAndroidBitmap()
                val original = rule.onNodeWithTag("static").captureToImage().asAndroidBitmap()
                assertTrue("Track pixels differ for $dir at $p", deferred.sameAs(original))
                rule.runOnIdle { assertEquals(stable, passes) }
            }
        }
    }

    @Composable
    private fun DeferredTrack(progress: State<Float>, countPass: () -> Unit) {
        SideEffect { countPass() }
        PlayerOsdProgressTrack(progress, Modifier.testTag("deferred"), height = 8.dp)
    }

    // With autoAdvance disabled, explicitly flush Android snapshot/layout work between
    // virtual frames. Frame advancement alone need not process an Android looper task
    // that starts the animation or publishes the newly composed semantics.
    private fun advancePlayheadUntil(condition: () -> Boolean) {
        repeat(64) {
            var reached = false
            rule.runOnIdle { reached = condition() }
            if (reached) return
            rule.mainClock.advanceTimeByFrame()
            rule.waitForIdle()
        }
        rule.runOnIdle { assertTrue("Playhead did not reach the expected boundary in 64 frames", condition()) }
    }

    @Test fun realPlayheadAnimationRetainsExitPositionWithoutRecomposingOnEveryFrame() {
        val target = mutableStateOf<Float?>(null)
        var passes = 0
        var latest: SeekPlayheadVisual? = null
        rule.setContent {
            val visual = rememberSeekPlayheadVisual(target.value)
            SideEffect { passes++; latest = visual }
            if (visual.hasAlpha) Canvas(Modifier.size(30.dp).testTag("animated-playhead")) {
                drawRect(Color.White.copy(alpha = visual.alpha))
            }
        }
        rule.onNodeWithTag("animated-playhead").assertDoesNotExist()
        rule.mainClock.autoAdvance = false
        try {
            rule.runOnIdle { target.value = .6f }
            // The first animation frame follows snapshot delivery and effect launch.
            // Advance until the actual positive-opacity boundary rather than assuming
            // that a fixed count of virtual frames schedules all three stages.
            advancePlayheadUntil { latest?.fraction == .6f && latest?.hasAlpha == true }
            rule.mainClock.advanceTimeByFrame()
            rule.onNodeWithTag("animated-playhead").assertExists()
            var stable = 0
            rule.runOnIdle {
                stable = passes
                assertEquals(.6f, checkNotNull(latest).fraction, 0f)
            }
            repeat(3) {
                rule.mainClock.advanceTimeBy(16)
                rule.runOnIdle { assertEquals(stable, passes) }
            }
            advancePlayheadUntil { latest?.alpha == 1f }
            rule.runOnIdle { target.value = null }
            advancePlayheadUntil { latest?.alpha?.let { it > 0f && it < 1f } == true }
            rule.onNodeWithTag("animated-playhead").assertExists()
            rule.runOnIdle { assertEquals(.6f, checkNotNull(latest).fraction, 0f) }
            advancePlayheadUntil { latest?.hasAlpha == false }
            rule.mainClock.advanceTimeByFrame()
            rule.onNodeWithTag("animated-playhead").assertDoesNotExist()
        } finally {
            rule.mainClock.autoAdvance = true
        }
    }

    @Test fun playheadOnlyRecomposesAtPositiveOpacityBoundaries() {
        val opacity = mutableFloatStateOf(0f)
        var passes = 0
        rule.setContent {
            val positive = remember { derivedStateOf(structuralEqualityPolicy()) { opacity.floatValue > 0f } }
            val visual = remember { SeekPlayheadVisual(.5f, opacity, positive) }
            SideEffect { passes++ }
            if (visual.hasAlpha) {
                Canvas(Modifier.size(30.dp).testTag("playhead")) {
                    drawRect(Color.White.copy(alpha = visual.alpha))
                }
            }
        }
        rule.onNodeWithTag("playhead").assertDoesNotExist()
        rule.runOnIdle { opacity.floatValue = .1f }
        rule.onNodeWithTag("playhead").assertExists()
        var stable = 0
        rule.runOnIdle { stable = passes }
        for (value in listOf(.25f, .5f, 1f, .9f, .01f)) {
            rule.runOnIdle { opacity.floatValue = value }
            rule.onNodeWithTag("playhead").captureToImage()
            rule.runOnIdle { assertEquals(stable, passes) }
        }
        rule.runOnIdle { opacity.floatValue = 0f }
        rule.onNodeWithTag("playhead").assertDoesNotExist()
        rule.runOnIdle { assertTrue(passes > stable) }
    }
}

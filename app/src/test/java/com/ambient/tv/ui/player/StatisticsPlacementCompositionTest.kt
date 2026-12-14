package com.ambient.tv.ui.player

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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
@Config(sdk = [35], application = PlaybackSeekStopTest.PreferencesApplication::class, qualifiers = "w960dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatisticsPlacementCompositionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun identicalMeasuredRequestsReusePlacementAcrossTelemetryTicks() {
        val chrome = PlayerChromeState()
        val tick = mutableIntStateOf(0)
        val width = mutableIntStateOf(120)
        var placement: StatisticsCardPlacement? = null
        rule.setContent {
            CompositionLocalProvider(LocalPlayerChromeState provides chrome) {
                Box(Modifier.fillMaxSize()) {
                    val current = rememberStatisticsCardPlacement(StatisticsCardKind.FPS, 0)
                    val value = tick.intValue
                    val cardWidth = width.intValue
                    SideEffect { placement = current; check(value >= 0) }
                    Box(current.modifier().size(cardWidth.dp, 80.dp))
                }
            }
        }
        lateinit var initial: StatisticsCardPlacement
        rule.runOnIdle {
            initial = requireNotNull(placement)
            assertNotNull(initial.position)
        }
        repeat(5) {
            rule.runOnIdle { tick.intValue++ }
            rule.runOnIdle { assertSame(initial, placement) }
        }
        rule.runOnIdle { width.intValue = 160 }
        rule.runOnIdle {
            assertNotSame(initial, placement)
            assertEquals(initial.position, placement?.position)
            assertEquals(160, chrome.statisticsLayout.snapshot().getValue(StatisticsCardKind.FPS).size.width)
        }
    }

    @Test fun alphaChangesInGraphicsLayerWithoutRecomposingTheCard() {
        val opacity = mutableFloatStateOf(1f)
        val placement = StatisticsCardPlacement(40.dp, 40.dp, IntOffset.Zero,
            {}, { IntOffset.Zero }, opacity, false)
        var compositions = 0
        rule.setContent {
            Box(Modifier.size(40.dp).background(Color.Black).testTag("card-parent")) {
                CardProbe(placement) { compositions++ }
            }
        }
        fun centreRed(): Float {
            val pixels = rule.onNodeWithTag("card-parent").captureToImage().toPixelMap()
            return pixels[pixels.width / 2, pixels.height / 2].red
        }
        assertEquals(1f, centreRed(), 0.02f)
        var initial = 0
        rule.runOnIdle { initial = compositions; opacity.floatValue = 0.5f }
        assertEquals(0.5f, centreRed(), 0.03f)
        rule.runOnIdle { assertEquals(initial, compositions); opacity.floatValue = 0f }
        assertEquals(0f, centreRed(), 0.02f)
        rule.runOnIdle { assertEquals(initial, compositions) }
    }

    @Composable
    private fun CardProbe(placement: StatisticsCardPlacement, composed: () -> Unit) {
        SideEffect { composed() }
        Box(placement.modifier().size(40.dp).background(Color.Red))
    }
}

package com.ambient.tv.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w960dp-h720dp-land-mdpi")
class ThemeProjectionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun knownSdrPopupPreservesHdrHostAndUsesExactDesignPalette() {
        lateinit var state: com.ambient.tv.ui.display.UiHdrState
        var show by mutableStateOf(false)
        var parentPrimary = Color.Unspecified
        var popupPrimary = Color.Unspecified
        var popupState: com.ambient.tv.ui.display.UiHdrState? = null
        var popupSeen = false
        rule.runOnUiThread {
            state = com.ambient.tv.ui.display.UiHdrState(rule.activity.window)
        }
        try {
            rule.setContent {
                CompositionLocalProvider(com.ambient.tv.ui.display.LocalUiHdrState provides state) {
                    AmbientTvTheme {
                        val primary = MaterialTheme.colorScheme.primary
                        SideEffect { parentPrimary = primary }
                        if (show) com.ambient.tv.ui.display.UiResolutionPopup {
                            val color = MaterialTheme.colorScheme.primary
                            val owner = com.ambient.tv.ui.display.LocalUiHdrState.current
                            SideEffect {
                                popupSeen = true
                                popupPrimary = color
                                popupState = owner
                            }
                            androidx.tv.material3.Text("SDR popup")
                        }
                    }
                }
            }
            var original = Color.Unspecified
            rule.runOnIdle {
                original = parentPrimary
                val eligible = com.ambient.tv.ui.display.UiHdrEligibility(
                    35, true, true, true, true, true, 2f,
                )
                state.update(eligible, "video")
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
                state.update(eligible, "video")
                show = true
            }
            rule.runOnIdle {
                org.junit.Assert.assertTrue(popupSeen)
                assertEquals(original, popupPrimary)
                org.junit.Assert.assertNull(popupState)
                org.junit.Assert.assertFalse(state.suspended)
                assertEquals(2f, state.headroom, 0f)
                assertEquals(com.ambient.tv.ui.display.uiHdrHighlight(original, 2f), parentPrimary)
                assertEquals(android.content.pm.ActivityInfo.COLOR_MODE_HDR, rule.activity.window.colorMode)
                show = false
            }
            rule.runOnIdle {
                assertEquals(2f, state.headroom, 0f)
                assertEquals(android.content.pm.ActivityInfo.COLOR_MODE_HDR, rule.activity.window.colorMode)
            }
        } finally { rule.runOnUiThread { state.reset() } }
    }

    @Test fun projectionsSurviveScaleChangesButFollowActualThemeInputs() {
        var scale by mutableStateOf(1f)
        var accent by mutableStateOf("#123456")
        var theme by mutableStateOf("dark")
        var style by mutableStateOf("glass")
        var handheld by mutableStateOf(false)
        var complementary by mutableStateOf(false)
        var playbackHex by mutableStateOf("#00FFCC")
        var palette: ControlPalette? = null
        var playback: PlaybackAccent? = null
        var primary = Color.Unspecified
        var mobilePrimary = Color.Unspecified
        var surface = Color.Unspecified
        var density = 0f
        var headline = 0.sp
        var headlineLineHeight = 0.sp
        rule.setContent {
            CompositionLocalProvider(LocalHandheldUi provides handheld) {
                AmbientTvTheme(
                    uiScale = scale, accentColorKey = "custom", customAccentHex = accent,
                    themeModeKey = theme, accentStyleKey = style,
                    complementaryPlayback = complementary, customPlaybackAccentHex = playbackHex,
                ) {
                    val currentPalette = LocalControlPalette.current
                    val currentPlayback = LocalPlaybackAccent.current
                    val currentPrimary = MaterialTheme.colorScheme.primary
                    val currentMobilePrimary = androidx.compose.material3.MaterialTheme.colorScheme.primary
                    val currentSurface = MaterialTheme.colorScheme.surface
                    val currentDensity = LocalDensity.current.density
                    val currentHeadline = MaterialTheme.typography.headlineLarge.fontSize
                    val currentHeadlineLineHeight = MaterialTheme.typography.headlineLarge.lineHeight
                    SideEffect {
                        palette = currentPalette
                        playback = currentPlayback
                        primary = currentPrimary
                        mobilePrimary = currentMobilePrimary
                        surface = currentSurface
                        density = currentDensity
                        headline = currentHeadline
                        headlineLineHeight = currentHeadlineLineHeight
                    }
                }
            }
        }
        lateinit var initialPalette: ControlPalette
        lateinit var initialPlayback: PlaybackAccent
        var initialDensity = 0f
        rule.runOnIdle {
            initialPalette = checkNotNull(palette)
            initialPlayback = checkNotNull(playback)
            initialDensity = density
            assertEquals(accessibleAccent(accentColorFor("custom", accent), AppSurface), primary)
            assertEquals(primary, mobilePrimary)
            scale = 1.2f
        }
        rule.runOnIdle {
            assertSame(initialPalette, palette)
            assertSame(initialPlayback, playback)
            assertEquals(initialDensity * 1.2f, density, .001f)
            theme = "oled"
            accent = "#FF00CC"
            style = "pearl"
            complementary = true
            handheld = true
        }
        rule.runOnIdle {
            assertNotSame(initialPalette, palette)
            assertEquals(Color(0xFF090909), surface)
            assertEquals(accessibleAccent(accentColorFor("custom", accent), surface), primary)
            assertEquals(primary, mobilePrimary)
            assertEquals(AccentStyle.PEARL, palette?.style)
            assertEquals(PlaybackAccent(Color(0xFF00FFCC), accessibleAccent(Color(0xFF00FFCC), surface)), playback)
            assertEquals(28.sp, headline)
            assertEquals(34.sp, headlineLineHeight)
            playbackHex = "#AA3300"
        }
        rule.runOnIdle {
            assertEquals(Color(0xFFAA3300), playback?.indicator)
            assertEquals(accessibleAccent(Color(0xFFAA3300), surface), playback?.text)
        }
    }
}

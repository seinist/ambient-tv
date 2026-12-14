package com.ambient.tv.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ambient.tv.network.ArtworkNetworkState
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ArtworkCandidateNetworkTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun activePrimaryReusesItsObserverAndFallbackIsDisposedOnRecovery() {
        var index by mutableIntStateOf(0)
        var primary by mutableStateOf(ArtworkNetworkState())
        var fallback by mutableStateOf(ArtworkNetworkState(blocked = true))
        var fallbackStarts = 0
        var fallbackStops = 0
        var active: ArtworkNetworkState? = null
        rule.setContent {
            val state = activeArtworkNetworkState(index, primary) {
                DisposableEffect(index) {
                    fallbackStarts++
                    onDispose { fallbackStops++ }
                }
                fallback
            }
            SideEffect { active = state }
        }
        rule.runOnIdle {
            assertSame(primary, active)
            assertEquals(0, fallbackStarts)
            primary = primary.update(true)
        }
        rule.runOnIdle {
            assertSame(primary, active)
            assertEquals(0, fallbackStarts)
            index = 1
        }
        rule.runOnIdle {
            assertSame(fallback, active)
            assertEquals(1, fallbackStarts)
            assertEquals(0, fallbackStops)
            fallback = fallback.update(false)
        }
        rule.runOnIdle {
            assertSame(fallback, active)
            assertEquals(1L, active?.recovery)
            primary = primary.update(false)
            // ArtworkImage resets candidateIndex when primary recovery changes.
            index = 0
        }
        rule.runOnIdle {
            assertSame(primary, active)
            assertEquals(1L, active?.recovery)
            assertEquals(1, fallbackStarts)
            assertEquals(1, fallbackStops)
            index = 1
        }
        rule.runOnIdle {
            assertSame(fallback, active)
            assertEquals(2, fallbackStarts)
        }
    }

    @Test fun backdropOnlyObservesUnresolvedOutgoingLayersAndResumesAfterFailure() {
        var current by mutableStateOf(ArtworkNetworkState())
        var outgoing by mutableStateOf(ArtworkNetworkState(blocked = true))
        var matches by mutableStateOf(true)
        var successful by mutableStateOf<ArtworkNetworkState?>(null)
        var starts = 0
        var stops = 0
        var active: ArtworkNetworkState? = null
        rule.setContent {
            val state = backdropArtworkNetworkState(successful, current, matches) {
                DisposableEffect(Unit) {
                    starts++
                    onDispose { stops++ }
                }
                outgoing
            }
            SideEffect { active = state }
        }
        rule.runOnIdle {
            assertSame(current, active)
            assertEquals(0, starts)
            matches = false
        }
        rule.runOnIdle {
            assertSame(outgoing, active)
            assertEquals(1, starts)
            successful = outgoing
        }
        rule.runOnIdle {
            assertSame(successful, active)
            assertEquals(1, stops)
            outgoing = outgoing.update(false)
            current = current.update(true)
        }
        rule.runOnIdle {
            assertSame(successful, active)
            assertEquals(1, starts)
            successful = null
        }
        rule.runOnIdle {
            assertSame(outgoing, active)
            assertEquals(1L, active?.recovery)
            assertEquals(2, starts)
            matches = true
        }
        rule.runOnIdle {
            assertSame(current, active)
            assertEquals(2, stops)
        }
    }
}

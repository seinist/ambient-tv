package com.ambient.tv.ui.tvheadend

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import com.ambient.tv.ui.player.backend.MpvPlaybackSnapshot
import com.ambient.tv.ui.player.backend.VlcPlaybackSnapshot
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TvhPlaybackChromeRecompositionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun hiddenNativeChromeSkipsPositionTicksButKeepsLiveTimelineAndMetadata() {
        val mpv = mutableStateOf(MpvPlaybackSnapshot(isPlaying = true, durationMs = 60_000L))
        val vlc = mutableStateOf(VlcPlaybackSnapshot(isPlaying = true, durationMs = 60_000L))
        val visible = mutableStateOf(false)
        var mpvPasses = 0
        var vlcPasses = 0
        var mpvPosition = -1L
        var vlcPosition = -1L
        var shownMpv: MpvPlaybackSnapshot? = null
        var shownVlc: VlcPlaybackSnapshot? = null
        rule.setContent {
            MpvChromeProbe(mpv, visible) { mpvPasses++; shownMpv = it }
            VlcChromeProbe(vlc, visible) { vlcPasses++; shownVlc = it }
            MpvClockProbe(mpv) { mpvPosition = it }
            VlcClockProbe(vlc) { vlcPosition = it }
        }
        var initialMpv = 0
        var initialVlc = 0
        rule.runOnIdle { initialMpv = mpvPasses; initialVlc = vlcPasses }
        for (tick in 1..5) {
            rule.runOnIdle {
                mpv.value = mpv.value.copy(positionMs = tick * 250L)
                vlc.value = vlc.value.copy(positionMs = tick * 500L)
            }
            rule.runOnIdle {
                assertEquals(initialMpv, mpvPasses)
                assertEquals(initialVlc, vlcPasses)
                assertEquals(tick * 250L, mpvPosition)
                assertEquals(tick * 500L, vlcPosition)
            }
        }
        rule.runOnIdle {
            mpv.value = mpv.value.copy(audioCodec = "aac")
            vlc.value = vlc.value.copy(hasAudio = true)
        }
        rule.runOnIdle {
            assertEquals("aac", shownMpv?.audioCodec)
            assertEquals(true, shownVlc?.hasAudio)
            assertTrue(mpvPasses > initialMpv)
            assertTrue(vlcPasses > initialVlc)
            visible.value = true
        }
        rule.runOnIdle {
            assertEquals(mpv.value, shownMpv)
            assertEquals(vlc.value, shownVlc)
            initialMpv = mpvPasses
            initialVlc = vlcPasses
            mpv.value = mpv.value.copy(positionMs = 2000L)
            vlc.value = vlc.value.copy(positionMs = 3000L)
        }
        rule.runOnIdle {
            assertTrue(mpvPasses > initialMpv)
            assertTrue(vlcPasses > initialVlc)
            assertEquals(mpv.value, shownMpv)
            assertEquals(vlc.value, shownVlc)
        }
    }

    @Test fun recordingButtonsOnlyInvalidateWhenAnEndpointChanges() {
        val position = mutableLongStateOf(1L)
        var passes = 0
        var availability = RecordingSeekAvailability.NONE
        rule.setContent {
            val value = rememberRecordingSeekAvailability(position, 0L, 60_000L).value
            SideEffect { passes++; availability = value }
        }
        var initial = 0
        rule.runOnIdle { initial = passes; assertEquals(RecordingSeekAvailability.BOTH, availability) }
        for (value in listOf(100L, 20_000L, 59_999L)) {
            rule.runOnIdle { position.longValue = value }
            rule.runOnIdle { assertEquals(initial, passes) }
        }
        rule.runOnIdle { position.longValue = 60_000L }
        rule.runOnIdle {
            assertEquals(RecordingSeekAvailability.BACK, availability)
            assertTrue(passes > initial)
        }
        rule.runOnIdle { position.longValue = 0L }
        rule.runOnIdle { assertEquals(RecordingSeekAvailability.FORWARD, availability) }
    }

    @Composable
    private fun MpvChromeProbe(state: State<MpvPlaybackSnapshot>, visible: State<Boolean>, publish: (MpvPlaybackSnapshot) -> Unit) {
        val value = rememberTvhChromeSnapshot(state, visible.value, ::projectTvhMpvChrome).value
        SideEffect { publish(value) }
    }

    @Composable
    private fun VlcChromeProbe(state: State<VlcPlaybackSnapshot>, visible: State<Boolean>, publish: (VlcPlaybackSnapshot) -> Unit) {
        val value = rememberTvhChromeSnapshot(state, visible.value, ::projectTvhVlcChrome).value
        SideEffect { publish(value) }
    }

    @Composable
    private fun MpvClockProbe(state: State<MpvPlaybackSnapshot>, publish: (Long) -> Unit) {
        val value = state.value.positionMs
        SideEffect { publish(value) }
    }

    @Composable
    private fun VlcClockProbe(state: State<VlcPlaybackSnapshot>, publish: (Long) -> Unit) {
        val value = state.value.positionMs
        SideEffect { publish(value) }
    }
}

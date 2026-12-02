package com.ambient.tv.ui.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.ambient.tv.ui.common.PlaybackStatusBar
import com.ambient.tv.ui.theme.AmbientTvTheme
import com.ambient.tv.util.createAndroidComposeRule
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class MiniPlayerProjectionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val video = PlaybackMetadata(route = "video", title = "Video", source = "files",
        mediaId = "test", durationMs = 10000L, timelineOffsetMs = 2000L)

    @Test fun projectedClockAndProgressPreserveExactPreviousCalculations() {
        val random = Random(642)
        val boundaries = listOf(Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L, 999L, 1000L, 3600000L)
        fun number(): Long = if (random.nextInt(4) == 0) boundaries.random(random)
            else random.nextLong(-100000L, 100000L)
        repeat(20000) {
            val metadata = if (random.nextInt(8) == 0) null else video.copy(
                isLive = random.nextBoolean(),
                liveProgramStartMs = if (random.nextBoolean()) number() else null,
                liveProgramEndMs = if (random.nextBoolean()) number() else null,
                durationMs = number(), timelineOffsetMs = number(),
            )
            val snapshot = BackgroundPlaybackSession.Snapshot(metadata = metadata,
                status = PlaybackStatus(positionMs = number(), durationMs = number()))
            val now = number()
            val duration = if (metadata == null) 0L else snapshot.status.durationMs.takeIf { it > 0L }
                ?: (metadata.durationMs - metadata.timelineOffsetMs).coerceAtLeast(0L)
            val previousLabel = if (metadata?.isLive == true) "LIVE"
                else "${miniFormatDuration(snapshot.status.positionMs)} / ${miniFormatDuration(duration)}"
            val start = metadata?.liveProgramStartMs
            val end = metadata?.liveProgramEndMs
            val previousProgress = when {
                metadata == null -> null
                metadata.isLive && start != null && end != null && end - start > 0L ->
                    ((now - start).toFloat() / (end - start).toFloat()).coerceIn(0f, 1f)
                !metadata.isLive && duration > 0L ->
                    (snapshot.status.positionMs.coerceAtLeast(0L).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                else -> null
            }
            assertEquals(duration, miniPlayerDurationMs(snapshot))
            assertEquals(previousLabel, miniPlayerClock(snapshot).label())
            assertEquals(previousProgress?.toRawBits(), miniPlayerProgress(snapshot) { now }?.toRawBits())
        }
    }

    @Test fun liveClockIsOnlyConsultedForAKnownProgramme() {
        val snapshot = BackgroundPlaybackSession.Snapshot(metadata = video)
        assertEquals(0f, miniPlayerProgress(snapshot) { error("VOD has no wall clock") })
        val live = snapshot.copy(metadata = video.copy(isLive = true))
        assertNull(miniPlayerProgress(live) { error("Unknown live programme has no progress") })
        val programme = live.copy(metadata = video.copy(isLive = true, liveProgramStartMs = 1000L, liveProgramEndMs = 5000L))
        assertEquals(.5f, miniPlayerProgress(programme) { 3000L })
        assertEquals("LIVE", miniPlayerClock(programme).label())
    }

    @Test fun transportChangesDoNotInvalidateMetadataOrPlayIntentConsumers() {
        val snapshot = mutableStateOf(BackgroundPlaybackSession.Snapshot(metadata = video,
            status = PlaybackStatus(playing = true)))
        var chromePasses = 0
        var clockPasses = 0
        var metadata: PlaybackMetadata? = null
        var playing = false
        var clock = ""
        val publishClock: (String) -> Unit = { clockPasses++; clock = it }
        rule.setContent {
            val current = rememberMiniPlayerMetadata(snapshot).value
            val active = rememberMiniPlayerPlaying(snapshot).value
            SideEffect { chromePasses++; metadata = current; playing = active }
            ClockProbe(snapshot, publishClock)
        }
        var stableChrome = 0
        var stableClock = 0
        rule.runOnIdle {
            stableChrome = chromePasses
            stableClock = clockPasses
            assertEquals("0:00 / 0:08", clock)
            snapshot.value = snapshot.value.copy(status = PlaybackStatus(250L, playing = true))
        }
        rule.runOnIdle {
            assertEquals(stableChrome, chromePasses)
            assertEquals(stableClock, clockPasses)
            snapshot.value = snapshot.value.copy(status = PlaybackStatus(1000L, playing = true))
        }
        rule.runOnIdle {
            assertEquals(stableChrome, chromePasses)
            assertTrue(clockPasses > stableClock)
            assertEquals("0:01 / 0:08", clock)
            snapshot.value = snapshot.value.copy(status = PlaybackStatus(1000L, playing = false))
        }
        rule.runOnIdle {
            assertTrue(chromePasses > stableChrome)
            assertEquals(false, playing)
            snapshot.value = snapshot.value.copy(metadata = video.copy(title = "Next", mediaId = "next"))
        }
        rule.runOnIdle {
            assertEquals("Next", metadata?.title)
            snapshot.value = BackgroundPlaybackSession.Snapshot()
        }
        rule.runOnIdle { assertNull(metadata) }
    }

    @Composable
    private fun ClockProbe(snapshot: State<BackgroundPlaybackSession.Snapshot>, publish: (String) -> Unit) {
        val clock = rememberMiniPlayerClock(snapshot).value
        SideEffect { publish(clock.label()) }
        Text(clock.label())
    }

    @Test fun stateDrivenStatusBarDrawsSamePixelsWithoutPerTickComposition() {
        val progress = mutableFloatStateOf(0f)
        val showScalar = mutableStateOf(false)
        var passes = 0
        val onCompose: () -> Unit = { passes++ }
        rule.setContent {
            AmbientTvTheme {
                Box(Modifier.width(137.dp).testTag("comparison")) {
                    StateBar(progress, showScalar, onCompose)
                    ScalarBar(progress, showScalar)
                }
            }
        }
        var stable = 0
        rule.runOnIdle { stable = passes }
        for (value in listOf(.1f, .5f, 1f, Float.NaN, -.1f, 0f)) {
            rule.runOnIdle { progress.floatValue = value; showScalar.value = false }
            val state = rule.onNodeWithTag("comparison").captureToImage().asAndroidBitmap()
            rule.runOnIdle { showScalar.value = true }
            val scalar = rule.onNodeWithTag("comparison").captureToImage().asAndroidBitmap()
            assertTrue("Visual mismatch at progress $value", state.sameAs(scalar))
            rule.runOnIdle { assertEquals(stable, passes) }
        }
    }

    @Composable
    private fun StateBar(progress: State<Float>, showScalar: State<Boolean>, onCompose: () -> Unit) {
        SideEffect { onCompose() }
        PlaybackStatusBar(progress, Modifier.drawWithContent {
            if (!showScalar.value) drawContent()
        }.testTag("state"))
    }

    @Composable
    private fun ScalarBar(progress: State<Float>, showScalar: State<Boolean>) {
        PlaybackStatusBar(progress.value, Modifier.drawWithContent {
            if (showScalar.value) drawContent()
        }.testTag("scalar"))
    }
}

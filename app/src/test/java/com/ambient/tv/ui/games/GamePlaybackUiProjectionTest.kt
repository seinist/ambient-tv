package com.ambient.tv.ui.games

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.PlaybackMetadata
import com.ambient.tv.ui.player.PlaybackStatus
import com.ambient.tv.util.createAndroidComposeRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GamePlaybackUiProjectionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val video = PlaybackMetadata(route = "video", title = "Video", source = "files", mediaId = "test")

    @Test fun ownershipPreservesSourceHandoverButIgnoresTransportTicks() = runBlocking {
        val idle = BackgroundPlaybackSession.Snapshot()
        val playing = idle.copy(metadata = video)
        val replacing = idle.copy(replacingSource = true)
        val states = listOf(idle, idle.copy(generation = 1), playing,
            playing.copy(status = PlaybackStatus(positionMs = 1000)), replacing,
            replacing.copy(status = PlaybackStatus(positionMs = 2000)), playing, idle)
        assertEquals(listOf(false, true, false), flowOf(*states.toTypedArray()).gameDisplayOwnershipChanges().toList())
    }

    @Test fun runningHostDoesNotRecomposeForHistoryGrowthOrPlaybackTicks() {
        val snapshots = MutableStateFlow(BackgroundPlaybackSession.Snapshot())
        val history = mutableStateOf(GameRewindHistory())
        var menu by mutableStateOf(false)
        var hostPasses = 0
        var ownership = false
        var available = false
        var chromeFrames = 0L
        var reportedSeconds = 0f
        rule.setContent {
            val owned = rememberGameDisplayOwnership(snapshots).value
            val canRewind = rememberGameRewindAvailable(history).value
            val frames = gameRewindFramesForChrome(history, menu)
            SideEffect {
                hostPasses++
                ownership = owned
                available = canRewind
                chromeFrames = frames
            }
            RewindReporter(history) { reportedSeconds = it }
        }
        rule.runOnIdle { history.value = GameRewindHistory(60) }
        var stablePasses = 0
        rule.runOnIdle {
            assertEquals(true, available)
            assertEquals(0L, chromeFrames)
            assertEquals(1f, reportedSeconds, 0f)
            stablePasses = hostPasses
            history.value = GameRewindHistory(120)
            snapshots.value = snapshots.value.copy(status = PlaybackStatus(positionMs = 250))
        }
        rule.runOnIdle {
            assertEquals(stablePasses, hostPasses)
            assertEquals(2f, reportedSeconds, 0f)
            menu = true
        }
        rule.runOnIdle {
            assertEquals(120L, chromeFrames)
            history.value = GameRewindHistory(180)
        }
        rule.runOnIdle {
            assertEquals(180L, chromeFrames)
            assertEquals(3f, reportedSeconds, 0f)
            snapshots.value = snapshots.value.copy(metadata = video)
        }
        rule.runOnIdle {
            assertEquals(true, ownership)
            menu = false
        }
        rule.runOnIdle {
            assertEquals(0L, chromeFrames)
            stablePasses = hostPasses
            snapshots.value = BackgroundPlaybackSession.Snapshot(replacingSource = true)
            history.value = GameRewindHistory(240)
        }
        rule.runOnIdle {
            assertEquals(stablePasses, hostPasses)
            assertEquals(true, ownership)
            assertEquals(4f, reportedSeconds, 0f)
            snapshots.value = BackgroundPlaybackSession.Snapshot()
            history.value = GameRewindHistory()
        }
        rule.runOnIdle {
            assertEquals(false, ownership)
            assertEquals(false, available)
            assertEquals(0f, reportedSeconds, 0f)
        }
    }

    @Composable
    private fun RewindReporter(history: State<GameRewindHistory>, report: (Float) -> Unit) {
        val seconds = rememberGameRewindSeconds(history).value
        SideEffect { report(seconds) }
    }
}

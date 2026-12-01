package com.ambient.tv.ui.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import com.ambient.tv.ui.telegram.monogramSessionPosition
import com.ambient.tv.ui.telegram.rememberMonogramChromeSnapshot
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MonogramChromeClockRecompositionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun hiddenChromeIgnoresTransportTicksWhileTheCurrentItemClockKeepsUpdating() {
        val metadata = PlaybackMetadata(route = "telegram_player/1/2", title = "Post",
            source = "telegram", mediaId = "1:2")
        val raw = mutableStateOf(BackgroundPlaybackSession.Snapshot(metadata = metadata,
            status = PlaybackStatus(playing = true, durationMs = 60_000L)))
        val visible = mutableStateOf(false)
        var chromePasses = 0
        var position = -1L
        var chrome: BackgroundPlaybackSession.Snapshot? = null
        rule.setContent {
            ChromeProbe(raw, visible) { chrome = it; chromePasses++ }
            TimelineProbe(raw, "1:2") { position = it }
        }
        var initial = 0
        rule.runOnIdle { initial = chromePasses; assertEquals(0L, position) }
        for (tick in 1..5) {
            rule.runOnIdle {
                raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = tick * 250L))
            }
            rule.runOnIdle {
                assertEquals(initial, chromePasses)
                assertEquals(tick * 250L, position)
            }
        }
        rule.runOnIdle {
            raw.value = raw.value.copy(metadata = metadata.copy(mediaId = "1:3"))
        }
        rule.runOnIdle {
            assertEquals(0L, position)
            assertEquals("1:3", chrome?.metadata?.mediaId)
            assertTrue(chromePasses > initial)
            visible.value = true
        }
        rule.runOnIdle { assertEquals(raw.value, chrome) }
    }

    @Composable
    private fun ChromeProbe(
        raw: State<BackgroundPlaybackSession.Snapshot>,
        visible: State<Boolean>,
        publish: (BackgroundPlaybackSession.Snapshot) -> Unit,
    ) {
        val value = rememberMonogramChromeSnapshot(raw, visible.value).value
        SideEffect { publish(value) }
    }

    @Composable
    private fun TimelineProbe(
        raw: State<BackgroundPlaybackSession.Snapshot>,
        mediaKey: String,
        publish: (Long) -> Unit,
    ) {
        val position = remember(raw, mediaKey) {
            derivedStateOf(structuralEqualityPolicy()) { monogramSessionPosition(raw.value, mediaKey) }
        }.value
        SideEffect { publish(position) }
    }
}

package com.ambient.tv.ui.tvheadend

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import com.ambient.tv.livetv.SeekableLiveBuffer
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TvhLiveClockCompositionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Buffer(var edge: Long, var done: Boolean = false) : SeekableLiveBuffer {
        override val liveWallMs: Long get() = edge
        override val oldestWallMs: Long get() = 0L
        override val finished: Boolean get() = done
        override fun urlAt(wallMs: Long) = "test" to wallMs
        override fun reopenedUrl(url: String): Pair<String, Long>? = null
        override fun stop() = Unit
    }

    @Test fun stationaryDecoderStillObservesWallAndBufferAndHiddenClockStops() {
        val visible = mutableStateOf(true)
        val source = mutableStateOf("first")
        val anchor = mutableStateOf<Long?>(1_000L)
        var now = 6_000L
        var buffer = Buffer(6_000L)
        var timeReads = 0
        var bufferReads = 0
        val readTime = { timeReads++; now }
        val readBuffer: () -> SeekableLiveBuffer? = { bufferReads++; buffer }
        var latest: TvhLiveClock? = null
        rule.setContent {
            if (visible.value) {
                val value = rememberTvhLiveClock(source.value, anchor.value, readTime, readBuffer).value
                SideEffect { latest = value }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.runOnIdle {
            assertEquals(TvhLiveClock(6_000L, 6_000L, false), latest)
            now = 17_000L
            buffer.edge = now
        }
        rule.mainClock.advanceTimeBy(1_100L)
        rule.runOnIdle {
            val current = requireNotNull(latest)
            assertEquals(now, current.wallMs)
            assertTrue(canJumpToLive(true, anchor.value, 5_000L, current.edgeMs, true, current.finished))
            now = 18_000L
            buffer = Buffer(now, true)
            source.value = "second"
            anchor.value = 18_000L
        }
        // Allow snapshot notifications and the recomposer to settle naturally for
        // source/anchor changes, independent of fixed frame-count assumptions.
        rule.mainClock.autoAdvance = true
        rule.runOnIdle {
            assertEquals(TvhLiveClock(18_000L, 18_000L, true), latest)
            anchor.value = null
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        var initialBufferReads = 0
        rule.runOnIdle {
            assertEquals(TvhLiveClock(18_000L, null, false), latest)
            initialBufferReads = bufferReads
            now = 19_000L
        }
        rule.mainClock.advanceTimeBy(1_100L)
        rule.runOnIdle {
            assertEquals(TvhLiveClock(19_000L, null, false), latest)
            assertEquals(initialBufferReads, bufferReads)
            visible.value = false
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        var hiddenReads = 0
        rule.runOnIdle { hiddenReads = timeReads; now = 20_000L }
        rule.mainClock.advanceTimeBy(3_100L)
        rule.runOnIdle { assertEquals(hiddenReads, timeReads) }
    }
}

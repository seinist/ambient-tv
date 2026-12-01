@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.app.Application
import android.util.SparseArray
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.FlagSet
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Media3UiRuntimeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun decoderEventsUpdateUiWithoutPositionPollingAndDisposeListeners() {
        var video: Format? = Format.Builder().setWidth(1920).setHeight(1080).build()
        var audio: Format? = Format.Builder().setChannelCount(2).build()
        var formatReads = 0
        var seekable = false
        var speed = 1f
        val listeners = linkedSetOf<Player.Listener>()
        val analytics = linkedSetOf<AnalyticsListener>()
        val player = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.get(0)
                "toString" -> "Media3 UI runtime fixture"
                "getVideoFormat" -> { formatReads++; video }
                "getAudioFormat" -> { formatReads++; audio }
                "isCurrentMediaItemSeekable" -> seekable
                "getPlaybackParameters" -> PlaybackParameters(speed)
                "addListener" -> { listeners += args!![0] as Player.Listener; null }
                "removeListener" -> { listeners -= args!![0] as Player.Listener; null }
                "addAnalyticsListener" -> { analytics += args!![0] as AnalyticsListener; null }
                "removeAnalyticsListener" -> { analytics -= args!![0] as AnalyticsListener; null }
                else -> error("Unexpected player call: ${method.name}")
            }
        } as ExoPlayer
        val show = mutableStateOf(true)
        var observed: Media3UiRuntime? = null
        rule.setContent {
            if (show.value) {
                val runtime = rememberMedia3UiRuntime(player)
                SideEffect { observed = runtime }
            }
        }
        val time = AnalyticsListener.EventTime(0L, Timeline.EMPTY, 0, null, 0L,
            Timeline.EMPTY, 0, null, 0L, 0L)
        fun batch(vararg flags: Int) {
            val set = FlagSet.Builder()
            val times = SparseArray<AnalyticsListener.EventTime>()
            for (flag in flags) {
                set.add(flag)
                times.put(flag, time)
            }
            val events = AnalyticsListener.Events(set.build(), times)
            analytics.toList().forEach { it.onEvents(player, events) }
        }
        rule.runOnIdle {
            assertEquals(1920, observed!!.videoFormat!!.width)
            assertFalse(observed!!.canSeek)
            assertEquals(1, listeners.size)
            assertEquals(1, analytics.size)
            video = requireNotNull(video).buildUpon().setWidth(3840).setHeight(2160).build()
            audio = requireNotNull(audio).buildUpon().setChannelCount(6).build()
            val before = formatReads
            // Read only once after the complete analytics batch, even when both
            // formats changed. Individual callbacks must not publish stale values.
            analytics.toList().forEach {
                it.onVideoInputFormatChanged(time, Format.Builder().setWidth(640).build(), null)
                it.onAudioInputFormatChanged(time, Format.Builder().setChannelCount(1).build(), null)
            }
            assertEquals(before, formatReads)
            batch(AnalyticsListener.EVENT_VIDEO_INPUT_FORMAT_CHANGED, AnalyticsListener.EVENT_AUDIO_INPUT_FORMAT_CHANGED)
            assertEquals(before + 2, formatReads)
        }
        rule.runOnIdle {
            assertEquals(3840, observed!!.videoFormat!!.width)
            assertEquals(6, observed!!.audioFormat!!.channelCount)
            val before = formatReads
            repeat(10) { batch(AnalyticsListener.EVENT_AUDIO_POSITION_ADVANCING) }
            assertEquals(before, formatReads)
            // Renderer disable need not be accompanied by a Player.Listener event.
            video = null
            batch(AnalyticsListener.EVENT_VIDEO_DISABLED)
        }
        rule.runOnIdle {
            assertNull(observed!!.videoFormat)
            assertEquals(6, observed!!.audioFormat!!.channelCount)
            audio = null
            batch(AnalyticsListener.EVENT_AUDIO_DISABLED)
        }
        rule.runOnIdle {
            assertNull(observed!!.videoFormat)
            assertNull(observed!!.audioFormat)
            video = Format.Builder().setWidth(1280).setHeight(720).build()
            audio = Format.Builder().setChannelCount(2).build()
            batch(AnalyticsListener.EVENT_VIDEO_DISABLED, AnalyticsListener.EVENT_VIDEO_INPUT_FORMAT_CHANGED,
                AnalyticsListener.EVENT_AUDIO_DISABLED, AnalyticsListener.EVENT_AUDIO_INPUT_FORMAT_CHANGED)
        }
        rule.runOnIdle {
            assertEquals(1280, observed!!.videoFormat!!.width)
            assertEquals(2, observed!!.audioFormat!!.channelCount)
            seekable = true
            speed = 1.5f
            val events = Player.Events(FlagSet.Builder()
                .add(Player.EVENT_TIMELINE_CHANGED).add(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED).build())
            listeners.toList().forEach { it.onEvents(player, events) }
        }
        rule.runOnIdle {
            assertTrue(observed!!.canSeek)
            assertEquals(1.5f, observed!!.speed, 0f)
            show.value = false
        }
        rule.runOnIdle {
            assertTrue(listeners.isEmpty())
            assertTrue(analytics.isEmpty())
        }
    }
}

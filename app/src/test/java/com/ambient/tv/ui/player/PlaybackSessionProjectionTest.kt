package com.ambient.tv.ui.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.ambient.tv.domain.model.VideoChapter
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaybackSessionProjectionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun nonSuccessorClockAndChapterLengthDoNotInvalidateOnPositionOnly() {
        val metadata = PlaybackMetadata(route = "plex/item", title = "Item", source = "plex", mediaId = "item")
        val raw = mutableStateOf(BackgroundPlaybackSession.Snapshot(metadata = metadata,
            status = PlaybackStatus(playing = true, durationMs = 60_000L), generation = 7L, wantsToPlay = true))
        val needsClock = mutableStateOf(false)
        var sessionPasses = 0
        var navPasses = 0
        var session: BackgroundPlaybackSession.Snapshot? = null
        var navigation: PlaybackNavigationSnapshot? = null
        rule.setContent {
            SessionProbe(raw, needsClock) { sessionPasses++; session = it }
            NavigationProbe(raw) { navPasses++; navigation = it }
        }
        var initialSession = 0
        var initialNavigation = 0
        rule.runOnIdle { initialSession = sessionPasses; initialNavigation = navPasses }
        repeat(5) { tick ->
            rule.runOnIdle { raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = (tick + 1) * 250L)) }
            rule.runOnIdle {
                assertEquals(initialSession, sessionPasses)
                assertEquals(initialNavigation, navPasses)
            }
        }
        rule.runOnIdle { needsClock.value = true }
        rule.runOnIdle {
            assertEquals(1250L, session?.status?.positionMs)
            assertEquals(initialNavigation, navPasses)
            initialSession = sessionPasses
            raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = 1600L))
        }
        rule.runOnIdle {
            assertEquals(1600L, session?.status?.positionMs)
            assertTrue(sessionPasses > initialSession)
            assertEquals(initialNavigation, navPasses)
            needsClock.value = false
        }
        rule.runOnIdle {
            raw.value = raw.value.copy(status = raw.value.status.copy(durationMs = 80_000L, ended = true))
        }
        rule.runOnIdle {
            assertEquals(80_000L, navigation?.durationMs)
            assertTrue(navPasses > initialNavigation)
            assertEquals(true, session?.status?.ended)
            assertEquals(0L, session?.status?.positionMs)
            raw.value = raw.value.copy(metadata = metadata.copy(route = "plex/other"), generation = 8L)
        }
        rule.runOnIdle {
            assertEquals(PlaybackNavigationSnapshot(8L, 0L), navigation)
            assertEquals("plex/other", session?.metadata?.route)
        }
    }

    @Test fun outgoingTransportDoesNotInvalidateSegmentPolicyUntilItsRouteReturns() {
        val metadata = PlaybackMetadata(route = "plex/item", title = "Item", source = "plex", mediaId = "item")
        val raw = mutableStateOf(BackgroundPlaybackSession.Snapshot(metadata = metadata.copy(route = "plex/other"),
            status = PlaybackStatus(playing = true, durationMs = 60_000L), generation = 7L))
        var passes = 0
        var latest: SegmentSkipSnapshot? = null
        rule.setContent {
            val value = rememberSegmentSkipSnapshot(raw, "plex/item").value
            SideEffect { passes++; latest = value }
        }
        var initial = 0
        rule.runOnIdle {
            assertSame(SegmentSkipSnapshot.INACTIVE, latest)
            initial = passes
            raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = 250L))
        }
        rule.runOnIdle {
            assertEquals(initial, passes)
            raw.value = raw.value.copy(metadata = metadata, generation = 8L)
        }
        rule.runOnIdle {
            assertEquals(SegmentSkipSnapshot(true, 250L, 60_000L, true), latest)
            assertTrue(passes > initial)
            initial = passes
            raw.value = raw.value.copy(metadata = metadata.copy(title = "Updated title"))
        }
        rule.runOnIdle {
            assertEquals(initial, passes)
            raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = 500L))
        }
        rule.runOnIdle {
            assertEquals(SegmentSkipSnapshot(true, 500L, 60_000L, true), latest)
            assertTrue(passes > initial)
        }
    }

    @Test fun handheldChapterHighlightTracksBoundariesWithoutChangingInitialFocus() {
        val raw = mutableStateOf(BackgroundPlaybackSession.Snapshot(
            status = PlaybackStatus(positionMs = 0L, durationMs = 60_000L),
        ))
        val offset = mutableStateOf(500L)
        val chapters = mutableStateOf(listOf(
            VideoChapter(0L, "A"), VideoChapter(1_000L, "B"), VideoChapter(3_000L, "C"),
        ))
        var passes = 0
        var selected = -1
        var initialFocus = -1
        rule.setContent {
            val current = rememberPlayingChapterIndex(raw, chapters.value, offset.value).value
            val initial = remember { current }
            SideEffect { passes++; selected = current; initialFocus = initial }
        }
        var initialPasses = 0
        rule.runOnIdle {
            assertEquals(0, selected)
            assertEquals(0, initialFocus)
            initialPasses = passes
        }
        for (position in listOf(100L, 250L, 499L)) {
            rule.runOnIdle { raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = position)) }
            rule.runOnIdle { assertEquals(initialPasses, passes); assertEquals(0, selected) }
        }
        rule.runOnIdle { raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = 500L)) }
        rule.runOnIdle {
            assertEquals(1, selected)
            assertEquals(0, initialFocus)
            assertTrue(passes > initialPasses)
            initialPasses = passes
            raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = 2_499L))
        }
        rule.runOnIdle {
            assertEquals(1, selected)
            assertEquals(initialPasses, passes)
            raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = 2_500L))
        }
        rule.runOnIdle {
            assertEquals(2, selected)
            assertEquals(0, initialFocus)
            raw.value = raw.value.copy(status = raw.value.status.copy(positionMs = 0L))
        }
        rule.runOnIdle { assertEquals(0, selected); offset.value = 3_000L }
        rule.runOnIdle {
            assertEquals(2, selected)
            chapters.value = chapters.value.take(2)
        }
        rule.runOnIdle { assertEquals(1, selected); assertEquals(0, initialFocus) }
    }

    @Test fun stableItemActionsReadLatestCallbacksWithoutRetargetingOldGeneration() {
        val generation = mutableStateOf(1L)
        val candidate = mutableStateOf("next-a")
        val tick = mutableStateOf(0)
        val enabled = mutableStateOf(true)
        val actions = mutableListOf<String>()
        var published: PlaybackItemControls? = null
        rule.setContent {
            val value = tick.value
            val owner = generation.value
            val nextId = candidate.value
            val controls = rememberPlaybackItemControls("route", owner, "acquire", nextId,
                restart = { actions += "restart:$owner:$value" },
                next = if (enabled.value) ({ actions += "next:$owner:$nextId:$value" }) else null,
                previous = null,
                hasPreviousItem = false,
            )
            SideEffect { published = controls }
        }
        lateinit var old: PlaybackItemControls
        rule.runOnIdle { old = requireNotNull(published); tick.value = 1 }
        rule.runOnIdle {
            assertSame(old, published)
            old.next!!.invoke()
            assertEquals(listOf("next:1:next-a:1"), actions)
            generation.value = 2L
        }
        rule.runOnIdle {
            assertNotSame(old, published)
            old.restart!!.invoke()
            published!!.restart!!.invoke()
            assertEquals(listOf("restart:1:1", "restart:2:1"), actions.takeLast(2))
            candidate.value = "next-b"
        }
        rule.runOnIdle {
            val next = requireNotNull(published)
            next.next!!.invoke()
            assertEquals("next:2:next-b:1", actions.last())
            enabled.value = false
        }
        rule.runOnIdle { assertNull(published!!.next) }
    }

    @Composable
    private fun SessionProbe(raw: State<BackgroundPlaybackSession.Snapshot>, needsClock: State<Boolean>, publish: (BackgroundPlaybackSession.Snapshot) -> Unit) {
        val value = rememberPlaybackSessionClock(raw, needsClock.value).value
        SideEffect { publish(value) }
    }

    @Composable
    private fun NavigationProbe(raw: State<BackgroundPlaybackSession.Snapshot>, publish: (PlaybackNavigationSnapshot) -> Unit) {
        val value = rememberPlaybackNavigationSnapshot(raw, "plex/item").value
        SideEffect { publish(value) }
    }
}

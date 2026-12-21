package com.ambient.tv.ui.player

import com.ambient.tv.ui.player.MiniPlayerEnd.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerEndTest {
    private val next = NextUpCandidate(mediaId = "2", title = "Next", source = "plex")
    private fun snapshot(
        ended: Boolean = true,
        error: String? = null,
        nextUp: NextUpCandidate? = next,
        config: NextUpConfig = NextUpConfig(enabled = true, autoplay = true),
        hasVideo: Boolean = true,
        live: Boolean = false,
        replacing: Boolean = false,
        playing: Boolean = false,
        generation: Long = 7,
    ) = BackgroundPlaybackSession.Snapshot(
        metadata = PlaybackMetadata(route = "player/1", title = "One", source = "plex", mediaId = "1",
            hasVideo = hasVideo, isLive = live, nextUp = nextUp, nextUpConfig = config),
        status = PlaybackStatus(positionMs = 1_000, durationMs = 1_000, playing = playing, ended = ended, error = error),
        generation = generation,
        replacingSource = replacing,
    )

    private fun action(snapshot: BackgroundPlaybackSession.Snapshot, sleep: Boolean = false, confirm: Boolean = false) =
        MiniPlayerEnd.action(snapshot, sleep) { confirm }

    @Test fun `a finished video with autoplay and a next title advances`() {
        assertEquals(Action.ADVANCE, action(snapshot()))
    }

    @Test fun `a finished video without autoplay, next title, or with a pending question stops`() {
        assertEquals(Action.STOP, action(snapshot(nextUp = null)))
        assertEquals(Action.STOP, action(snapshot(config = NextUpConfig(enabled = true, autoplay = false))))
        assertEquals(Action.STOP, action(snapshot(config = NextUpConfig(enabled = false, autoplay = true))))
        // Sleep timer "end of item" and "Are you still watching?" never start the next title.
        assertEquals(Action.STOP, action(snapshot(), sleep = true))
        assertEquals(Action.STOP, action(snapshot(), confirm = true))
    }

    @Test fun `playing, failed, live, audio-only and hand-off states are left alone`() {
        assertEquals(Action.NONE, action(snapshot(ended = false, playing = true)))
        assertEquals(Action.NONE, action(snapshot(error = "decoder")))
        assertEquals(Action.NONE, action(snapshot(live = true)))
        assertEquals(Action.NONE, action(snapshot(hasVideo = false)))
        assertEquals(Action.NONE, action(snapshot(replacing = true)))
        assertEquals(Action.NONE, action(BackgroundPlaybackSession.Snapshot()))
    }

    @Test fun `the page minimizes again only once the next title plays`() {
        assertFalse(MiniPlayerEnd.nextStarted(snapshot(ended = false, playing = true, generation = 7), advancedFrom = 7))
        assertFalse(MiniPlayerEnd.nextStarted(snapshot(ended = false, playing = false, generation = 8), advancedFrom = 7))
        assertFalse(MiniPlayerEnd.nextStarted(snapshot(ended = false, playing = true, generation = 8, replacing = true), advancedFrom = 7))
        assertTrue(MiniPlayerEnd.nextStarted(snapshot(ended = false, playing = true, generation = 8), advancedFrom = 7))
    }
}

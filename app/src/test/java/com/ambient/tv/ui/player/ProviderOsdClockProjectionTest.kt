package com.ambient.tv.ui.player

import com.ambient.tv.ui.telegram.monogramSeekTarget
import com.ambient.tv.ui.telegram.monogramSessionPosition
import com.ambient.tv.ui.telegram.projectMonogramChrome
import com.ambient.tv.ui.youtube.YouTubeLiveDvrWindow
import com.ambient.tv.ui.youtube.youtubeOsdDisplayPosition
import com.ambient.tv.ui.youtube.youtubeOsdSeekButtons
import org.junit.Assert.*
import org.junit.Test

class ProviderOsdClockProjectionTest {
    @Test fun smartTubeVodAndSlidingDvrButtonsPreserveOriginalPredicates() {
        val windows = listOf(null, YouTubeLiveDvrWindow(115_000L, 120_000L),
            YouTubeLiveDvrWindow(175_000L, 180_000L, 60_000L))
        for (isLive in listOf(false, true)) for (window in windows) {
            for (canSeek in listOf(false, true)) for (duration in listOf(0L, 60_000L, 120_000L)) {
                for (position in listOf(-1L, 0L, 1L, 59_999L, 60_000L, 60_001L,
                    110_000L, 115_000L, 120_000L, 169_999L, 170_000L, 175_000L, 180_000L, 200_000L)) {
                    val displayed = if (isLive) window?.displayPositionMs(position) ?: 0L else position
                    val seekable = !isLive || window != null
                    val buttons = youtubeOsdSeekButtons(position, isLive, window, duration, canSeek)
                    assertEquals(displayed, youtubeOsdDisplayPosition(position, isLive, window))
                    assertEquals(seekable && canSeek && displayed > 0L, buttons.back)
                    assertEquals(seekable && canSeek && duration > 0L && displayed < duration, buttons.forward)
                    assertEquals(window?.canJumpToLive(position) == true, buttons.goLive)
                }
            }
        }
    }

    @Test fun monogramUsesLatestOwnedTransportAndRejectsAnOutgoingItemOrOtherProvider() {
        val metadata = PlaybackMetadata(route = "telegram_player/1/2", title = "Post",
            source = "telegram", mediaId = "1:2")
        val initial = BackgroundPlaybackSession.Snapshot(metadata = metadata,
            backend = "media3", generation = 1L, wantsToPlay = true,
            status = PlaybackStatus(positionMs = 20_000L, durationMs = 60_000L, playing = true))
        val next = initial.copy(status = initial.status.copy(positionMs = 30_000L))
        assertEquals(20_000L, monogramSessionPosition(initial, "1:2"))
        assertEquals(30_000L, monogramSessionPosition(next, "1:2"))
        assertEquals(40_000L, monogramSeekTarget(next, "1:2", 0L, 10_000L))
        assertEquals(0L, monogramSeekTarget(next, "1:2", 0L, -60_000L))
        assertEquals(60_000L, monogramSeekTarget(next, "1:2", 0L, 60_000L))
        assertEquals(35_000L, monogramSeekTarget(next.copy(status = next.status.copy(durationMs = 0L)),
            "1:2", 35_000L, 10_000L))
        assertNull(monogramSeekTarget(next.copy(status = next.status.copy(durationMs = 0L)), "1:2", 0L, 1L))
        for (other in listOf(next.copy(metadata = metadata.copy(mediaId = "2:3")),
            next.copy(metadata = metadata.copy(source = "plex")), next.copy(metadata = null))) {
            assertEquals(0L, monogramSessionPosition(other, "1:2"))
            assertNull(monogramSeekTarget(other, "1:2", 60_000L, 10_000L))
        }
        assertEquals(projectMonogramChrome(initial), projectMonogramChrome(next))
        assertEquals(next.copy(status = next.status.copy(positionMs = 0L)), projectMonogramChrome(next))
        assertNotEquals(projectMonogramChrome(next), projectMonogramChrome(next.copy(replacingSource = true)))
        assertNotEquals(projectMonogramChrome(next), projectMonogramChrome(next.copy(status = next.status.copy(ended = true))))
    }

    @Test fun publicationClockWakesAtTheNextRelativeOrWallMinuteBoundary() {
        assertEquals(60_000L, playerPublicationRefreshDelayMs(0L, 60_000L))
        assertEquals(1L, playerPublicationRefreshDelayMs(0L, 59_999L))
        assertEquals(10_000L, playerPublicationRefreshDelayMs(10_000L, 60_000L))
        assertEquals(1L, playerPublicationRefreshDelayMs(10_000L, 69_999L))
        assertEquals(10_000L, playerPublicationRefreshDelayMs(70_000L, 60_000L))
        for (epoch in listOf(-123_456L, 0L, 10_000L, 1_700_000_123_456L)) {
            for (now in listOf(-1L, 0L, 10_001L, 1_700_000_000_001L)) {
                val delay = playerPublicationRefreshDelayMs(epoch, now)
                assertTrue(delay in 1L..60_000L)
                val target = now + delay
                assertTrue(Math.floorMod(target, 60_000L) == 0L ||
                    Math.floorMod(target - epoch, 60_000L) == 0L)
            }
        }
    }
}

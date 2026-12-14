package com.ambient.tv.ui.tvheadend

import com.ambient.tv.ui.player.backend.MpvPlaybackSnapshot
import com.ambient.tv.ui.player.backend.VlcPlaybackSnapshot
import org.junit.Assert.*
import org.junit.Test

class TvhPlaybackChromeProjectionTest {
    @Test fun hiddenChromeIgnoresPositionButPreservesAllOtherFields() {
        val mpv = MpvPlaybackSnapshot(isPlaying = true, wantsToPlay = true, positionMs = 100L,
            durationMs = 60_000L, audioCodec = "aac", videoSize = "1920x1080",
            containerFps = 25.0, frameDropCount = 7L)
        val vlc = VlcPlaybackSnapshot(isPlaying = true, wantsToPlay = true, positionMs = 100L,
            durationMs = 60_000L, hasVideo = true, hasAudio = true, videoOutput = "vulkan")
        val m = projectTvhMpvChrome(mpv, false)
        val v = projectTvhVlcChrome(vlc, false)
        assertEquals(mpv.copy(positionMs = 0L), m)
        assertEquals(vlc.copy(positionMs = 0L), v)
        for (i in 0..1000) {
            assertEquals(m, projectTvhMpvChrome(mpv.copy(positionMs = i * 250L), false))
            assertEquals(v, projectTvhVlcChrome(vlc.copy(positionMs = i * 250L), false))
        }
        assertNotEquals(m, projectTvhMpvChrome(mpv.copy(isPlaying = false), false))
        assertNotEquals(m, projectTvhMpvChrome(mpv.copy(frameDropCount = 8L), false))
        assertNotEquals(v, projectTvhVlcChrome(vlc.copy(hasAudio = false), false))
        assertNotEquals(v, projectTvhVlcChrome(vlc.copy(durationMs = 61_000L), false))
        assertSame(mpv, projectTvhMpvChrome(mpv, true))
        assertSame(vlc, projectTvhVlcChrome(vlc, true))
        assertSame(m, projectTvhMpvChrome(m, false))
        assertSame(v, projectTvhVlcChrome(v, false))
    }

    @Test fun recordingSeekAvailabilityMatchesOriginalPredicatesIncludingUnknownDuration() {
        for (duration in listOf(Long.MIN_VALUE, -1L, 0L, 1L, 60_000L, Long.MAX_VALUE)) {
            for (position in listOf(Long.MIN_VALUE, -1L, 0L, 1L, 30_000L, 60_000L, Long.MAX_VALUE)) {
                val state = recordingSeekAvailability(position, duration)
                assertEquals(duration > 0L && position > 0L, state.back)
                assertEquals(duration > 0L && position < duration, state.forward)
            }
        }
        assertSame(RecordingSeekAvailability.BOTH, recordingSeekAvailability(1L, 60_000L))
        assertSame(RecordingSeekAvailability.BOTH, recordingSeekAvailability(59_999L, 60_000L))
    }
}

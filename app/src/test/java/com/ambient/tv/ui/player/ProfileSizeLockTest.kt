package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileSizeLockTest {
    private fun metadata(route: String, width: Int?) =
        PlaybackMetadata(route = route, title = "t", source = "youtube", mediaId = "id", sourceWidth = width, sourceHeight = width?.let { it * 9 / 16 })

    @Test fun panelReadsThePlayersStartSizeNotTheAdaptiveOne() {
        // MPV started at 1920 and kept that width profile; YouTube later reports 1280.
        BackgroundPlaybackSession.lockProfileSize("youtube/a", 1920 to 1080)
        assertEquals(1920, BackgroundPlaybackSession.profileMetadata(metadata("youtube/a", 1280)).sourceWidth)
        // Another playback is not affected.
        assertEquals(1280, BackgroundPlaybackSession.profileMetadata(metadata("youtube/b", 1280)).sourceWidth)
    }
}

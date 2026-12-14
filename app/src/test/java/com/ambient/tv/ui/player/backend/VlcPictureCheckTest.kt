package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Test

class VlcPictureCheckTest {
    private fun c(displayed: Int?, decoded: Int?, audio: Int? = 100, played: Int? = 100) =
        VlcPictureCounters(displayed, decoded, audio, played)

    @Test fun advancingDisplayedPicturesIsVideo() =
        assertEquals(false, vlcPictureMissing(true, c(48, 48), c(24, 24)))

    @Test fun displayedStuckAtZeroButDecodedAdvancingIsVideo() =
        // Philips TA1 (MediaTek, MediaCodec direct rendering): displayedPictures never moves.
        assertEquals(false, vlcPictureMissing(true, c(0, 240), c(0, 216)))

    @Test fun firstSampleWithDecodedPicturesIsVideo() =
        assertEquals(false, vlcPictureMissing(true, c(0, 24), null))

    @Test fun nothingDecodedWhileAudioPlaysIsMissing() =
        assertEquals(true, vlcPictureMissing(true, c(0, 0), c(0, 0)))

    @Test fun frozenCountersAreMissing() =
        assertEquals(true, vlcPictureMissing(true, c(300, 300), c(300, 300)))

    @Test fun statisticsUnavailableCannotBeJudged() =
        assertEquals(null, vlcPictureMissing(true, c(0, 0, 0, 0), c(0, 0, 0, 0)))

    @Test fun noCountersCannotBeJudged() =
        assertEquals(null, vlcPictureMissing(true, null, null))

    @Test fun noVideoTrackIsMissing() =
        assertEquals(true, vlcPictureMissing(false, c(10, 10), c(5, 5)))
}

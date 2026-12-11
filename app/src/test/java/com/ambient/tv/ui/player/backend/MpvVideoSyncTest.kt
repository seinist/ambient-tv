package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvVideoSyncTest {
    @Test fun mpvSmoothingStandsInOnlyWhileSvpIsWantedButNotInterpolating() {
        assertTrue(mpvSvpBlendWanted(blend = true, svpWanted = true, svpInterpolating = false, gpuOutput = true, encodedAudio = false, liveStream = false))
        assertFalse(mpvSvpBlendWanted(blend = false, svpWanted = true, svpInterpolating = false, gpuOutput = true, encodedAudio = false, liveStream = false))
        assertFalse("SVP not needed for this source", mpvSvpBlendWanted(true, false, false, true, false, false))
        assertFalse("SVP interpolates", mpvSvpBlendWanted(true, true, true, true, false, false))
        assertFalse("direct surface", mpvSvpBlendWanted(true, true, false, false, false, false))
        assertFalse("bitstream cannot be re-timed", mpvSvpBlendWanted(true, true, false, true, true, false))
        assertFalse("live stream", mpvSvpBlendWanted(true, true, false, true, false, true))
        assertFalse("lower SVP target: the TV smooths the rest", mpvSvpBlendWanted(true, true, false, true, false, false, svpFullRate = false))
        // The smoothing needs display-resample timing even without "sync to display" and with SVP in the chain.
        assertEquals("display-resample", mpvVideoSync(syncToDisplay = false, gpuOutput = true, encodedAudio = false, svpActive = true, blend = true))
        assertEquals("audio", mpvVideoSync(syncToDisplay = false, gpuOutput = true, encodedAudio = true, svpActive = false, blend = true))
        assertEquals("audio", mpvVideoSync(syncToDisplay = true, gpuOutput = true, encodedAudio = false, svpActive = false, liveStream = true, blend = true))
    }

    @Test fun displayResampleOnlyOnGpuWithPcmAndWithoutSvp() {
        assertEquals("display-resample", mpvVideoSync(syncToDisplay = true, gpuOutput = true, encodedAudio = false, svpActive = false))
        assertEquals("audio", mpvVideoSync(syncToDisplay = false, gpuOutput = true, encodedAudio = false, svpActive = false))
        assertEquals("direct surface has no mpv vsync timing", "audio",
            mpvVideoSync(syncToDisplay = true, gpuOutput = false, encodedAudio = false, svpActive = false))
        assertEquals("bitstream cannot be resampled", "audio",
            mpvVideoSync(syncToDisplay = true, gpuOutput = true, encodedAudio = true, svpActive = false))
        assertEquals("SVP re-times frames itself", "audio",
            mpvVideoSync(syncToDisplay = true, gpuOutput = true, encodedAudio = false, svpActive = true))
    }

    @Test fun liveStreamsNeverResampleTheirClockToTheDisplay() {
        assertEquals("audio", mpvVideoSync(
            syncToDisplay = true, gpuOutput = true, encodedAudio = false,
            svpActive = false, liveStream = true,
        ))
        assertEquals("audio", mpvVideoSync(
            syncToDisplay = true, gpuOutput = false, encodedAudio = false,
            svpActive = false, liveStream = true,
        ))
        assertEquals("display-resample", mpvVideoSync(
            syncToDisplay = true, gpuOutput = true, encodedAudio = false,
            svpActive = false, liveStream = false,
        ))
    }
}

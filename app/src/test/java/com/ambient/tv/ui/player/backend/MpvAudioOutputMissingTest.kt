package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvAudioOutputMissingTest {
    private fun missing(
        ao: String? = null,
        track: String? = "1",
        pts: String? = null,
        paused: Boolean = false,
        cache: Boolean = false,
        idle: Boolean = true,
    ) = mpvAudioOutputMissing(ao, { track }, { pts }, { paused }, { cache }, { idle })

    @Test fun theTa1HangCounts() {
        // Philips TA1, E-AC-3 over HDMI-ARC: track 1 active, data read, no AO, no audio played.
        assertTrue(missing())
    }

    @Test fun anOpenOutputNeverCounts() {
        assertFalse(missing(ao = "audiotrack"))
        assertFalse(missing(ao = "null"))
    }

    @Test fun waitingForDataOrThePlayerDoesNotCount() {
        assertFalse(missing(idle = false))
        assertFalse(missing(cache = true))
        assertFalse(missing(paused = true))
    }

    @Test fun noActiveTrackOrAnEndedTrackDoesNotCount() {
        assertFalse(missing(track = null))
        assertFalse(missing(track = ""))
        // An audio track that already played keeps its last audio-pts.
        assertFalse(missing(pts = "12.5"))
    }

    @Test fun theNormalCaseReadsOnlyTheOutput() {
        var reads = 0
        val result = mpvAudioOutputMissing("audiotrack", { reads++; "1" }, { reads++; null },
            { reads++; false }, { reads++; false }, { reads++; true })
        assertFalse(result)
        assertEquals(0, reads)
    }

    @Test fun iecLayoutFollowsThePassthroughPatch() {
        assertEquals(192_000, mpvIec61937Layout("eac3").first)
        assertEquals(192_000, mpvIec61937Layout("truehd").first)
        assertEquals(48_000, mpvIec61937Layout("ac3").first)
        assertEquals(48_000, mpvIec61937Layout(null).first)
        assertTrue(mpvIec61937Layout("truehd").second != mpvIec61937Layout("eac3").second)
    }

    @Test fun onlyMpvsOwnBitstreamsNameAnEncodedOutput() {
        assertEquals("ac3", mpvEncodedOutputCodec(com.ambient.tv.ui.player.AudioOutputMode.LOCAL_AC3))
        assertEquals("dts", mpvEncodedOutputCodec(com.ambient.tv.ui.player.AudioOutputMode.DTS_CORE))
        assertEquals(null, mpvEncodedOutputCodec(com.ambient.tv.ui.player.AudioOutputMode.PASSTHROUGH))
        assertEquals(null, mpvEncodedOutputCodec(com.ambient.tv.ui.player.AudioOutputMode.PCM))
    }
}

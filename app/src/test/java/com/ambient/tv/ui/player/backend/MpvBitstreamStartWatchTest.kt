package com.ambient.tv.ui.player.backend

import com.ambient.tv.ui.player.backend.MpvBitstreamStartWatch.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvBitstreamStartWatchTest {
    @Test fun unarmedWatchNeverActs() {
        val watch = MpvBitstreamStartWatch(timeoutMs = 1_000, probeEveryMs = 200)
        assertEquals(Action.NONE, watch.observe(50_000, blocked = false))
        assertNull(watch.disarm())
    }

    @Test fun probesWhileWaitingAndExpiresOnceAfterTheTimeout() {
        val watch = MpvBitstreamStartWatch(timeoutMs = 1_000, probeEveryMs = 400)
        watch.arm(0)
        assertEquals(Action.NONE, watch.observe(300, blocked = false))
        assertEquals(Action.PROBE, watch.observe(450, blocked = false))
        assertEquals(Action.NONE, watch.observe(700, blocked = false))
        assertEquals(Action.PROBE, watch.observe(900, blocked = false))
        assertEquals(Action.EXPIRED, watch.observe(1_000, blocked = false))
        assertFalse(watch.armed)
        assertEquals(Action.NONE, watch.observe(5_000, blocked = false))
    }

    @Test fun pausedBufferingOrSeekingTimeDoesNotCount() {
        val watch = MpvBitstreamStartWatch(timeoutMs = 1_000, probeEveryMs = 10_000)
        watch.arm(0)
        assertEquals(Action.NONE, watch.observe(600, blocked = false))
        // A minute of cache wait or user pause is not a stalled output.
        assertEquals(Action.NONE, watch.observe(60_600, blocked = true))
        assertEquals(600L, watch.waitedMs)
        assertEquals(Action.NONE, watch.observe(60_900, blocked = false))
        assertEquals(Action.EXPIRED, watch.observe(61_000, blocked = false))
    }

    @Test fun playbackStartDisarmsAndReportsTheWait() {
        val watch = MpvBitstreamStartWatch(timeoutMs = 1_000, probeEveryMs = 10_000)
        watch.arm(100)
        watch.observe(700, blocked = false)
        assertEquals(600L, watch.disarm())
        assertFalse(watch.armed)
        assertEquals(Action.NONE, watch.observe(5_000, blocked = false))
    }

    @Test fun rearmingStartsAFreshWait() {
        val watch = MpvBitstreamStartWatch(timeoutMs = 1_000, probeEveryMs = 10_000)
        watch.arm(0)
        watch.observe(900, blocked = false)
        watch.arm(10_000)
        assertTrue(watch.armed)
        assertEquals(Action.NONE, watch.observe(10_900, blocked = false))
        assertEquals(Action.EXPIRED, watch.observe(11_000, blocked = false))
    }

    @Test fun aClearOutputStallExpiresBeforeTheFullTimeout() {
        val watch = MpvBitstreamStartWatch(timeoutMs = 10_000, probeEveryMs = 60_000, outputStallMs = 5_000)
        watch.arm(0)
        // Philips TA1, E-AC-3 over HDMI-ARC: all data read, no audio output ever opens.
        assertEquals(Action.NONE, watch.observe(2_000, blocked = false, outputStalled = true))
        assertEquals(Action.NONE, watch.observe(4_000, blocked = false, outputStalled = true))
        assertEquals(Action.EXPIRED, watch.observe(5_000, blocked = false, outputStalled = true))
        assertEquals(5_000L, watch.waitedMs)
    }

    @Test fun stallEvidenceMustBeContinuousAndUnblocked() {
        val watch = MpvBitstreamStartWatch(timeoutMs = 10_000, probeEveryMs = 60_000, outputStallMs = 5_000)
        watch.arm(0)
        assertEquals(Action.NONE, watch.observe(4_000, blocked = false, outputStalled = true))
        // Data arrives again (demuxer reading): the short path starts over.
        assertEquals(Action.NONE, watch.observe(4_500, blocked = false, outputStalled = false))
        assertEquals(0L, watch.stalledMs)
        assertEquals(Action.NONE, watch.observe(8_000, blocked = false, outputStalled = true))
        // A display switch blocks the watch and also restarts the stall evidence.
        assertEquals(Action.NONE, watch.observe(20_000, blocked = true, outputStalled = true))
        assertEquals(0L, watch.stalledMs)
        assertEquals(Action.NONE, watch.observe(21_000, blocked = false, outputStalled = true))
        // The full timeout still applies to all counted time.
        assertEquals(Action.EXPIRED, watch.observe(22_500, blocked = false, outputStalled = false))
    }

    @Test fun probeLineNamesEveryPropertyAndMarksMissingValues() {
        val line = mpvStartProbeLine("stalled", 10_000) { name ->
            when (name) {
                "audio-spdif" -> "ac3,eac3"
                "audio-codec" -> "spdif (E-AC3)"
                else -> null
            }
        }
        assertTrue(line.startsWith("MPV bitstream start stalled waited_ms=10000 "))
        assertTrue(line.contains(" audio-spdif=ac3,eac3 "))
        assertTrue(line.contains(" audio-codec=spdif_(E-AC3) "))
        assertTrue(line.contains(" current-ao=? "))
        MPV_START_PROBE_PROPERTIES.forEach { assertTrue(it, line.contains(" $it=")) }
    }
}

class MpvBitstreamStartWatchSuspectTest {
    @Test fun aSuspectStartIsGivenUpSoonerButOnlyForThatStart() {
        val watch = MpvBitstreamStartWatch(timeoutMs = 10_000, probeEveryMs = 60_000, outputStallMs = 2_000)
        watch.arm(0, suspect = true)
        org.junit.Assert.assertEquals(MpvBitstreamStartWatch.Action.NONE, watch.observe(1_000, blocked = false, outputStalled = true))
        org.junit.Assert.assertEquals(MpvBitstreamStartWatch.Action.EXPIRED, watch.observe(1_500, blocked = false, outputStalled = true))
        watch.arm(0, suspect = true)
        org.junit.Assert.assertEquals(MpvBitstreamStartWatch.Action.EXPIRED, watch.observe(4_000, blocked = false))
        // The next ordinary start keeps the normal limits.
        watch.arm(0)
        org.junit.Assert.assertEquals(MpvBitstreamStartWatch.Action.NONE, watch.observe(1_500, blocked = false, outputStalled = true))
        org.junit.Assert.assertEquals(MpvBitstreamStartWatch.Action.EXPIRED, watch.observe(2_000, blocked = false, outputStalled = true))
    }

    @Test fun bufferedNetworkStreamsCountAsStalledWithoutAnOutput() {
        org.junit.Assert.assertTrue(mpvAudioOutputStalled(false, cacheIdle = false, bufferedSeconds = 2.5, currentAo = null))
        org.junit.Assert.assertTrue(mpvAudioOutputStalled(false, cacheIdle = true, bufferedSeconds = null, currentAo = ""))
        org.junit.Assert.assertFalse(mpvAudioOutputStalled(false, cacheIdle = false, bufferedSeconds = 1.0, currentAo = null))
        org.junit.Assert.assertFalse(mpvAudioOutputStalled(true, cacheIdle = true, bufferedSeconds = 5.0, currentAo = null))
        org.junit.Assert.assertFalse(mpvAudioOutputStalled(false, cacheIdle = true, bufferedSeconds = 5.0, currentAo = "audiotrack"))
    }
}

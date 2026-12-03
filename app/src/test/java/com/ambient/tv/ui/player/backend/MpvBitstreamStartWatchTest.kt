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

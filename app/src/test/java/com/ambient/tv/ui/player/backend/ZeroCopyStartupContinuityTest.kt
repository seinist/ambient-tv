package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class ZeroCopyStartupContinuityTest {
    private val s = 1_000_000_000L

    @Test fun leavingBufferingDoesNotCreditPreviousInterval() {
        val watch = ZeroCopyFrameWatch()
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(0, true, 0))
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(4 * s, false, 4000))
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(6 * s, false, 6000))
        assertEquals(ZeroCopyNoFrames.Fail(true), watch.poll(7 * s, false, 7000))
    }

    @Test fun transientEventBreaksEvidenceButNotSafetyDeadline() {
        val watch = ZeroCopyFrameWatch()
        watch.poll(0, false, 0)
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(2 * s, false, 2000))
        watch.breakEvidence()
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(4 * s, false, 4000))
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(6 * s, false, 6000))
        watch.breakEvidence()
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(9 * s, false, 9000))
        assertEquals(ZeroCopyNoFrames.Fail(false), watch.poll(10 * s, true, 9000))
    }

    @Test fun missingAndRegressingClocksRestartEvidence() {
        val watch = ZeroCopyFrameWatch()
        watch.poll(0, false, 1000)
        watch.poll(2 * s, false, 3000)
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(3 * s, false, -1))
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(4 * s, false, 6000))
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(5 * s, false, 0))
        assertEquals(ZeroCopyNoFrames.Wait, watch.poll(7 * s, false, 2000))
        assertEquals(ZeroCopyNoFrames.Fail(true), watch.poll(8 * s, false, 3000))
    }

    @Test fun allTransientPatternsRequireThreeContinuousSeconds() {
        for (mask in 0 until 256) {
            val watch = ZeroCopyFrameWatch()
            var run = 0
            watch.poll(0, false, 0)
            for (i in 1..8) {
                val interrupted = mask and (1 shl (i - 1)) != 0
                if (interrupted) { watch.breakEvidence(); run = 0 } else run++
                val verdict = watch.poll(i * s, false, i * 1000L)
                if (run >= 3) { assertEquals(ZeroCopyNoFrames.Fail(true), verdict); break }
                assertEquals(ZeroCopyNoFrames.Wait, verdict)
            }
        }
    }
}

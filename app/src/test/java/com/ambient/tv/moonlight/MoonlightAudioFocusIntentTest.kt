package com.ambient.tv.moonlight

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

class MoonlightAudioFocusIntentTest {
    @Test fun startupAndRecoveryRespectFocusBeforeSinkExists() {
        val focus = MoonlightAudioFocusIntent()
        assertTrue(focus.muted)
        focus.grant()
        assertFalse(focus.muted)
        focus.suspendAudio()
        assertTrue(focus.muted)
        focus.grant()
        assertFalse(focus.muted)
    }

    @Test fun initialGrantCannotOverrideListenerLossOrRetirement() {
        val earlyLoss = MoonlightAudioFocusIntent()
        earlyLoss.suspendAudio()
        earlyLoss.grantInitial()
        assertTrue(earlyLoss.muted)
        assertTrue(earlyLoss.snapshot().lossEpoch == 1L)

        val normal = MoonlightAudioFocusIntent()
        normal.grantInitial()
        assertFalse(normal.muted)
        normal.retire()
        normal.grantInitial()
        assertTrue(normal.retired)
        assertTrue(normal.muted)
    }

    @Test fun coalescedLossAndGainStillRequireNewPcmEpoch() {
        val focus = MoonlightAudioFocusIntent()
        focus.grantInitial()
        val previous = focus.snapshot()
        focus.suspendAudio()
        focus.suspendAudio() // duplicate loss does not require another flush
        focus.grant()
        val current = focus.snapshot()
        assertFalse(current.muted)
        assertTrue(current.lossEpoch == previous.lossEpoch + 1)
        focus.suspendAudio()
        focus.grant()
        assertTrue(focus.snapshot().lossEpoch == current.lossEpoch + 1)
    }

    @Test fun concurrentInitialGrantCannotEraseLoss() {
        repeat(100) {
            val focus = MoonlightAudioFocusIntent()
            val ready = CountDownLatch(1)
            val initial = Thread {
                ready.await()
                focus.grantInitial()
            }
            initial.start()
            ready.countDown()
            focus.suspendAudio()
            initial.join()
            assertTrue(focus.muted)
            assertTrue(focus.snapshot().lossEpoch == 1L)
        }
    }

    @Test fun retiredSessionCannotBeUnmutedByLateGain() {
        val focus = MoonlightAudioFocusIntent()
        focus.grant()
        focus.retire()
        repeat(1000) {
            focus.grant()
            focus.suspendAudio()
            assertTrue(focus.muted)
            assertTrue(focus.retired)
        }
        val next = MoonlightAudioFocusIntent()
        next.grant()
        assertFalse(next.muted)
        assertTrue(focus.muted)
    }

    @Test fun concurrentFocusGainCannotUndoRetirement() {
        repeat(100) {
            val focus = MoonlightAudioFocusIntent()
            val ready = CountDownLatch(1)
            val gain = Thread {
                ready.await()
                repeat(1000) { focus.grant(); focus.suspendAudio() }
            }
            gain.start()
            ready.countDown()
            focus.retire()
            gain.join()
            focus.grant()
            assertTrue(focus.retired)
            assertTrue(focus.muted)
        }
    }
}

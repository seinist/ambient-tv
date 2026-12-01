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

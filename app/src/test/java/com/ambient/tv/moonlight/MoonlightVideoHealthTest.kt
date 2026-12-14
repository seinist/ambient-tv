package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightVideoHealthTest {
    private fun v(generation: Long = 1, rendered: Long = 0, received: Long = rendered,
                  callbacks: Long = 0, pending: Boolean = false) =
        MoonlightVideoMetrics(decoderGeneration = generation, rendered = rendered, received = received,
            presentationCallbacksInGeneration = callbacks, hdrTransitionPending = pending)

    @Test fun startupStallRecoversOnceAndEventuallyFails() {
        val health = MoonlightVideoHealth()
        var recovery = 0
        for (s in 1L..7L) {
            val result = health.sample(s * 1_000_000_000L, 0L, v(), 0, 5)
            if (result.recover) recovery++
            assertEquals(s == 7L, result.stalled)
        }
        assertEquals(1, recovery)
    }

    @Test fun decoderChangeDoesNotInheritCallbackEvidence() {
        val health = MoonlightVideoHealth()
        health.sample(1_000_000_000L, 0, v(rendered = 60, callbacks = 50), 0, 5)
        val good = health.sample(2_000_000_000L, 0, v(rendered = 120, callbacks = 110), 0, 5)
        assertEquals(60.0, good.callbackFps!!, 0.01)
        val changed = health.sample(3_000_000_000L, 0, v(2, 180), 0, 5)
        assertNull(changed.callbackFps)
        assertNull(changed.outputFps)
        for (s in 4L..12L) {
            val result = health.sample(s * 1_000_000_000L, 0, v(2, s * 60), 0, 5)
            assertFalse(result.stalled)
            assertFalse(result.recover)
            assertNull(result.callbackFps)
        }
    }

    @Test fun replacementDecoderMustProduceFirstOutputEvenWithoutMoreInput() {
        val health = MoonlightVideoHealth()
        health.sample(1_000_000_000L, 0, v(rendered = 60), 0, 5)
        health.sample(2_000_000_000L, 0, v(2, 60), 0, 5)
        for (s in 3L..9L) {
            val result = health.sample(s * 1_000_000_000L, 0, v(2, 60), 0, 5)
            assertEquals(s == 5L, result.recover)
            assertEquals(s == 9L, result.stalled)
        }
    }

    @Test fun establishedCallbackStallTriggersRecovery() {
        val health = MoonlightVideoHealth()
        health.sample(1_000_000_000L, 0, v(rendered = 60, callbacks = 20), 0, 5)
        for (s in 2L..8L) {
            val result = health.sample(s * 1_000_000_000L, 0, v(rendered = s * 60, callbacks = 20), 0, 5)
            assertEquals(s == 4L, result.recover)
            assertEquals(s == 8L, result.stalled)
        }
    }
}

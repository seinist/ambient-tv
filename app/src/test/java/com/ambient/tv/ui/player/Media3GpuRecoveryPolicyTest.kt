package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class Media3GpuRecoveryPolicyTest {
    @Test fun affectedFirmwareOnly() {
        assertFalse(media3GpuEffectsSupported("TPV", 34, "PH1M_WW_9972", false))
        assertTrue(media3GpuEffectsSupported("TPV", 34, "PH1M_WW_9972", true))
        assertTrue(media3GpuEffectsSupported("TPV", 35, "PH1M_WW_9972", false))
        assertTrue(media3GpuEffectsSupported("TPV", 34, "other", false))
        assertTrue(media3GpuEffectsSupported("other", 34, "PH1M_WW_9972", false))
        assertFalse(media3GpuEffectsSupported("NVIDIA", 30))
        assertTrue(media3GpuEffectsSupported("NVIDIA", 31))
    }

    @Test fun onlyStuckPlayingMatchesNotReleaseOrNetworkTimeouts() {
        val stuck = IllegalStateException("Player stuck playing with no progress for 10000 ms")
        assertTrue(media3NoProgressTimeout(IllegalStateException("Playback error", stuck)))
        assertFalse(media3NoProgressTimeout(null))
        assertFalse(media3NoProgressTimeout(IllegalStateException("Player release timed out.")))
        assertFalse(media3NoProgressTimeout(IllegalStateException("Detaching surface timed out.")))
        assertFalse(media3NoProgressTimeout(IllegalStateException("Read timed out")))
    }
}

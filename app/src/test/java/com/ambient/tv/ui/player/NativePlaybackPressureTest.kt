package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class NativePlaybackPressureTest {
    private val mb = 1024L * 1024L

    @Test fun reportedPhilipsNativePressureReclaimsEvenWithFreeArtHeap() {
        val monitor = PlaybackHeapPressure()
        assertTrue(monitor.shouldReclaim(0, 65 * mb, 192 * mb, nativeHeap = 255 * mb, constrainedProcess = true))
        assertFalse(monitor.shouldReclaim(9_999, 65 * mb, 192 * mb, nativeHeap = 255 * mb, constrainedProcess = true))
        assertTrue(monitor.shouldReclaim(10_000, 65 * mb, 192 * mb, nativeHeap = 255 * mb, constrainedProcess = true))
        assertFalse(monitor.shouldReclaim(20_000, 65 * mb, 192 * mb, nativeHeap = 108 * mb, constrainedProcess = true))
    }

    @Test fun nativeAllocationsAloneDoNotEvictOnUnconstrainedDevice() {
        assertFalse(PlaybackHeapPressure().shouldReclaim(0, 65 * mb, 192 * mb, nativeHeap = 255 * mb))
    }
}

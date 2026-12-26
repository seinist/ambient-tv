package com.ambient.tv.ui.player

import androidx.media3.exoplayer.DefaultLoadControl
import org.junit.Assert.*
import org.junit.Test

class Media3BufferTargetTest {
    private val mb = 1024L * 1024L

    private fun target(heap: Long, used: Long = 0, share: Int = 4, audio: Boolean = false) =
        media3TargetBufferBytes(heap * mb, used * mb, share, audio,
            DefaultLoadControl.DEFAULT_VIDEO_BUFFER_SIZE).toLong()

    @Test fun `small heap reserves application memory regardless of buffer preference`() {
        assertEquals(12 * mb, target(96))
        assertEquals(24 * mb, target(192))
        assertEquals(32 * mb, target(256))
        assertEquals(16 * mb, target(192, share = 6))
        assertEquals(32 * mb, target(192, share = 3))
    }

    @Test fun `Philips 192 MiB heap after browsing leaves at least 32 MiB reserve`() {
        // Logcat just before the failed remux refill: 141 MiB already occupied.
        for (share in listOf(3, 4, 6)) {
            assertTrue(target(192, 141, share) <= 19 * mb)
        }
        assertEquals(4 * mb, target(192, 188))
    }

    @Test fun `large heaps retain normal video capacity and audio is bounded`() {
        assertEquals(DefaultLoadControl.DEFAULT_VIDEO_BUFFER_SIZE.toLong(), target(1024))
        assertEquals(8 * mb, target(192, audio = true))
        assertEquals(1 * mb, target(192, 188, audio = true))
        assertEquals(24 * mb, target(0))
    }

    @Test fun `wrapped loader OOM is not a network or codec failure`() {
        assertTrue(isPlaybackHeapExhaustion(IllegalStateException(java.io.IOException(OutOfMemoryError()))))
        assertFalse(isPlaybackHeapExhaustion(java.io.IOException("Source error")))
        assertFalse(isPlaybackHeapExhaustion(null))
    }

    @Test fun `heap pressure works without Android running low callbacks and is throttled`() {
        val monitor = PlaybackHeapPressure()
        assertFalse(monitor.shouldReclaim(0, 141 * mb, 192 * mb))
        assertTrue(monitor.shouldReclaim(1_000, 166 * mb, 192 * mb))
        assertFalse(monitor.shouldReclaim(2_000, 189 * mb, 192 * mb))
        assertTrue(monitor.shouldReclaim(2_000, 189 * mb, 192 * mb, force = true))
        assertFalse(monitor.shouldReclaim(11_999, 189 * mb, 192 * mb))
        assertTrue(monitor.shouldReclaim(12_000, 189 * mb, 192 * mb))
        assertFalse(monitor.shouldReclaim(30_000, 110 * mb, 192 * mb))
    }
}

package com.ambient.tv.ui.player

/**
 * GL-thread gate. Each frame callback stands for one buffer queued on the SurfaceTexture;
 * callbacks are coalesced into one GL task, but every announced buffer is still latched and shown.
 * SurfaceTexture.updateTexImage acquires buffers in queue order (one per call), so a single call
 * after a burst would leave older buffers queued: a permanent frame of extra latency that can
 * grow until the decoder blocks on the full queue. A call without a new buffer is a no-op.
 */
internal class SdrHdrFrameGate {
    private var pending = 0
    private var scheduled = false
    // Only positive timestamps are remembered; zero is an unambiguous empty sentinel.
    private var lastTimestampNs = 0L

    fun available(): Boolean {
        pending = (pending + 1).coerceAtMost(MAX_LATCHES)
        if (scheduled) return false
        scheduled = true
        return true
    }

    /** Number of buffers to latch and present in order; 0 = nothing to draw. */
    fun consume(connected: Boolean): Int {
        scheduled = false
        if (!connected || pending == 0) return 0
        return pending.also { pending = 0 }
    }

    /** Zero/unknown timestamps cannot identify duplicates; a backwards seek remains valid. */
    fun acceptTimestamp(timestampNs: Long): Boolean {
        if (timestampNs <= 0L) return true
        if (lastTimestampNs == timestampNs) return false
        lastTimestampNs = timestampNs
        return true
    }

    fun discontinuity() { lastTimestampNs = 0L }

    private companion object {
        /** Above any BufferQueue depth; a surplus latch repeats the timestamp and is skipped. */
        const val MAX_LATCHES = 8
    }
}

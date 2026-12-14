package com.ambient.tv.moonlight

/**
 * One independently owned render callback timeline per decoder generation.
 * A late callback may update its old epoch, but cannot contaminate the next one.
 * Count and timing stay coherent under a private, constant-work monitor. The
 * callback thread never allocates a snapshot or calls external code under it.
 */
internal class MoonlightPresentationEpoch {
    data class Snapshot(val callbacks: Long = 0L, val sampledAt: Long = 0L, val delayUs: Long = 0L)
    private val lock = Any()
    private var callbacks = 0L
    private var sampledAt = 0L
    private var delayUs = 0L

    fun snapshot(): Snapshot = synchronized(lock) { Snapshot(callbacks, sampledAt, delayUs) }

    fun record(presentationUs: Long, renderNanos: Long) {
        val delay = renderNanos / 1000L - presentationUs
        synchronized(lock) {
            callbacks++
            if (renderNanos > 0L && presentationUs >= 0L && delay in 0L..1_000_000L &&
                (sampledAt == 0L || renderNanos - sampledAt >= 50_000_000L)) {
                delayUs = if (sampledAt == 0L || renderNanos - sampledAt > 1_000_000_000L)
                    delay else (delayUs * 3 + delay) / 4
                sampledAt = renderNanos
            }
        }
    }
}

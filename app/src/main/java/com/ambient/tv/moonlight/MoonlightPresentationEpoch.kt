package com.ambient.tv.moonlight

import java.util.concurrent.atomic.AtomicReference

/**
 * One independently owned render callback timeline per decoder generation.
 * A late callback may update its old epoch, but cannot contaminate the next one.
 * The count and timestamp are published atomically to the metrics sampler.
 */
internal class MoonlightPresentationEpoch {
    data class Snapshot(val callbacks: Long = 0L, val sampledAt: Long = 0L, val delayUs: Long = 0L)
    private val current = AtomicReference(Snapshot())

    fun snapshot(): Snapshot = current.get()

    fun record(presentationUs: Long, renderNanos: Long) {
        while (true) {
            val old = current.get()
            val delay = renderNanos / 1000L - presentationUs
            val update = if (renderNanos > 0L && presentationUs >= 0L &&
                delay in 0L..1_000_000L &&
                (old.sampledAt == 0L || renderNanos - old.sampledAt >= 50_000_000L)) {
                val filtered = if (old.sampledAt == 0L || renderNanos - old.sampledAt > 1_000_000_000L)
                    delay else (old.delayUs * 3 + delay) / 4
                Snapshot(old.callbacks + 1, renderNanos, filtered)
            } else old.copy(callbacks = old.callbacks + 1)
            if (current.compareAndSet(old, update)) return
        }
    }
}

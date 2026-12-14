package com.ambient.tv.ui.player.backend

import kotlin.math.abs

/** Event revisions wake the observer; generations prevent a pending aspect spanning discontinuities. */
internal data class VlcGeometrySignal(
    val revision: Long = 0,
    val generation: Long = 0,
    val closed: Boolean = false,
) {
    fun acceptsSampleFrom(before: VlcGeometrySignal): Boolean =
        !closed && !before.closed && generation == before.generation

    fun next(reset: Boolean, close: Boolean = false) = copy(
        revision = revision + 1,
        generation = generation + if (reset) 1 else 0,
        closed = closed || close,
    )
}

/** Keep track/SAR geometry authoritative, and require three consecutive changed samples. */
internal class VlcAspectDebounce {
    private var pendingAspect: Float? = null
    private var pendingCount = 0
    var pollIntervalMs: Long = FAST_MS
        private set

    fun reset() {
        pendingAspect = null
        pendingCount = 0
        pollIntervalMs = FAST_MS
    }

    /** Returns a new published ratio, or null to retain the last valid display geometry. */
    fun observe(raw: Float?, current: Float?): Float? {
        val candidate = raw?.takeIf { it.isFinite() && it in 0.25f..4f }
        if (candidate == null) {
            // Missing metadata is not evidence that a transitional format was stable.
            reset()
            return null
        }
        if (current == null || !current.isFinite() || current !in 0.25f..4f) {
            reset()
            return candidate
        }
        if (abs(candidate - current) / current <= 0.01f) {
            reset()
            pollIntervalMs = STABLE_MS
            return null
        }
        val pending = pendingAspect
        if (pending != null && abs(candidate - pending) / candidate < 0.01f) {
            pendingCount++
        } else {
            pendingAspect = candidate
            pendingCount = 1
        }
        pollIntervalMs = FAST_MS
        return if (pendingCount >= 3) {
            reset()
            candidate
        } else null
    }

    companion object {
        const val FAST_MS = 250L
        // Some devices provide no format event. Retain a bounded active-surface fallback.
        const val STABLE_MS = 500L
    }
}

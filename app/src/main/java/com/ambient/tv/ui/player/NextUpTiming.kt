package com.ambient.tv.ui.player

import com.ambient.tv.domain.model.PlaybackSegment

internal data class NextUpTiming(
    val remainingMs: Long,
    val credits: PlaybackSegment?,
    val offer: Boolean,
    val progressWindowSeconds: Int,
)

/** Markers control the preview, never the end of playback or the autoplay deadline. */
internal fun nextUpTiming(
    positionMs: Long,
    durationMs: Long,
    segments: List<PlaybackSegment>,
    useCredits: Boolean,
    leadSeconds: Int,
): NextUpTiming = nextUpTimingForCredits(positionMs, durationMs,
    if (useCredits) segments.filter { it.type == "credits" } else emptyList(), leadSeconds)

/** Prepared credits list retains provider ordering, including overlapping markers. */
internal fun nextUpTimingForCredits(
    positionMs: Long,
    durationMs: Long,
    credits: List<PlaybackSegment>,
    leadSeconds: Int,
): NextUpTiming {
    val remaining = (durationMs - positionMs).coerceAtLeast(0)
    val active = credits.firstOrNull { positionMs >= it.startMs && (it.endMs < 0 || positionMs < it.endMs) }
    // A gap after a marked credits section may contain a scene: keep the preview out of it.
    val offer = active != null || (credits.isEmpty() && remaining <= leadSeconds.coerceAtLeast(1) * 1_000L)
    val window = active?.let { ((durationMs - it.startMs).coerceAtLeast(1) + 999) / 1_000 }
        ?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: leadSeconds.coerceAtLeast(1)
    return NextUpTiming(remaining, active, offer, window)
}

/** Millisecond-accurate presentation only; never used to trigger playback. */
internal fun nextUpProgressFraction(remainingMs: Long, leadSeconds: Int): Float =
    (remainingMs.toDouble() / (leadSeconds.coerceAtLeast(1) * 1_000L)).coerceIn(0.0, 1.0).toFloat()

/**
 * The remaining time the countdown bar shows, driven by display frames and corrected by the
 * transport's samples (about twice a second, some players only once a second).
 *
 * The bar used to restart a tween on every sample and snap to the sample whenever the two
 * differed by more than a second. Late or uneven samples, a short buffering pause or a stalled
 * UI frame then moved it forward in a visible step. Here it only ever runs down, at most
 * [MAX_STEP_MS] per frame, and a sample changes its speed (between half and one and a half
 * times real time) instead of its position. Only a gap larger than [SNAP_MS] that no seek
 * explains (a seek restarts the bar) is shown as a jump. Presentation only: Next Up itself
 * still starts from the transport clock.
 */
internal class NextUpCountdownClock(
    initialRemainingMs: Long,
    /** Differences larger than this are shown at once. */
    private val snapMs: Double = SNAP_MS,
    /**
     * How far past its latest sample the transport is assumed to keep running. A sample that
     * stops changing (pause without a pause signal, stall) then holds the bar after this much
     * instead of letting it run on. Unlimited for the Next Up countdown, as before.
     */
    private val maxExtrapolationMs: Double = Double.MAX_VALUE,
) {
    var displayedMs: Double = initialRemainingMs.coerceAtLeast(0L).toDouble()
        private set
    private var sampleMs = initialRemainingMs.coerceAtLeast(0L)
    private var sampleAtNanos = UNSET
    private var lastFrameNanos = UNSET

    /** A new transport sample; it counts from the next frame on. */
    fun sample(remainingMs: Long) {
        val value = remainingMs.coerceAtLeast(0L)
        if (value == sampleMs && sampleAtNanos != UNSET) return
        sampleMs = value
        sampleAtNanos = UNSET
    }

    /** Playback resumed or the bar became visible again: count from the next frame. */
    fun restart() {
        sampleAtNanos = UNSET
        lastFrameNanos = UNSET
    }

    /** While paused: hold the bar, unless the sample is far away or the end (then show it). */
    fun hold() {
        if (sampleMs == 0L || kotlin.math.abs(displayedMs - sampleMs) > snapMs) displayedMs = sampleMs.toDouble()
    }

    /** One display frame while the countdown runs; returns the remaining time to show. */
    fun frame(frameNanos: Long): Double {
        if (sampleAtNanos == UNSET) sampleAtNanos = frameNanos
        val previous = lastFrameNanos
        lastFrameNanos = frameNanos
        if (previous == UNSET) return displayedMs
        // Compare like with like: the shown value belongs to the previous frame.
        val error = displayedMs - estimateAt(maxOf(previous, sampleAtNanos))
        if (kotlin.math.abs(error) > snapMs) {
            displayedMs = estimateAt(frameNanos)
            return displayedMs
        }
        val stepMs = ((frameNanos - previous) / 1_000_000.0).coerceIn(0.0, MAX_STEP_MS)
        // Past the extrapolation limit the transport counts as stopped: the bar only settles onto
        // the last sample (never past it). Before that it runs in real time, corrected by the error.
        val transportRunning = (maxOf(previous, sampleAtNanos) - sampleAtNanos) / 1_000_000.0 < maxExtrapolationMs
        val rate = if (transportRunning) (1.0 + error / CATCH_UP_MS).coerceIn(MIN_RATE, MAX_RATE)
        else (error / CATCH_UP_MS).coerceIn(0.0, MAX_RATE)
        displayedMs = (displayedMs - stepMs * rate).coerceAtLeast(0.0)
        return displayedMs
    }

    /** The transport's remaining time extrapolated in real time from its latest sample. */
    private fun estimateAt(frameNanos: Long): Double =
        (sampleMs - ((frameNanos - sampleAtNanos) / 1_000_000.0).coerceAtMost(maxExtrapolationMs)).coerceAtLeast(0.0)

    internal companion object {
        private const val UNSET = Long.MIN_VALUE
        /** Longest real time one frame may advance the bar; a stalled frame is caught up gradually. */
        const val MAX_STEP_MS = 50.0
        /** A difference is corrected over roughly this long. */
        const val CATCH_UP_MS = 1_000.0
        const val MIN_RATE = 0.5
        const val MAX_RATE = 1.5
        /** Larger differences are a real discontinuity and are shown at once. */
        const val SNAP_MS = 3_000.0
    }
}

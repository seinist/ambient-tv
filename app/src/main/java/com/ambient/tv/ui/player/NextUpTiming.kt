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
 * The countdown bar runs on its own between transport samples. It only jumps to a sample when
 * the two differ by more than a second of countdown (stall, late first sample); smaller
 * differences are absorbed by the speed of the next run.
 */
internal fun nextUpCountdownNeedsSnap(displayed: Float, target: Float, leadSeconds: Int): Boolean =
    !displayed.isFinite() || kotlin.math.abs(displayed - target) > 1f / leadSeconds.coerceAtLeast(1)

/** Time for the bar to reach zero from where it is now: the remaining countdown itself. */
internal fun nextUpCountdownRunMs(remainingMs: Long): Int = remainingMs.coerceIn(1L, 600_000L).toInt()

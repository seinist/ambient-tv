package com.ambient.tv.ui.player

import com.ambient.tv.domain.model.PlaybackSegment

/** An open marker is a provider claim; a bounded marker must reach the actual end. */
internal fun finalCreditsAt(positionMs: Long, durationMs: Long, segments: List<PlaybackSegment>): PlaybackSegment? {
    if (durationMs <= 0 || positionMs < 0) return null
    return activeFinalCreditsAt(positionMs, durationMs, finalCreditsMarker(durationMs, segments))
}

/** The normalized final marker is invariant while duration and segment inputs are unchanged.
 * Normalize the complete list: non-credit markers participate in the original 100-item cap.
 */
internal fun finalCreditsMarker(durationMs: Long, segments: List<PlaybackSegment>): PlaybackSegment? {
    if (durationMs <= 0L) return null
    val last = com.ambient.tv.domain.model.normalizePlaybackSegments(segments, durationMs)
        .lastOrNull { it.type == "credits" } ?: return null
    return last.takeIf { it.endMs == -1L || it.endMs >= durationMs }
}

internal fun activeFinalCreditsAt(positionMs: Long, durationMs: Long, marker: PlaybackSegment?): PlaybackSegment? =
    marker?.takeIf { durationMs > 0L && positionMs >= 0L &&
        positionMs >= it.startMs && positionMs <= durationMs &&
        (it.endMs == -1L || it.endMs >= durationMs) }

internal fun playbackIsComplete(positionMs: Long, durationMs: Long, ended: Boolean,
    segments: List<PlaybackSegment>, watchedThresholdPercent: Int = 90): Boolean = ended ||
    (durationMs > 0 && positionMs.toDouble() / durationMs >= watchedThresholdPercent.coerceIn(1, 100) / 100.0) ||
    finalCreditsAt(positionMs, durationMs, segments) != null

/** Kodi-style resume rule: positions in the final N percent are treated as complete for resume only. */
internal fun shouldClearResumeAtEnd(positionMs: Long, durationMs: Long, ignoreEndPercent: Int): Boolean {
    if (durationMs <= 0 || positionMs < 0 || ignoreEndPercent <= 0) return false
    val boundary = 1.0 - ignoreEndPercent.coerceIn(0, 99) / 100.0
    return positionMs.toDouble() / durationMs >= boundary
}

/** Count only observed playback time. Seeking restarts the countdown; rewinding cancels it. */
internal class CreditsCountdown {
    private var marker: PlaybackSegment? = null
    private var previous: Long? = null
    private var wasPlaying = false
    private var elapsed = 0L
    private val cancelled = mutableSetOf<PlaybackSegment>()

    fun update(active: PlaybackSegment?, positionMs: Long, playing: Boolean, delaySeconds: Int): Long? {
        val delta = previous?.let { positionMs - it }
        if (delta != null && delta < -1_000) marker?.let(cancelled::add)
        val sameMarker = active == marker
        if (!sameMarker || active == null || delaySeconds <= 0) elapsed = 0
        if (sameMarker && active != null && delta != null) {
            when {
                delta > 2_000 -> elapsed = 0
                playing && wasPlaying && delta > 0 -> elapsed += delta
            }
        }
        marker = active
        previous = positionMs
        wasPlaying = playing
        return if (active == null || delaySeconds <= 0 || active in cancelled) null
        else (delaySeconds * 1_000L - elapsed).coerceAtLeast(0)
    }
}

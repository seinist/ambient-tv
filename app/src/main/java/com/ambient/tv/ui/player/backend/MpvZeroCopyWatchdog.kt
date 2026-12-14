package com.ambient.tv.ui.player.backend

/** Outcome of one zero-copy frame check poll. */
internal sealed interface ZeroCopyNoFrames {
    data object Wait : ZeroCopyNoFrames
    /** Reopen on copy-back; [remember] locks zero-copy for this app version (real evidence only). */
    data class Fail(val remember: Boolean) : ZeroCopyNoFrames
}

/**
 * Zero-copy black-plane detection. Only uninterrupted intervals with advancing playback count
 * as evidence. Buffering and missing clocks retain the unconfirmed safety timeout.
 */
internal class ZeroCopyFrameWatch {
    private var started = false
    private var startNs = 0L
    private var lastPollNs = 0L
    private var lastPositionMs = -1L
    private var previousPlaying = false
    private var playingNs = 0L

    fun reset() {
        started = false
        startNs = 0L
        lastPollNs = 0L
        lastPositionMs = -1L
        breakEvidence()
    }

    /** Retain the safety deadline, but never bridge an interrupted playback interval. */
    fun breakEvidence() {
        previousPlaying = false
        playingNs = 0L
    }

    /** One poll while the zero-copy decoder is engaged and the VO still has no output parameters. */
    fun poll(nowNs: Long, buffering: Boolean, positionMs: Long): ZeroCopyNoFrames {
        if (started && nowNs - lastPollNs < 0L) reset()
        if (!started) {
            started = true
            startNs = nowNs
        } else if (previousPlaying && !buffering && positionMs >= 0L && positionMs > lastPositionMs) {
            val elapsed = nowNs - lastPollNs
            playingNs += elapsed.coerceAtMost(EVIDENCE_NS - playingNs)
        } else {
            playingNs = 0L
        }
        previousPlaying = !buffering && positionMs >= 0L
        lastPollNs = nowNs
        lastPositionMs = positionMs
        return when {
            playingNs >= EVIDENCE_NS -> ZeroCopyNoFrames.Fail(remember = true)
            nowNs - startNs >= SAFETY_NS -> ZeroCopyNoFrames.Fail(remember = false)
            else -> ZeroCopyNoFrames.Wait
        }
    }

    companion object {
        const val EVIDENCE_NS = 3_000_000_000L
        const val SAFETY_NS = 10_000_000_000L
    }
}

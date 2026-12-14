package com.ambient.tv.ui.player.backend

/** Evidence from different native counters must never share a stall epoch. */
internal class MpvResidentVideoWatch {
    private var missing = false
    private var missingSince = 0L
    private var mode = 0 // 0: none, 1: queue counter, 2: AV clocks
    private var queue = Double.NaN
    private var videoAnchor = Double.NaN
    private var audioAnchor = Double.NaN
    private var lastAudio = Double.NaN
    private var stalledSince = 0L

    fun reset() {
        missing = false
        missingSince = 0L
        resetProgress()
    }

    private fun resetProgress() {
        mode = 0
        queue = Double.NaN
        videoAnchor = Double.NaN
        audioAnchor = Double.NaN
        lastAudio = Double.NaN
        stalledSince = 0L
    }

    fun observeMissing(now: Long, absent: Boolean): Boolean {
        if (!absent) { missing = false; return false }
        if (!missing || now - missingSince < 0L) {
            missing = true
            missingSince = now
        }
        return now - missingSince >= 5_000_000_000L
    }

    fun observeQueue(now: Long, count: Double): Boolean {
        if (!count.isFinite() || count < 0.0) { resetProgress(); return false }
        if (mode != 1 || count != queue || now - stalledSince < 0L) {
            mode = 1
            queue = count
            stalledSince = now
        }
        return now - stalledSince >= 10_000_000_000L
    }

    fun observeClocks(now: Long, video: Double, audio: Double): Boolean {
        if (!video.isFinite() || !audio.isFinite()) { resetProgress(); return false }
        if (mode != 2 || kotlin.math.abs(video - videoAnchor) > 0.001 ||
            audio < lastAudio || now - stalledSince < 0L) {
            mode = 2
            videoAnchor = video
            audioAnchor = audio
            stalledSince = now
        }
        lastAudio = audio
        return audio - audioAnchor > 2.0 && now - stalledSince >= 5_000_000_000L
    }
}

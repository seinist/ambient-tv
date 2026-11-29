package com.ambient.tv.moonlight

/** Interval-only data for the shared performance OSD. No extra JNI or polling. */
internal data class MoonlightPerformanceSample(
    val sampledAtNanos: Long,
    val nominalFps: Double,
    val receivedFps: Double,
    val releasedFps: Double,
    val callbackFps: Double?,
    val networkFrameGapPercent: Double?,
    val rejectedInput: Long,
    val discardedOutput: Long,
    val outputDiscardPercent: Double?,
    val cadenceDeficitPercent: Double?,
    val video: MoonlightVideoMetrics,
    val audio: MoonlightAudioMetrics,
    val rttMs: Int?,
    val rttVarianceMs: Int?,
    val pendingVideo: Int,
    val pendingInputs: Int,
    val inputDispatchP95Ms: Int?,
    val audioUnderruns: Long?,
)

/**
 * Reject stale, cross-session, reconfiguration and non-monotonic samples. A rendered
 * callback counts a codec presentation notification, not a physical display scanout.
 * Frame-number gaps, decoder input rejects and output discards have different denominators.
 */
internal fun moonlightPerformanceSample(
    previous: MoonlightStreamStatus?,
    current: MoonlightStreamStatus,
    owner: Any,
): MoonlightPerformanceSample? {
    if (previous == null || previous.owner !== owner || current.owner !== owner ||
        previous.phase != MoonlightStreamPhase.STREAMING || current.phase != MoonlightStreamPhase.STREAMING ||
        previous.generation <= 0 || previous.generation != current.generation) return null
    val a = previous.metrics
    val b = current.metrics
    if (a.measurementId.isBlank() || a.measurementId != b.measurementId ||
        a.sampledAtNanos <= 0L || b.sampledAtNanos <= a.sampledAtNanos) return null
    val elapsed = b.sampledAtNanos - a.sampledAtNanos
    if (elapsed !in 500_000_000L..2_500_000_000L) return null
    val x = a.video
    val y = b.video
    if (x.decoderGeneration <= 0 || x.decoderGeneration != y.decoderGeneration ||
        x.hdrTransitionPending || y.hdrTransitionPending || x.fps != y.fps || y.fps !in 1..240 ||
        x.decoder != y.decoder || x.mime != y.mime || x.width != y.width || x.height != y.height ||
        x.compressedInputPath != y.compressedInputPath) return null
    fun delta(old: Long, new: Long): Long? = if (old >= 0L && new >= old) new - old else null
    val received = delta(x.received, y.received) ?: return null
    val missing = delta(x.missing, y.missing) ?: return null
    val released = delta(x.rendered, y.rendered) ?: return null
    val rejected = delta(x.inputRejected, y.inputRejected) ?: return null
    val discarded = delta(x.outputDiscarded, y.outputDiscarded) ?: return null
    val presented = delta(x.presentationCallbacksInGeneration, y.presentationCallbacksInGeneration) ?: return null
    val seconds = elapsed / 1e9
    val target = y.fps.toDouble()
    // Require callback evidence on both interval endpoints. Zero before any
    // callbacks is unknown; zero after observed callbacks is a valid observation.
    val callbackFps = if (x.presentationCallbacksInGeneration > 0) presented / seconds else null
    fun ratio(n: Long, other: Long): Double? {
        val total = n.toDouble() + other.toDouble()
        return if (total > 0.0) n * 100.0 / total else null
    }
    fun freshAudio(metrics: MoonlightStreamMetrics): Boolean =
        metrics.audio.audioGeneration > 0L && !metrics.audio.recovering &&
            metrics.audio.sampledAtNanos > 0L &&
            metrics.sampledAtNanos >= metrics.audio.sampledAtNanos &&
            metrics.sampledAtNanos - metrics.audio.sampledAtNanos <= 1_000_000_000L
    val currentAudio = if (freshAudio(b)) b.audio else b.audio.copy(estimatedQueuedMs = null)
    val audioUnderruns = if (freshAudio(a) && freshAudio(b) &&
        a.audio.audioGeneration == b.audio.audioGeneration)
        delta(a.audio.underruns.toLong(), b.audio.underruns.toLong()) else null
    return MoonlightPerformanceSample(
        b.sampledAtNanos, target, received / seconds, released / seconds, callbackFps,
        ratio(missing, received), rejected, discarded, ratio(discarded, released),
        callbackFps?.let { ((target - it) / target * 100.0).coerceIn(0.0, 100.0) },
        y, currentAudio, b.rttMs, b.rttVarianceMs, b.pendingVideoFrames, b.pendingInputs,
        b.inputDispatchP95Ms, audioUnderruns,
    )
}

package com.ambient.tv.moonlight

data class MoonlightStreamStatus(
    val phase: MoonlightStreamPhase = MoonlightStreamPhase.IDLE,
    val title: String = "",
    val detail: String = "",
    val error: String? = null,
    val metrics: MoonlightStreamMetrics = MoonlightStreamMetrics(),
    val retryable: Boolean = false,
    val owner: Any? = null,
    val generation: Long = 0L,
    val rejectedVideoFormat: Int = 0,
    val adaptNetworkQuality: Boolean = false,
    val safeDecoderRetry: Boolean = false,
    val clipboardSupported: Boolean = false,
    val clipboardReceiving: Boolean = false,
) {
    val active: Boolean get() = phase in setOf(
        MoonlightStreamPhase.CONNECTING, MoonlightStreamPhase.STREAMING, MoonlightStreamPhase.STOPPING)
}

/** HDR10 decoder color and presentation callbacks for the window's current stream generation. */
internal fun moonlightHasPresentedHdr10(status: MoonlightStreamStatus, owner: Any, generation: Long): Boolean {
    if (status.owner !== owner || status.generation != generation || status.phase != MoonlightStreamPhase.STREAMING) {
        return false
    }
    val video = status.metrics.video
    return video.hdrSignaled == true && video.hdrOutputEvidence == "confirmed" &&
        video.presentationCallbacksInGeneration > 0L
}

/** Session-local statistics, sampled by the engine rather than recomposed per frame. */
data class MoonlightVideoMetrics(
    val mime: String = "", val decoder: String = "", val width: Int = 0,
    val height: Int = 0, val fps: Int = 0, val hdr: Boolean = false,
    val received: Long = 0, val missing: Long = 0, val rendered: Long = 0,
    val dropped: Long = 0, val decodeMicros: Long = 0,
    val hostTenthsMs: Long = 0, val hostSamples: Long = 0,
    val presented: Long = 0,
    val assemblyP95Ms: Int? = null,
    val releaseP95Ms: Int? = null,
    val presentationP95Ms: Int? = null,
    val recentPresentationMs: Double? = null,
    val presentationSampleNanos: Long = 0L,
    val outputColorStandard: Int? = null,
    val outputColorTransfer: Int? = null,
    val outputColorRange: Int? = null,
    val outputHdrStaticBytes: Int? = null,
    val hdrSignaled: Boolean? = null,
    val hdrNegotiated: Boolean = false,
    val hdrTransitionPending: Boolean = false,
    val decoderGeneration: Long = 0,
    val assemblyHistogram: List<Long> = emptyList(),
    val releaseHistogram: List<Long> = emptyList(),
    val presentationHistogram: List<Long> = emptyList(),
    /** null means unavailable or not queried; compatibility is not actual zero-copy. */
    val linearBlockCopyFreeCompatible: Boolean? = null,
    val compressedInputPath: String = "unknown",
    val nativeDirectPictures: Long = 0L,
    val nativeArrayFallbackPictures: Long = 0L,
    val legacyArrayPictures: Long = 0L,
    /** Local input rejection and deliberate output discard; neither is a display drop. */
    val inputRejected: Long = 0L,
    val outputDiscarded: Long = 0L,
    /** Callback evidence belongs to the current decoder, not a previous HDR generation. */
    val presentationCallbacksInGeneration: Long = 0L,
) {
    // Android COLOR_STANDARD_BT2020=6, COLOR_TRANSFER_ST2084=6.
    // Decoder metadata is evidence only, not a physical HDMI/panel measurement.
    val hdrOutputEvidence: String get() = when {
        hdrTransitionPending || !hdr || outputColorStandard == null || outputColorTransfer == null -> "unknown"
        outputColorStandard == 6 && outputColorTransfer == 6 -> "confirmed"
        else -> "mismatch"
    }
}
data class MoonlightAudioMetrics(
    val channels: Int = 0, val rate: Int = 0, val bufferFrames: Int = 0,
    val underruns: Int = 0, val droppedSamples: Long = 0,
    val estimatedQueuedMs: Double? = null,
    val nativeQueuedMs: Int = -1, // Unknown until a successful native queue sample.
    val recovering: Boolean = false,
    val sampledAtNanos: Long = 0L,
    val timestampBacked: Boolean = false,
    val queueReductionMs: Int = 0,
    val audioGeneration: Long = 0,
)
data class MoonlightStreamMetrics(
    val video: MoonlightVideoMetrics = MoonlightVideoMetrics(),
    val audio: MoonlightAudioMetrics = MoonlightAudioMetrics(),
    val rttMs: Int? = null, val rttVarianceMs: Int? = null,
    val outputFps: Double = 0.0,
    val presentedFps: Double = 0.0,
    val pendingVideoFrames: Int = -1, // Unknown until a successful native queue sample.
    val networkPoor: Boolean = false,
    val inputDispatchP95Ms: Int? = null,
    val pendingInputs: Int = 0,
    val avQueueDifferenceMs: Double? = null,
    val audioQueueReductionMs: Int = 0,
    val sampledAtNanos: Long = 0L,
    val measurementId: String = "",
    val inputOldestHistogram: List<Long> = emptyList(),
    val inputLatestHistogram: List<Long> = emptyList(),
    val inputOperationHistogram: List<Long> = emptyList(),
    val outputFpsKnown: Boolean = false,
    val presentedFpsKnown: Boolean = false,
)

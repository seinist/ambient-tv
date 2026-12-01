package com.ambient.tv.ui.performance

/** Values are owner-thread snapshots, not end-to-end output latency measurements. */
internal data class GameAudioSample(
    val generation: Long,
    val sourceRate: Int,
    val sinkRate: Int,
    val channels: Int,
    val burstFrames: Int?,
    val backend: Int,
    val deviceId: Int?,
    val capacityFrames: Int,
    val queueFrames: Int,
    val sinkBufferFrames: Int?,
    val xruns: Long?,
    val missingFrames: Long,
    val droppedFrames: Long,
    val callbackFrames: Int?,
) {
    val queueMs: Double get() = queueFrames * 1000.0 / sourceRate
    val sinkBufferMs: Double? get() = sinkBufferFrames?.let { it * 1000.0 / sinkRate }
}

/** No optimistic fallback: inactive, incomplete and malformed snapshots are unavailable. */
internal fun gameAudioSample(raw: LongArray): GameAudioSample? {
    if (raw.size != 15 || raw[0] < 0 || raw[1] != 1L ||
        raw[2] !in 1L..Int.MAX_VALUE.toLong() || raw[3] !in 1L..Int.MAX_VALUE.toLong() ||
        raw[4] !in 1L..32L || raw[8] !in 1L..Int.MAX_VALUE.toLong() ||
        raw[9] !in 0L..raw[8] || raw[12] < 0 || raw[13] < 0) return null
    fun positive(index: Int): Int? = raw[index].takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
    return GameAudioSample(raw[0], raw[2].toInt(), raw[3].toInt(), raw[4].toInt(),
        positive(5), raw[6].takeIf { it in 1L..2L }?.toInt() ?: 0, positive(7),
        raw[8].toInt(), raw[9].toInt(), positive(10), raw[11].takeIf { it >= 0 },
        raw[12], raw[13], positive(14))
}

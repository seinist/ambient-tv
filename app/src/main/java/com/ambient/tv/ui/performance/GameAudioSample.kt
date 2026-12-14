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
    val estimatedSinkDelayMs: Double? = null,
    val resampleRatio: Double? = null,
    val callbackTiming: GameAudioCallbackTiming? = null,
) {
    val queueMs: Double get() = queueFrames * 1000.0 / sourceRate
    val sinkBufferMs: Double? get() = sinkBufferFrames?.let { it * 1000.0 / sinkRate }
}

/** Histogram percentile upper bounds, not exact measured quantiles.
 * Bucket 11 is open-ended (>128 ms) and must not be reported as a finite bound. */
internal data class GameAudioCallbackTiming(val count: Long, val p95Bucket: Int, val p99Bucket: Int) {
    fun upperBoundMs(bucket: Int): Double? = if (bucket in 0..10) 0.125 * (1 shl bucket) else null
}
internal fun gameAudioCallbackTiming(buckets: LongArray): GameAudioCallbackTiming? {
    if (buckets.size != 12 || buckets.any { it < 0 || it > Long.MAX_VALUE / 12 }) return null
    val count = buckets.sum()
    if (count == 0L) return null
    // ceil(p*n), without multiplying the full count by p.
    fun bucket(percent: Int): Int {
        val target = (count / 100) * percent + ((count % 100) * percent + 99) / 100
        var accumulated = 0L
        return buckets.indices.first { index -> accumulated += buckets[index]; accumulated >= target }
    }
    return GameAudioCallbackTiming(count, bucket(95), bucket(99))
}

/** No optimistic fallback: inactive, incomplete and malformed snapshots are unavailable. */
internal fun gameAudioSample(raw: LongArray): GameAudioSample? {
    if (raw.size !in setOf(15, 29) || raw[0] < 0 || raw[1] != 1L ||
        raw[2] !in 1L..Int.MAX_VALUE.toLong() || raw[3] !in 1L..Int.MAX_VALUE.toLong() ||
        raw[4] !in 1L..32L || raw[8] !in 1L..Int.MAX_VALUE.toLong() ||
        raw[9] !in 0L..raw[8] || raw[12] < 0 || raw[13] < 0) return null
    fun positive(index: Int): Int? = raw[index].takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
    return GameAudioSample(raw[0], raw[2].toInt(), raw[3].toInt(), raw[4].toInt(),
        positive(5), raw[6].takeIf { it in 1L..2L }?.toInt() ?: 0, positive(7),
        raw[8].toInt(), raw[9].toInt(), positive(10), raw[11].takeIf { it >= 0 },
        raw[12], raw[13], positive(14),
        raw.getOrNull(15)?.takeIf { it in 0L..60000000L }?.div(1000.0),
        raw.getOrNull(16)?.takeIf { it >= 0 }?.div(1000000.0),
        if (raw.size == 29) gameAudioCallbackTiming(raw.copyOfRange(17, 29)) else null)
}

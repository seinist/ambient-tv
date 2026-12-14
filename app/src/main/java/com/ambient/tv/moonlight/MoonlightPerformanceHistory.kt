package com.ambient.tv.moonlight

/** IDs match the shared graph extension contract from PR #565. */
internal enum class MoonlightGraphMetric(val key: String, val milliseconds: Boolean, val estimated: Boolean = false) {
    NETWORK_GAP("stream:network_gap", false),
    OUTPUT_DISCARD("stream:output_discard", false),
    CALLBACK_DEFICIT("stream:callback_deficit", false, true),
    RTT("stream:rtt", true),
    RELEASE_LATENCY("stream:release_latency", true),
    INPUT_DISPATCH("stream:input_dispatch", true);

    fun read(sample: MoonlightPerformanceSample?): Double? {
        sample ?: return null
        val value = when (this) {
            NETWORK_GAP -> sample.networkFrameGapPercent
            OUTPUT_DISCARD -> sample.outputDiscardPercent
            CALLBACK_DEFICIT -> sample.cadenceDeficitPercent
            RTT -> sample.rttMs?.toDouble()
            RELEASE_LATENCY -> sample.video.releaseP95Ms?.toDouble()
            INPUT_DISPATCH -> sample.inputDispatchP95Ms?.toDouble()
        }
        return value?.takeIf { it.isFinite() && it >= 0.0 && (milliseconds || it <= 100.0) }
    }
}

internal data class MoonlightGraphObservation(val realtimeMs: Long, val values: List<Double?>) {
    fun value(metric: MoonlightGraphMetric): Double? = values.getOrNull(metric.ordinal)
}

/** Clock uses elapsedRealtime like the shared graph, not wall time or codec PTS. */
internal class MoonlightPerformanceHistory {
    private var generation = 0L
    private var identity = ""
    private val points = ArrayDeque<MoonlightGraphObservation>()

    fun clear() {
        points.clear()
        generation = 0L
        identity = ""
    }

    fun record(session: Long, measurement: String, realtimeMs: Long,
               sample: MoonlightPerformanceSample?): List<MoonlightGraphObservation> {
        if (session <= 0L || measurement.isBlank()) {
            clear()
            return emptyList()
        }
        if (session != generation || measurement != identity) {
            clear()
            generation = session
            identity = measurement
        }
        return append(realtimeMs, sample)
    }

    fun gap(realtimeMs: Long): List<MoonlightGraphObservation> =
        if (generation == 0L) emptyList() else append(realtimeMs, null)

    /** Age an interrupted stream out of the graph; do not retain an all-null rolling buffer. */
    fun advanceGap(realtimeMs: Long): List<MoonlightGraphObservation> {
        val remaining = gap(realtimeMs)
        if (remaining.none { point -> point.values.any { it != null } }) {
            points.clear()
            return emptyList()
        }
        return remaining
    }

    private fun append(realtimeMs: Long, sample: MoonlightPerformanceSample?): List<MoonlightGraphObservation> {
        if (realtimeMs < 0L) {
            clear()
            return emptyList()
        }
        val last = points.lastOrNull()
        if (last != null && realtimeMs < last.realtimeMs) points.clear()
        else if (last != null && realtimeMs == last.realtimeMs) points.removeLast()
        points.addLast(MoonlightGraphObservation(realtimeMs, MoonlightGraphMetric.entries.map { it.read(sample) }))
        while (points.size > 241 || points.first().realtimeMs < realtimeMs - 120_000L) points.removeFirst()
        return points.toList()
    }
}

/** The engine timestamps snapshots with nanoTime; never compare against elapsedRealtime. */
internal fun moonlightPerformanceSampleFresh(sampleNanos: Long, nowNanos: Long): Boolean =
    sampleNanos > 0L && nowNanos >= sampleNanos && nowNanos - sampleNanos <= 3_000_000_000L

package com.ambient.tv.ui.performance

import kotlin.math.ceil

internal data class CoreFrameIntervalStats(
    val samples: Int,
    val onePercentLowFps: Double?,
    val p99Ms: Double,
    val maxMs: Double,
)

/** 1% low = reciprocal of the mean of the slowest ceil(1%) real completion intervals.
 * Require at least 100 valid intervals; don't report an invented warm-up value.
 */
internal fun coreFrameIntervalStats(intervalsNs: LongArray): CoreFrameIntervalStats? {
    val sorted = intervalsNs.filter { it > 0 }.sorted()
    if (sorted.isEmpty()) return null
    val count = sorted.size
    val slowest = ceil(count / 100.0).toInt().coerceAtLeast(1)
    val slowMeanNs = sorted.takeLast(slowest).map { it.toDouble() }.average()
    return CoreFrameIntervalStats(count,
        if (count >= 100) 1_000_000_000.0 / slowMeanNs else null,
        sorted[(ceil(count * 0.99).toInt() - 1).coerceIn(0, count - 1)] / 1_000_000.0,
        sorted.last() / 1_000_000.0)
}

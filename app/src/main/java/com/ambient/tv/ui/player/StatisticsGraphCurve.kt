package com.ambient.tv.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path

/** A change shown as a vertical line in a statistics graph, e.g. "SVP" when SVP starts. */
internal data class StatisticsGraphMarker(val realtimeMs: Long, val label: String)

/**
 * Tangents of a monotone cubic through [xs]/[ys] (Fritsch–Carlson). Between two samples the
 * curve stays within their values: no overshoot above a peak or below zero, so a graph keeps
 * its truthful range while losing the corners of a polyline.
 */
internal fun monotoneTangents(xs: FloatArray, ys: FloatArray): FloatArray {
    val n = xs.size
    val m = FloatArray(n)
    if (n < 2) return m
    val d = FloatArray(n - 1) { i ->
        val h = xs[i + 1] - xs[i]
        if (h == 0f) 0f else (ys[i + 1] - ys[i]) / h
    }
    m[0] = d[0]
    m[n - 1] = d[n - 2]
    for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0f) 0f else (d[i - 1] + d[i]) / 2f
    for (i in 0 until n - 1) {
        if (d[i] == 0f) {
            m[i] = 0f
            m[i + 1] = 0f
            continue
        }
        val a = m[i] / d[i]
        val b = m[i + 1] / d[i]
        // A tangent against the segment's direction would leave its range.
        if (a < 0f) m[i] = 0f
        if (b < 0f) m[i + 1] = 0f
        val s = a * a + b * b
        if (s > 9f) {
            val t = 3f / kotlin.math.sqrt(s)
            m[i] = t * a * d[i]
            m[i + 1] = t * b * d[i]
        }
    }
    return m
}

/** Bezier control points of segment [i] for [monotoneTangents]; both lie within the segment's range. */
internal fun monotoneControlPoints(xs: FloatArray, ys: FloatArray, m: FloatArray, i: Int): Pair<Offset, Offset> {
    val h = (xs[i + 1] - xs[i]) / 3f
    return Offset(xs[i] + h, ys[i] + m[i] * h) to Offset(xs[i + 1] - h, ys[i + 1] - m[i + 1] * h)
}

/** Appends one run of points as a smooth monotone curve (moveTo the first point). */
internal fun Path.addMonotoneRun(points: List<Offset>) {
    if (points.isEmpty()) return
    moveTo(points[0].x, points[0].y)
    if (points.size == 1) return
    val xs = FloatArray(points.size) { points[it].x }
    val ys = FloatArray(points.size) { points[it].y }
    val m = monotoneTangents(xs, ys)
    for (i in 0 until points.size - 1) {
        val (c1, c2) = monotoneControlPoints(xs, ys, m, i)
        cubicTo(c1.x, c1.y, c2.x, c2.y, xs[i + 1], ys[i + 1])
    }
}

/**
 * A calmer line for display: exponential smoothing that restarts after each gap (null),
 * so a missing interval never pulls in old values. The heading keeps the raw latest value.
 */
internal fun calmedGraphValues(values: List<Double?>, weight: Double = GRAPH_CALM_WEIGHT): List<Double?> {
    var previous: Double? = null
    return values.map { value ->
        if (value == null) {
            previous = null
            null
        } else {
            val calm = previous?.let { it + (value - it) * weight } ?: value
            previous = calm
            calm
        }
    }
}

/** Share of a new sample taken into the calmed line: two samples settle about 75 %. */
internal const val GRAPH_CALM_WEIGHT = 0.5

/**
 * How far a smoothly scrolling graph draws behind real time: one sampling interval, so the
 * newest sample enters at the right edge and slides in instead of popping up. Estimated from
 * the last gaps between samples (they follow the configured interval).
 */
internal fun graphDisplayLagMs(times: List<Long>): Long {
    if (times.size < 2) return 0L
    val gaps = (times.size - 1 downTo maxOf(1, times.size - 3)).map { times[it] - times[it - 1] }.filter { it > 0L }
    if (gaps.isEmpty()) return 0L
    return gaps.average().toLong().coerceIn(250L, 5_000L)
}

package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatisticsGraphCurveTest {
    @Test fun controlPointsStayWithinEachSegment() {
        // Spikes, plateaus and a drop to zero: no control point may leave its segment's range,
        // so the drawn curve never overshoots a peak or dips below zero.
        val xs = floatArrayOf(0f, 10f, 20f, 30f, 40f, 50f, 60f, 70f)
        val ys = floatArrayOf(90f, 90f, 10f, 85f, 88f, 90f, 0f, 0f)
        val m = monotoneTangents(xs, ys)
        for (i in 0 until xs.size - 1) {
            val (c1, c2) = monotoneControlPoints(xs, ys, m, i)
            val low = minOf(ys[i], ys[i + 1]) - 1e-3f
            val high = maxOf(ys[i], ys[i + 1]) + 1e-3f
            assertTrue("segment $i c1=${c1.y}", c1.y in low..high)
            assertTrue("segment $i c2=${c2.y}", c2.y in low..high)
            assertTrue(c1.x in xs[i]..xs[i + 1] && c2.x in xs[i]..xs[i + 1])
        }
    }

    @Test fun flatAndShortRunsAreHandled() {
        assertEquals(0, monotoneTangents(floatArrayOf(), floatArrayOf()).size)
        assertEquals(0f, monotoneTangents(floatArrayOf(1f), floatArrayOf(5f))[0])
        val flat = monotoneTangents(floatArrayOf(0f, 1f, 2f), floatArrayOf(3f, 3f, 3f))
        assertTrue(flat.all { it == 0f })
    }

    @Test fun calmedValuesRestartAfterGaps() {
        val calm = calmedGraphValues(listOf(0.0, 10.0, null, 8.0, 0.0))
        assertEquals(0.0, calm[0]!!, 1e-9)
        assertEquals(5.0, calm[1]!!, 1e-9)
        assertNull(calm[2])
        // A gap does not carry 5.0 into the next run.
        assertEquals(8.0, calm[3]!!, 1e-9)
        assertEquals(4.0, calm[4]!!, 1e-9)
    }

    @Test fun displayLagFollowsTheSamplingInterval() {
        assertEquals(0L, graphDisplayLagMs(listOf(1_000L)))
        assertEquals(1_000L, graphDisplayLagMs(listOf(0L, 1_000L, 2_000L, 3_000L)))
        assertEquals(500L, graphDisplayLagMs(listOf(0L, 500L, 1_000L)))
        // Bounded on both ends.
        assertEquals(250L, graphDisplayLagMs(listOf(0L, 10L, 20L)))
        assertEquals(5_000L, graphDisplayLagMs(listOf(0L, 60_000L)))
    }
}

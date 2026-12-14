package com.ambient.tv.ui.player

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class BoundedFrameHistoryTest {
    @Test fun matchesPreviousHardwareAndStatisticsSemantics() {
        val random = Random(642)
        repeat(4000) {
            val now = random.nextLong(0L, 500_000L)
            val previous = List(random.nextInt(0, 400)) {
                FrameDropHistoryPoint(now + random.nextLong(-150_000L, 10_000L),
                    if (random.nextBoolean()) null else random.nextDouble(100.0), random.nextBoolean())
            }
            val point = FrameDropHistoryPoint(now, null, false)
            val cutoff = now - FRAME_DROP_HISTORY_MAX_WINDOW_MS
            assertEquals((previous + point).filter { it.realtimeMs >= cutoff }.takeLast(241),
                appendBoundedFrameHistory(previous, point))
            assertEquals((previous.filter { it.realtimeMs in cutoff until now } + point).takeLast(241),
                appendBoundedFrameHistory(previous, point, replaceAtSameTime = true))
        }
    }

    @Test fun snapshotsRetainGapsOrderAndInclusiveCutoffWithoutAliasing() {
        val now = 150_000L
        val cutoff = now - FRAME_DROP_HISTORY_MAX_WINDOW_MS
        val gap = FrameDropHistoryPoint(cutoff, null, true)
        val same = FrameDropHistoryPoint(now, 0.0, false)
        val point = FrameDropHistoryPoint(now, 1.0, false)
        val previous = mutableListOf(FrameDropHistoryPoint(cutoff - 1, 20.0, false), gap, same)
        val hardware = appendBoundedFrameHistory(previous, point)
        val statistics = appendBoundedFrameHistory(previous, point, replaceAtSameTime = true)
        previous.clear()
        assertEquals(listOf(gap, same, point), hardware)
        assertEquals(listOf(gap, point), statistics)
    }
}

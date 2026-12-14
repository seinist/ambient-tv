package com.ambient.tv.ui.performance

import com.ambient.tv.ui.player.FRAME_DROP_HISTORY_MAX_WINDOW_MS
import com.ambient.tv.ui.player.FrameDropHistoryPoint
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameCoreHistoryTest {
    @Test fun allFourSeriesMatchPreviousAppendFilterAndCap() {
        val random = Random(642)
        for (outOfOrder in listOf(false, true)) {
            val history = GameCoreHistory()
            val expected = Array(4) { emptyList<FrameDropHistoryPoint>() }
            var now = 1000000L
            repeat(4000) { step ->
                now += when (step % 29) {
                    0 -> 0L
                    1 -> if (outOfOrder) -250L else 100L
                    2 -> 150000L
                    else -> random.nextLong(100, 800)
                }
                val values = Array<Double?>(4) {
                    when (random.nextInt(8)) {
                        0 -> null
                        1 -> Double.NaN
                        2 -> Double.POSITIVE_INFINITY
                        else -> random.nextDouble(-5.0, 100.0)
                    }
                }
                history.record(now, values[0], values[1], values[2], values[3])
                for (graph in GameCoreGraph.entries) {
                    val index = graph.ordinal
                    expected[index] = (expected[index] + FrameDropHistoryPoint(now, values[index], graph == GameCoreGraph.DEFICIT))
                        .filter { it.realtimeMs >= now - FRAME_DROP_HISTORY_MAX_WINDOW_MS }.takeLast(241)
                    assertEquals(expected[index], history.points(graph))
                    assertEquals(expected[index].any { it.percent != null }, history.hasValues(graph))
                    assertEquals(expected[index].any { (it.percent ?: 0.0) > 0.0 }, history.hasIssue(graph))
                }
            }
        }
    }

    @Test fun hiddenGraphsRetainHistoryAndPublishedSnapshotsNeverMutate() {
        val history = GameCoreHistory()
        repeat(300) { history.record(it * 100L, it.toDouble(), null, 0.0, 1.0) }
        val published = history.points(GameCoreGraph.DEFICIT)
        val copy = published.toList()
        assertEquals(241, published.size)
        assertEquals(59.0, published.first().percent!!, 0.0)
        assertTrue(history.hasIssue(GameCoreGraph.PACING))
        assertFalse(history.hasIssue(GameCoreGraph.WSI))
        assertFalse(history.hasValues(GameCoreGraph.INTERVAL))
        history.record(200000L, null, null, null, null)
        assertEquals(copy, published)
        for (graph in GameCoreGraph.entries) {
            assertEquals(listOf(FrameDropHistoryPoint(200000L, null, graph == GameCoreGraph.DEFICIT)), history.points(graph))
            assertFalse(history.hasValues(graph))
            assertFalse(history.hasIssue(graph))
        }
    }
}

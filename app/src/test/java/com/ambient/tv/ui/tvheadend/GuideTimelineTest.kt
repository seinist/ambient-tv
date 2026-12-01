package com.ambient.tv.ui.tvheadend

import com.ambient.tv.livetv.LiveTvProgramme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GuideTimelineTest {
    private fun programme(id: String, start: Long, stop: Long) = LiveTvProgramme(
        eventId = id, channelUuid = "station", channelName = "Station",
        title = "Programme $id", startEpochSeconds = start, stopEpochSeconds = stop,
    )

    @Test fun everyGuideLaneUsesTheSameHalfHourOrigin() {
        assertEquals(5_400L, guideTimelineOrigin(7_200L))
        assertEquals(5_400L, guideTimelineOrigin(7_399L))
        assertEquals(7_200L, guideTimelineOrigin(9_001L))
        assertEquals(0L, guideTimelineOrigin(300L))
    }

    @Test fun proportionalSlotsKeepGapsAndOriginalEventIndices() {
        val a = programme("a", 4_800L, 6_000L)
        val b = programme("b", 6_600L, 8_400L)
        val slots = GuideTimeline(listOf(a, b), origin = 5_400L)
        assertEquals(listOf(a, b), (0 until slots.size).map(slots::programme))
        assertEquals(0L, slots.gapBeforeSeconds(0))
        assertEquals(600L, slots.visibleSeconds(0))
        assertEquals(600L, slots.gapBeforeSeconds(1))
        assertEquals(1_800L, slots.visibleSeconds(1))
        assertEquals(40f, guideTimelineWidthDp(slots.visibleSeconds(0)), 0.001f)
        assertEquals(120f, guideTimelineWidthDp(slots.visibleSeconds(1)), 0.001f)
        assertEquals(40f, guideTimelineWidthDp(slots.gapBeforeSeconds(1)), 0.001f)
    }

    @Test fun overlappingEpgEventsDoNotCreateNegativeSpaceOrShiftFocusIndices() {
        val first = programme("a", 4_800L, 7_200L)
        val overlap = programme("b", 7_000L, 8_400L)
        val future = programme("c", 9_000L, 10_800L)
        val slots = GuideTimeline(listOf(first, overlap, future), 5_400L)
        assertEquals(3, slots.size)
        assertEquals(0L, slots.gapBeforeSeconds(1))
        assertEquals(1_200L, slots.visibleSeconds(1))
        assertEquals(600L, slots.gapBeforeSeconds(2))
        assertTrue((0 until slots.size).all { slots.visibleSeconds(it) >= 0L && slots.gapBeforeSeconds(it) >= 0L })
    }

    @Test fun compactTimelineMatchesOriginalCursorAlgorithmAcrossRandomEvents() {
        val random = Random(642)
        repeat(2_000) {
            val origin = random.nextLong(0L, 20_000L)
            val events = List(random.nextInt(0, 100)) { index ->
                val start = random.nextLong(-1_000L, 40_000L)
                programme("id-$index", start, start + random.nextLong(-2_000L, 8_000L))
            }
            val timeline = GuideTimeline(events, origin)
            assertEquals(events.size, timeline.size)
            var cursor = origin
            events.forEachIndexed { index, event ->
                val gap = (event.startEpochSeconds - cursor).coerceAtLeast(0L)
                val start = maxOf(cursor, event.startEpochSeconds)
                val visible = (event.stopEpochSeconds - start).coerceAtLeast(0L)
                cursor = maxOf(cursor, event.stopEpochSeconds)
                assertEquals(event, timeline.programme(index))
                assertEquals(gap, timeline.gapBeforeSeconds(index))
                assertEquals(visible, timeline.visibleSeconds(index))
            }
        }
    }
}

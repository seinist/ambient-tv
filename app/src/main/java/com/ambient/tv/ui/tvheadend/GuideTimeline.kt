package com.ambient.tv.ui.tvheadend

import com.ambient.tv.livetv.LiveTvProgramme

/** One shared half-hour time origin keeps all guide lanes aligned when initially opened. */
internal fun guideTimelineOrigin(nowEpochSeconds: Long): Long =
    ((nowEpochSeconds - 1_800L).coerceAtLeast(0L) / 1_800L) * 1_800L

/**
 * Compact geometry for one lazy EPG lane. Keep the source event ordering and primitive
 * durations, instead of allocating a slot object and a second event reference for every
 * programme (including offscreen ones). No change to cursor advancement or overlap policy.
 */
internal class GuideTimeline(private val events: List<LiveTvProgramme>, origin: Long) {
    private val gaps = LongArray(events.size)
    private val visible = LongArray(events.size)

    init {
        var cursor = origin
        events.forEachIndexed { index, event ->
            gaps[index] = (event.startEpochSeconds - cursor).coerceAtLeast(0L)
            val start = maxOf(cursor, event.startEpochSeconds)
            visible[index] = (event.stopEpochSeconds - start).coerceAtLeast(0L)
            cursor = maxOf(cursor, event.stopEpochSeconds)
        }
    }

    val size: Int get() = events.size
    fun programme(index: Int): LiveTvProgramme = events[index]
    fun gapBeforeSeconds(index: Int): Long = gaps[index]
    fun visibleSeconds(index: Int): Long = visible[index]
}

/** True time-proportional width, unlike the old fixed 150-430dp clipping. */
internal fun guideTimelineWidthDp(seconds: Long): Float =
    (seconds.coerceAtLeast(0L).toFloat() / 60f) * 4f

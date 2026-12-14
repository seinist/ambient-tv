package com.ambient.tv.ui.performance

import com.ambient.tv.ui.player.FrameDropHistoryPoint
import com.ambient.tv.ui.player.FRAME_DROP_HISTORY_MAX_WINDOW_MS
import java.util.ArrayDeque

internal enum class GameCoreGraph { DEFICIT, INTERVAL, WSI, PACING }

/** Four aligned, bounded histories. Only displayed graphs need immutable list snapshots. */
internal class GameCoreHistory {
    private val buffers = Array(GameCoreGraph.entries.size) { ArrayDeque<FrameDropHistoryPoint>(241) }
    private var ordered = true
    private var lastTime = Long.MIN_VALUE

    fun record(now: Long, deficit: Double?, interval: Double?, wsi: Double?, pacing: Double?) {
        if (now < lastTime) ordered = false
        lastTime = now
        append(GameCoreGraph.DEFICIT, FrameDropHistoryPoint(now, deficit, true))
        append(GameCoreGraph.INTERVAL, FrameDropHistoryPoint(now, interval, false))
        append(GameCoreGraph.WSI, FrameDropHistoryPoint(now, wsi, false))
        append(GameCoreGraph.PACING, FrameDropHistoryPoint(now, pacing, false))
    }

    private fun append(graph: GameCoreGraph, point: FrameDropHistoryPoint) {
        val buffer = buffers[graph.ordinal]
        val cutoff = point.realtimeMs - FRAME_DROP_HISTORY_MAX_WINDOW_MS
        if (ordered) {
            while (buffer.isNotEmpty() && buffer.first.realtimeMs < cutoff) buffer.removeFirst()
        } else {
            // Defensive path for non-monotone inputs; retain the old filter semantics.
            val iterator = buffer.iterator()
            while (iterator.hasNext()) if (iterator.next().realtimeMs < cutoff) iterator.remove()
        }
        if (buffer.size >= 241) buffer.removeFirst()
        buffer.addLast(point)
    }

    fun hasValues(graph: GameCoreGraph): Boolean = buffers[graph.ordinal].any { it.percent != null }
    fun hasIssue(graph: GameCoreGraph): Boolean = buffers[graph.ordinal].any { (it.percent ?: 0.0) > 0.0 }
    fun points(graph: GameCoreGraph): List<FrameDropHistoryPoint> {
        val buffer = buffers[graph.ordinal]
        return ArrayList<FrameDropHistoryPoint>(buffer.size).apply { for (point in buffer) add(point) }
    }
}

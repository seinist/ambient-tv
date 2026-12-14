package com.ambient.tv.companion

import java.util.ArrayDeque

/**
 * A transport-ordered digital stick tap can still arrive entirely between core polls.
 * Replay only observed full-travel digital components, retaining each stick vector
 * for a short polling interval. Ordinary (unmarked) analog axes remain live.
 *
 * One queue per stick rather than one per direction: a keypad LEFT -> UP must not
 * accidentally become a diagonal while LEFT is being retained. The wire hint is
 * never used to invent movement that was absent from the actual analog sample.
 */
internal class CompanionDiscreteStickGate(
    private val minPressMs: Long = 35L,
    private val minGapMs: Long = 17L,
) {
    init { require(minPressMs > 0L && minGapMs > 0L) }

    private class Lane {
        var desired = 0
        var effective = 0
        var changedAt: Long? = null
        val pending = ArrayDeque<Int>()
    }

    private val lanes = Array(2) { Lane() }

    fun update(directions: Int, leftX: Float, leftY: Float, rightX: Float, rightY: Float, nowMs: Long) {
        updateLane(lanes[0], observed(directions and 15, leftX, leftY))
        updateLane(lanes[1], observed((directions ushr 4) and 15, rightX, rightY))
        settle(nowMs)
    }

    private fun updateLane(lane: Lane, next: Int) {
        if (next == lane.desired) return
        require(lane.pending.size < 32) { "Companion digital stick edge backlog" }
        lane.pending.addLast(next)
        lane.desired = next
    }

    fun settle(nowMs: Long) {
        for (lane in lanes) {
            while (lane.pending.isNotEmpty()) {
                val next = lane.pending.first
                if (next == lane.effective) {
                    lane.pending.removeFirst()
                    continue
                }
                if (remaining(lane, nowMs) > 0L) break
                lane.effective = lane.pending.removeFirst()
                lane.changedAt = nowMs
            }
        }
    }

    fun nextReleaseDelay(nowMs: Long): Long? {
        var earliest: Long? = null
        for (lane in lanes) {
            if (lane.pending.isEmpty()) continue
            val delay = remaining(lane, nowMs).coerceAtLeast(1L)
            earliest = earliest?.let { minOf(it, delay) } ?: delay
        }
        return earliest
    }

    private fun remaining(lane: Lane, nowMs: Long): Long {
        val changed = lane.changedAt ?: return 0L
        return (if (lane.effective == 0) minGapMs else minPressMs) - (nowMs - changed)
    }

    /** Project onto the real current axes; only queued digital components are overridden. */
    fun axis(index: Int, raw: Float): Float {
        require(index in 0..3)
        val lane = lanes[index / 2]
        val shift = (index % 2) * 2
        return when ((lane.effective ushr shift) and 3) {
            1 -> -1f
            2 -> 1f
            else -> if ((lane.desired ushr shift) and 3 != 0) 0f else raw
        }
    }

    fun clear() {
        for (lane in lanes) {
            lane.desired = 0
            lane.effective = 0
            lane.changedAt = null
            lane.pending.clear()
        }
    }

    private fun observed(hint: Int, x: Float, y: Float): Int =
        (if (x == -1f && hint and 3 == 1) 1 else if (x == 1f && hint and 3 == 2) 2 else 0) or
            (if (y == -1f && hint and 12 == 4) 4 else if (y == 1f && hint and 12 == 8) 8 else 0)
}

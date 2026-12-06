package com.ambient.tv.games.library

import java.util.concurrent.locks.ReentrantLock

/**
 * Observe actual catalog ownership only when detailed diagnostics are requested.
 * Serialized and interruptible acquisitions are deliberately not named writer/reader:
 * a serialized operation may read, and optional maintenance may write interruptibly.
 * Nested ownership is counted once, and no diagnostic callback runs under the lock.
 */
internal class GameCatalogMeasuredLock(
    private val enabled: () -> Boolean,
    private val emit: (GameCatalogLockReport) -> Unit,
    private val nowNanos: () -> Long = System::nanoTime,
    private val reportEvery: Int = 64,
    private val reportAfterNanos: Long = 5_000_000_000L,
    private val minReportIntervalNanos: Long = 1_000_000_000L,
) : ReentrantLock() {
    private val serialized = Timing()
    private val interruptible = Timing()
    private var intervalStarted = 0L
    private var measured = false
    private var cancellable = false
    private var acquiredAt = 0L
    private var waitNanos = 0L

    init {
        require(reportEvery > 0 && reportAfterNanos > 0 && minReportIntervalNanos in 0..reportAfterNanos)
    }

    override fun lock() {
        if (isHeldByCurrentThread) {
            super.lock()
            return
        }
        val sample = enabled()
        val before = if (sample) nowNanos() else 0L
        super.lock()
        acquired(sample, false, before)
    }

    @Throws(InterruptedException::class)
    override fun lockInterruptibly() {
        if (isHeldByCurrentThread) {
            super.lockInterruptibly()
            return
        }
        val sample = enabled()
        val before = if (sample) nowNanos() else 0L
        super.lockInterruptibly()
        acquired(sample, true, before)
    }

    private fun acquired(sample: Boolean, interruptible: Boolean, before: Long) {
        measured = sample
        if (!sample) {
            // Do not mix reports across a disabled diagnostics interval.
            if (serialized.count != 0 || this.interruptible.count != 0) reset()
            return
        }
        cancellable = interruptible
        acquiredAt = nowNanos()
        waitNanos = (acquiredAt - before).coerceAtLeast(0L)
        if (serialized.count == 0 && this.interruptible.count == 0) intervalStarted = acquiredAt
    }

    override fun unlock() {
        if (holdCount != 1 || !measured) {
            super.unlock()
            return
        }
        var report: GameCatalogLockReport? = null
        try {
            val end = nowNanos()
            val timing = if (cancellable) interruptible else serialized
            timing.add(waitNanos, (end - acquiredAt).coerceAtLeast(0L))
            val interval = end - intervalStarted
            if ((serialized.count + interruptible.count >= reportEvery && interval >= minReportIntervalNanos) ||
                interval >= reportAfterNanos) {
                report = GameCatalogLockReport(serialized.snapshot(), interruptible.snapshot())
                reset()
            }
        } finally {
            measured = false
            super.unlock()
        }
        // Logging is optional and cannot change the completed catalog operation.
        report?.let { val _ = runCatching { emit(it) } }
    }

    private fun reset() {
        serialized.clear()
        interruptible.clear()
    }

    private class Timing {
        var count = 0
            private set
        private var waitTotal = 0L
        private var holdTotal = 0L
        private var waitMax = 0L
        private var holdMax = 0L
        private var waitOver16ms = 0
        private var holdOver16ms = 0

        fun add(wait: Long, hold: Long) {
            count++
            waitTotal += wait
            holdTotal += hold
            waitMax = maxOf(waitMax, wait)
            holdMax = maxOf(holdMax, hold)
            if (wait >= 16_000_000L) waitOver16ms++
            if (hold >= 16_000_000L) holdOver16ms++
        }

        fun snapshot() = GameCatalogLockTiming(count, waitTotal, holdTotal, waitMax, holdMax, waitOver16ms, holdOver16ms)

        fun clear() {
            count = 0
            waitTotal = 0
            holdTotal = 0
            waitMax = 0
            holdMax = 0
            waitOver16ms = 0
            holdOver16ms = 0
        }
    }
}

internal data class GameCatalogLockTiming(
    val count: Int,
    val waitTotalNs: Long,
    val holdTotalNs: Long,
    val waitMaxNs: Long,
    val holdMaxNs: Long,
    val waitOver16ms: Int,
    val holdOver16ms: Int,
) {
    fun logFields(prefix: String): String =
        "${prefix}_count=$count ${prefix}_wait_total_ns=$waitTotalNs ${prefix}_hold_total_ns=$holdTotalNs " +
            "${prefix}_wait_max_ns=$waitMaxNs ${prefix}_hold_max_ns=$holdMaxNs " +
            "${prefix}_wait_ge16ms=$waitOver16ms ${prefix}_hold_ge16ms=$holdOver16ms"
}

internal data class GameCatalogLockReport(
    val serialized: GameCatalogLockTiming,
    val interruptible: GameCatalogLockTiming,
) {
    fun logFields(): String = serialized.logFields("serialized") + " " + interruptible.logFields("interruptible")
}

package com.ambient.tv.games.library

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.withLock
import org.junit.Assert.*
import org.junit.Test

class GameCatalogMeasuredLockTest {
    @Test fun noClockOrReportsWhenDisabledAndNestedOwnershipCountedOnce() {
        var enabled = false
        var now = 0L
        var clockCalls = 0
        val reports = mutableListOf<GameCatalogLockReport>()
        val lock = GameCatalogMeasuredLock({ enabled }, reports::add, { clockCalls++; now }, reportEvery = 2, minReportIntervalNanos = 0)
        repeat(100) { lock.withLock { lock.withCatalogReadLock { now++ } } }
        assertEquals(0, clockCalls)
        assertTrue(reports.isEmpty())
        enabled = true
        lock.withLock {
            now += 20_000_000
            lock.withCatalogReadLock { now += 3_000_000 }
        }
        lock.withCatalogReadLock { now += 7_000_000 }
        val report = reports.single()
        assertEquals(GameCatalogLockTiming(1, 0, 23_000_000, 0, 23_000_000, 0, 1), report.serialized)
        assertEquals(GameCatalogLockTiming(1, 0, 7_000_000, 0, 7_000_000, 0, 0), report.interruptible)
    }

    @Test fun contendedReaderMeasuresWaitAndReportDoesNotOwnLock() {
        val clock = AtomicLong()
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val reports = mutableListOf<GameCatalogLockReport>()
        lateinit var lock: GameCatalogMeasuredLock
        lock = GameCatalogMeasuredLock({ true }, {
            assertFalse(lock.isHeldByCurrentThread)
            reports += it
        }, { clock.get() }, reportEvery = 2, minReportIntervalNanos = 0)
        lock.lock()
        val reader = Thread {
            started.countDown()
            lock.withCatalogReadLock { clock.addAndGet(7_000_000) }
            finished.countDown()
        }
        try {
            reader.start()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!lock.hasQueuedThread(reader) && System.nanoTime() < deadline) Thread.yield()
            assertTrue(lock.hasQueuedThread(reader))
            clock.set(21_000_000)
        } finally { lock.unlock() }
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        reader.join()
        assertEquals(21_000_000L, reports.single().interruptible.waitTotalNs)
        assertEquals(7_000_000L, reports.single().interruptible.holdTotalNs)
        assertEquals(1, reports.single().interruptible.waitOver16ms)
    }

    @Test fun frequentAcquisitionsAggregateWithoutLogFloodAndLowRateReportsAreEventDriven() {
        var clock = 0L
        val reports = mutableListOf<GameCatalogLockReport>()
        val lock = GameCatalogMeasuredLock({ true }, { reports.add(it) }, { clock },
            reportEvery = 2, reportAfterNanos = 5_000, minReportIntervalNanos = 1_000)
        repeat(1_000) { lock.withLock { clock++ } }
        assertEquals(1, reports.size)
        assertEquals(1_000, reports.single().serialized.count)
        lock.withCatalogReadLock { clock += 5_000 }
        assertEquals(2, reports.size)
        assertEquals(1, reports.last().interruptible.count)
    }

    @Test fun disabledIntervalClearsPartialReportAndCallbackFailureDoesNotLeakOwnership() {
        var enabled = true
        var clock = 0L
        val reports = mutableListOf<GameCatalogLockReport>()
        val lock = GameCatalogMeasuredLock({ enabled }, {
            reports += it
            error("diagnostic writer failed")
        }, { clock }, reportEvery = 2, minReportIntervalNanos = 0)
        lock.withLock { clock++ }
        enabled = false
        lock.withLock { clock++ }
        enabled = true
        lock.withLock { clock++ }
        assertTrue(reports.isEmpty())
        lock.withCatalogReadLock { clock++ }
        assertEquals(1, reports.single().serialized.count)
        assertEquals(1, reports.single().interruptible.count)
        assertFalse(lock.isLocked)
    }
}

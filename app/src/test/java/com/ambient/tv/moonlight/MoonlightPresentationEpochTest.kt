package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightPresentationEpochTest {
    @Test fun delayedCallbackCannotChangeReplacementEpoch() {
        val old = MoonlightPresentationEpoch()
        val replacement = MoonlightPresentationEpoch()
        old.record(990_000L, 1_000_000_000L)
        replacement.record(1_980_000L, 2_000_000_000L)
        old.record(2_050_000L, 2_060_000_000L)
        assertEquals(2L, old.snapshot().callbacks)
        assertEquals(1L, replacement.snapshot().callbacks)
        assertEquals(2_000_000_000L, replacement.snapshot().sampledAt)
        assertEquals(20_000L, replacement.snapshot().delayUs)
    }

    @Test fun concurrentCallbacksPreserveEveryCount() {
        val epoch = MoonlightPresentationEpoch()
        val workers = List(8) {
            Thread { repeat(10_000) { epoch.record(990_000L, 1_000_000_000L) } }
        }
        workers.forEach { it.start() }
        workers.forEach { it.join() }
        assertEquals(MoonlightPresentationEpoch.Snapshot(80_000L, 1_000_000_000L, 10_000L),
            epoch.snapshot())
    }

    @Test fun invalidOrOutOfOrderCallbackCountsButDoesNotOverwriteTiming() {
        val epoch = MoonlightPresentationEpoch()
        epoch.record(990_000L, 1_000_000_000L)
        epoch.record(1_100_000L, 1_050_000_000L)
        epoch.record(900_000L, 950_000_000L)
        assertEquals(3L, epoch.snapshot().callbacks)
        assertEquals(1_000_000_000L, epoch.snapshot().sampledAt)
        assertEquals(10_000L, epoch.snapshot().delayUs)
        epoch.record(1_180_000L, 1_200_000_000L)
        assertEquals(12_500L, epoch.snapshot().delayUs)
    }

    @Test fun snapshotsAreImmutableAndTimingResetsOnlyAfterLongGap() {
        val epoch = MoonlightPresentationEpoch()
        epoch.record(990_000L, 1_000_000_000L)
        val first = epoch.snapshot()
        epoch.record(1_029_999L, 1_049_999_000L)
        assertEquals(MoonlightPresentationEpoch.Snapshot(2, 1_000_000_000L, 10_000L), epoch.snapshot())
        epoch.record(1_030_000L, 1_050_000_000L)
        assertEquals(MoonlightPresentationEpoch.Snapshot(3, 1_050_000_000L, 12_500L), epoch.snapshot())
        epoch.record(2_020_000L, 2_050_000_000L)
        assertEquals(16_875L, epoch.snapshot().delayUs)
        epoch.record(3_020_001L, 3_050_001_000L)
        assertEquals(30_000L, epoch.snapshot().delayUs)
        assertEquals(MoonlightPresentationEpoch.Snapshot(1, 1_000_000_000L, 10_000L), first)
    }

    @Test fun concurrentReaderNeverSeesPartiallyPublishedTiming() {
        val epoch = MoonlightPresentationEpoch()
        val start = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(4)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val reader = Thread {
            try {
                start.await()
                var previous = 0L
                do {
                    val sample = epoch.snapshot()
                    assertTrue(sample.callbacks >= previous)
                    if (sample.callbacks > 0) {
                        assertEquals(1_000_000_000L, sample.sampledAt)
                        assertEquals(10_000L, sample.delayUs)
                    }
                    previous = sample.callbacks
                } while (done.count > 0)
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        val writers = List(4) {
            Thread {
                try {
                    start.await()
                    repeat(10_000) { epoch.record(990_000L, 1_000_000_000L) }
                } finally {
                    done.countDown()
                }
            }
        }
        reader.start()
        writers.forEach { it.start() }
        start.countDown()
        writers.forEach { it.join() }
        reader.join()
        failure.get()?.let { throw it }
        assertEquals(40_000L, epoch.snapshot().callbacks)
    }
}

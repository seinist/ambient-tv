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
}

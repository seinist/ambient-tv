package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class MpvResidentVideoWatchTest {
    private val second = 1_000_000_000L

    @Test fun queueAndClocksNeverShareElapsedTime() {
        val watch = MpvResidentVideoWatch()
        assertFalse(watch.observeQueue(0, 10.0))
        assertFalse(watch.observeQueue(9 * second, 10.0))
        assertFalse(watch.observeClocks(10 * second, 1.0, 5.0))
        assertFalse(watch.observeClocks(14 * second, 1.0, 9.0))
        assertTrue(watch.observeClocks(15 * second, 1.0, 10.0))
        assertFalse(watch.observeQueue(16 * second, 10.0))
        assertFalse(watch.observeQueue(25 * second, 10.0))
        assertTrue(watch.observeQueue(26 * second, 10.0))
    }

    @Test fun missingEvidenceAndCounterOrClockResetRestartProgress() {
        val watch = MpvResidentVideoWatch()
        assertFalse(watch.observeQueue(0, 10.0))
        assertFalse(watch.observeClocks(9 * second, Double.NaN, 1.0))
        assertFalse(watch.observeQueue(10 * second, 10.0))
        assertFalse(watch.observeQueue(19 * second, 1.0))
        assertFalse(watch.observeQueue(28 * second, 1.0))
        assertTrue(watch.observeQueue(29 * second, 1.0))
        assertFalse(watch.observeClocks(30 * second, 1.0, 10.0))
        assertFalse(watch.observeClocks(34 * second, 1.0, 14.0))
        assertFalse(watch.observeClocks(35 * second, 1.0, 12.0))
        assertFalse(watch.observeClocks(39 * second, 1.0, 16.0))
        assertTrue(watch.observeClocks(40 * second, 1.0, 17.0))
        assertFalse(watch.observeClocks(41 * second, 2.0, 18.0))
    }

    @Test fun missingVideoIsIndependentAndResetClearsAllEvidence() {
        val watch = MpvResidentVideoWatch()
        assertFalse(watch.observeMissing(0, true))
        assertFalse(watch.observeQueue(0, 1.0))
        assertTrue(watch.observeMissing(5 * second, true))
        assertFalse(watch.observeMissing(6 * second, false))
        assertFalse(watch.observeMissing(7 * second, true))
        assertTrue(watch.observeQueue(10 * second, 1.0))
        watch.reset()
        assertFalse(watch.observeMissing(12 * second, true))
        assertFalse(watch.observeQueue(12 * second, 1.0))
    }

    @Test fun repeatedModeChangesNeverQualifyAStall() {
        val watch = MpvResidentVideoWatch()
        for (i in 0 until 10_000) {
            val now = i * 20 * second
            when (i % 4) {
                0 -> assertFalse(watch.observeQueue(now, 1.0))
                1 -> assertFalse(watch.observeClocks(now, 1.0, i.toDouble()))
                2 -> assertFalse(watch.observeQueue(now, 1.0))
                else -> assertFalse(watch.observeClocks(now, Double.NaN, Double.NaN))
            }
        }
        watch.reset()
        assertFalse(watch.observeQueue(20 * second, 1.0))
        assertFalse(watch.observeQueue(0, 1.0))
        assertTrue(watch.observeQueue(10 * second, 1.0))
    }
}

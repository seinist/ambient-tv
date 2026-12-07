package com.ambient.tv.moonlight

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MoonlightMotionTimersTest {
    private val gyro = 0 to 2.toByte()
    private val accel = 0 to 1.toByte()
    private val other = 1 to 2.toByte()

    @Test fun onlyOneDeadlineUntilWorkerConsumesIt() = runTest {
        val timers = MoonlightMotionTimers()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val elapsed = mutableListOf<Job>()
        assertTrue(timers.startIfAbsent(gyro, this, dispatcher, 10) { elapsed += it })
        assertFalse(timers.startIfAbsent(gyro, this, dispatcher, 1) { error("duplicate") })
        advanceTimeBy(10)
        runCurrent()
        assertEquals(1, elapsed.size)
        assertFalse(timers.startIfAbsent(gyro, this, dispatcher, 1) { error("already queued") })
        assertTrue(timers.consume(gyro, elapsed.single()))
        assertFalse(timers.consume(gyro, elapsed.single()))
        assertTrue(timers.startIfAbsent(gyro, this, dispatcher, 1) { elapsed += it })
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, elapsed.size)
        timers.clear()
    }

    @Test fun resetsCancelSleepingJobsAndRejectPreviouslyQueuedIdentity() = runTest {
        val timers = MoonlightMotionTimers()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val elapsed = mutableListOf<Job>()
        timers.startIfAbsent(gyro, this, dispatcher, 1000) { error("cancelled delay woke") }
        runCurrent()
        timers.cancel(gyro)
        timers.startIfAbsent(gyro, this, dispatcher, 1) { elapsed += it }
        advanceTimeBy(1)
        runCurrent()
        val stale = elapsed.single()
        timers.cancel(gyro)
        timers.startIfAbsent(gyro, this, dispatcher, 10) { elapsed += it }
        assertFalse(timers.isCurrent(gyro, stale))
        assertFalse(timers.consume(gyro, stale))
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(2, elapsed.size)
        assertTrue(timers.consume(gyro, elapsed.last()))
    }

    @Test fun portRetirementLeavesOtherPortsIntactAndStopCancelsAll() = runTest {
        val timers = MoonlightMotionTimers()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val elapsed = mutableListOf<Job>()
        timers.startIfAbsent(gyro, this, dispatcher, 100) { error("retired gyro") }
        timers.startIfAbsent(accel, this, dispatcher, 100) { error("retired accel") }
        timers.startIfAbsent(other, this, dispatcher, 100) { elapsed += it }
        runCurrent()
        timers.cancelPort(0)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, elapsed.size)
        assertTrue(timers.consume(other, elapsed.single()))
        timers.startIfAbsent(other, this, dispatcher, 1000) { error("stopped session") }
        runCurrent()
        timers.clear()
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1, elapsed.size)
    }

    @Test fun delayedDispatchCannotEnterReplacementSessionMailbox() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val oldTimers = MoonlightMotionTimers()
        val oldMailbox = MoonlightInputMailbox()
        val replacement = MoonlightInputMailbox()
        var elapsed: Job? = null
        oldTimers.startIfAbsent(gyro, this, dispatcher, 10) { elapsed = it }
        advanceTimeBy(10)
        runCurrent()
        val callback = checkNotNull(elapsed)
        assertTrue(oldTimers.isCurrent(gyro, callback))
        // Retire after the timer's first identity check but before its offer.
        oldTimers.clear()
        oldMailbox.close()
        assertEquals(MoonlightInputMailbox.Offer.CLOSED, oldMailbox.offer(null) {
            error("retired callback executed")
        })
        assertFalse(oldTimers.consume(gyro, callback))
        assertEquals(0, replacement.depth())
        assertNull(replacement.take())
    }
}

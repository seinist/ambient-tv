package com.ambient.tv.ui.player.backend

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.*
import org.junit.Test

class BoundedNativeOperationTest {
    @Test fun resultAndExceptionArePropagated() {
        assertEquals(7, boundedNativeOperation(1000L) { 7 })
        val failure = IllegalStateException("driver")
        val caught = runCatching { boundedNativeOperation(1000L) { throw failure } }.exceptionOrNull()
        assertSame(failure, caught)
    }

    @Test fun timeoutDoesNotInterruptOrCancelNativeOwner() {
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val interrupted = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            val failure = runCatching {
                boundedNativeOperation(25L) {
                    try { release.await() }
                    catch (_: InterruptedException) { interrupted.set(true) }
                    finally { finished.countDown() }
                }
            }.exceptionOrNull()
            assertTrue(failure is TimeoutException)
            assertFalse(finished.await(25, TimeUnit.MILLISECONDS))
            release.countDown()
            assertTrue(finished.await(2, TimeUnit.SECONDS))
            assertFalse(interrupted.get())
        } finally { release.countDown() }
    }
    @Test fun recoverableDeadlineWaitsForActualCompletionAndDoesNotInterrupt() {
        val release = CountDownLatch(1)
        val overdue = CountDownLatch(1)
        val gate = AudioOutputReleaseGate()
        val lease = gate.beginRelease(recoverableRetirement = true)
        val waiter = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val result = waiter.submit<Int> {
                awaitRecoverableNativeOperation(20L, {
                    gate.markOverdue(lease)
                    overdue.countDown()
                }) { release.await(); 7 }.also { lease.complete(Unit) }
            }
            assertTrue(overdue.await(2, TimeUnit.SECONDS))
            assertFalse(result.isDone)
            assertTrue(gate.snapshot().blocked)
            release.countDown()
            assertEquals(7, result.get(2, TimeUnit.SECONDS))
            assertFalse(gate.snapshot().blocked)
            assertTrue(gate.snapshot().isDone)
        } finally { release.countDown(); waiter.shutdownNow() }
    }

    @Test fun lateNativeFailureIsStillPropagated() {
        val release = CountDownLatch(1)
        val overdue = CountDownLatch(1)
        val expected = IllegalStateException("native failure")
        val waiter = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val result = waiter.submit<Throwable?> {
                runCatching { awaitRecoverableNativeOperation(20L, { overdue.countDown() }) {
                    release.await(); throw expected
                } }.exceptionOrNull()
            }
            assertTrue(overdue.await(2, TimeUnit.SECONDS))
            release.countDown()
            assertSame(expected, result.get(2, TimeUnit.SECONDS))
        } finally { release.countDown(); waiter.shutdownNow() }
    }
}

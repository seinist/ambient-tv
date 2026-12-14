package com.ambient.tv.moonlight

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MoonlightOwnerIdleTest {
    @Test fun idleAndConfirmedTeardownWakeWithoutPolling() = runTest {
        val busy = MutableStateFlow(false)
        assertTrue(awaitMoonlightOwnerIdle(busy, 5000))
        busy.value = true
        val waiter = async { awaitMoonlightOwnerIdle(busy, 5000) }
        runCurrent()
        assertFalse(waiter.isCompleted)
        advanceTimeBy(123)
        busy.value = false
        runCurrent()
        assertTrue(waiter.await())
        assertEquals(123L, testScheduler.currentTime)
        assertEquals(0, busy.subscriptionCount.value)
    }

    @Test fun failedTeardownKeepsWaiterUntilOriginalDeadline() = runTest {
        val busy = MutableStateFlow(true)
        val waiter = async { awaitMoonlightOwnerIdle(busy, 5000) }
        runCurrent()
        advanceTimeBy(4999)
        assertFalse(waiter.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(waiter.await())
        assertTrue(busy.value)
        assertEquals(0, busy.subscriptionCount.value)
    }

    @Test fun cancelledSurfaceWaitRemovesSubscriptionAndDoesNotConsumeRelease() = runTest {
        val busy = MutableStateFlow(true)
        val obsolete = async { awaitMoonlightOwnerIdle(busy, 20_000) }
        val replacement = async { awaitMoonlightOwnerIdle(busy, 20_000) }
        runCurrent()
        assertEquals(2, busy.subscriptionCount.value)
        obsolete.cancelAndJoin()
        assertEquals(1, busy.subscriptionCount.value)
        busy.value = false
        runCurrent()
        assertTrue(replacement.await())
        assertEquals(0, busy.subscriptionCount.value)
    }

    @Test fun replacementBeforeWaiterResumesStillOwnsNativeResources() = runTest {
        val busy = MutableStateFlow(true)
        val waiter = async { awaitMoonlightOwnerIdle(busy, 5000) }
        runCurrent()
        busy.value = false
        busy.value = true
        runCurrent()
        assertFalse(waiter.isCompleted)
        busy.value = false
        runCurrent()
        assertTrue(waiter.await())
    }

    @Test fun cancelledCallerCannotUseTheImmediateIdleFastPath() = runTest {
        val busy = MutableStateFlow(false)
        var cancelled = false
        val waiter = launch {
            cancel()
            try {
                awaitMoonlightOwnerIdle(busy, 5000)
                error("cancelled caller returned idle")
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        waiter.join()
        assertTrue(cancelled)
    }
}

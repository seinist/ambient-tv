package com.ambient.tv.data.browse

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class OptionalBrowseWorkTest {
    @Test fun admissionWaitsForSourceAndIdleAndRejectsRetiredScope() = runBlocking {
        val state = MutableStateFlow(Triple(true, false, false))
        val changes = state.map { Unit }
        suspend fun admit(timeout: Long = 3_000) = awaitOptionalBrowseWindow(
            changes, { state.value.first }, { state.value.second }, { state.value.third },
            { state.first { it.third } }, timeout,
        )
        val pending = async { admit() }
        state.value = Triple(true, true, true)
        assertTrue(pending.await())
        state.value = Triple(false, true, true)
        assertFalse(admit())
        state.value = Triple(true, false, true)
        assertFalse(admit(20))
    }

    @Test fun successfulWorkDoesNotCancelItsTransport() = runBlocking {
        val active = MutableStateFlow(true)
        val closes = AtomicInteger()
        assertEquals(42, interruptOptionalBrowseWork(
            active.map { Unit }, { active.value }, { closes.incrementAndGet() },
        ) { 42 })
        assertEquals(0, closes.get())
    }

    @Test fun revokedBlockingResultStaysInvalidAfterReadmission() = runBlocking {
        val active = MutableStateFlow(true)
        val entered = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val closes = AtomicInteger()
        val pending = async {
            runCatching {
                interruptOptionalBrowseWork(
                    active.map { Unit }, { active.value }, { closes.incrementAndGet(); closed.countDown() },
                ) {
                    entered.complete(Unit)
                    check(resume.await(3, TimeUnit.SECONDS))
                    42
                }
            }
        }
        try {
            withTimeout(3_000) { entered.await() }
            active.value = false
            assertTrue(withContext(Dispatchers.IO) { closed.await(3, TimeUnit.SECONDS) })
            active.value = true
        } finally {
            resume.countDown()
        }
        assertTrue(pending.await().isFailure)
        assertEquals(1, closes.get())
    }

    @Test fun callerCancellationClosesBlockedTransport() = runBlocking {
        val active = MutableStateFlow(true)
        val started = CompletableDeferred<Unit>()
        val aborted = CountDownLatch(1)
        val closes = AtomicInteger()
        val pending = launch {
            interruptOptionalBrowseWork(
                active.map { Unit }, { active.value }, { closes.incrementAndGet(); aborted.countDown() },
            ) {
                started.complete(Unit)
                check(aborted.await(3, TimeUnit.SECONDS))
            }
        }
        withTimeout(3_000) { started.await() }
        pending.cancelAndJoin()
        assertEquals(0L, aborted.count)
        assertEquals(1, closes.get())
    }
}

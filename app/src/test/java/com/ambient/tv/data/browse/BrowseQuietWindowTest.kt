package com.ambient.tv.data.browse

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseQuietWindowTest {
    @Test fun quietStateReturnsWithoutWaiting() = runBlocking {
        val budget = BrowseQuietWindow { 1_000L }
        budget.await(160L, 500L)
        assertFalse(budget.recentlyInteracting(160L))
    }

    @Test fun inputExtendsTheQuietDeadline() {
        var clock = 1_000L
        val budget = BrowseQuietWindow { clock }
        budget.interact()
        clock += 159L
        assertTrue(budget.recentlyInteracting(160L))
        budget.interact()
        clock += 159L
        assertTrue(budget.recentlyInteracting(160L))
        clock++
        assertFalse(budget.recentlyInteracting(160L))
    }

    @Test fun scrollEventsWakeTheWaiterAndCancellationDoesNotPublish() = runBlocking {
        val budget = BrowseQuietWindow { 1_000L }
        budget.scrolling.incrementAndGet()
        budget.interact()
        var published = false
        val waiter = launch { budget.await(0L, 10_000L); published = true }
        yield()
        assertFalse(published)
        budget.scrolling.decrementAndGet()
        budget.interact()
        withTimeout(2_000L) { waiter.join() }
        assertTrue(published)

        budget.scrolling.incrementAndGet()
        budget.interact()
        published = false
        val cancelled = launch { budget.await(0L, 10_000L); published = true }
        yield()
        cancelled.cancelAndJoin()
        assertFalse(published)
    }

    @Test fun admissionReactsToExternalOwnershipAndLocalTransitions() = runBlocking {
        val budget = BrowseQuietWindow { 1_000L }
        val externalBusy = MutableStateFlow(true)
        val promoted = MutableStateFlow(false)
        var localBusy = true
        val entered = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        val waiter = launch {
            budget.awaitAdmission(0L, externalBusy, promoted, ready = {
                entered.complete(Unit)
                !localBusy && !externalBusy.value
            })
            done.complete(Unit)
        }
        withTimeout(2_000L) { entered.await() }
        assertFalse(done.isCompleted)
        externalBusy.value = false
        yield()
        assertFalse(done.isCompleted)
        localBusy = false
        budget.signal()
        withTimeout(2_000L) { waiter.join() }
        assertTrue(done.isCompleted)
    }

    @Test fun promotionInterruptsAnOtherwiseBlockedAdmission() = runBlocking {
        val budget = BrowseQuietWindow { 1_000L }
        val externalBusy = MutableStateFlow(true)
        val promoted = MutableStateFlow(false)
        val entered = CompletableDeferred<Unit>()
        val waiter = launch {
            budget.awaitAdmission(0L, externalBusy, promoted, ready = {
                entered.complete(Unit)
                false
            })
        }
        withTimeout(2_000L) { entered.await() }
        assertFalse(waiter.isCompleted)
        promoted.value = true
        withTimeout(2_000L) { waiter.join() }
        assertTrue(waiter.isCompleted)
    }

    @Test fun scrollPagingAwaitsEveryOwnerAndCanBeCancelled() = runBlocking {
        val budget = BrowseQuietWindow { 1_000L }
        repeat(2) { budget.scrolling.incrementAndGet(); budget.interact() }
        var published = false
        val waiter = launch { budget.awaitScrollIdle(); published = true }
        yield()
        assertFalse(published)
        budget.scrolling.decrementAndGet()
        budget.interact()
        yield()
        assertFalse(published)
        budget.scrolling.decrementAndGet()
        budget.interact()
        withTimeout(2_000L) { waiter.join() }
        assertTrue(published)

        budget.scrolling.incrementAndGet()
        budget.interact()
        published = false
        val cancelled = launch { budget.awaitScrollIdle(); published = true }
        yield()
        cancelled.cancelAndJoin()
        budget.scrolling.decrementAndGet()
        budget.interact()
        yield()
        assertFalse(published)
    }

    @Test fun supplementaryScanAdmissionIgnoresNavigationButWakesOnExhaustion() = runBlocking {
        val budget = BrowseQuietWindow { 1_000L }
        budget.scrolling.incrementAndGet()
        budget.interact()
        val busy = MutableStateFlow(false)
        val exhausted = MutableStateFlow(false)
        withTimeout(2_000L) {
            budget.awaitAdmission(0L, busy, exhausted, ready = { !busy.value },
                respectNavigation = false)
        }
        assertTrue(budget.recentlyInteracting(0L))
        busy.value = true
        val entered = CompletableDeferred<Unit>()
        val waiter = launch {
            budget.awaitAdmission(0L, busy, exhausted, ready = {
                entered.complete(Unit)
                !busy.value
            }, respectNavigation = false)
        }
        withTimeout(2_000L) { entered.await() }
        assertFalse(waiter.isCompleted)
        exhausted.value = true
        withTimeout(2_000L) { waiter.join() }
        assertTrue(busy.value)
    }

    @Test fun sustainedScrollCannotStarvePublication() = runBlocking {
        val budget = BrowseQuietWindow { 1_000L }
        budget.scrolling.incrementAndGet()
        budget.interact()
        withTimeout(2_000L) { budget.await(160L, 50L) }
        assertTrue(budget.recentlyInteracting(160L))
    }
}

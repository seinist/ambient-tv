package com.ambient.tv.data.browse

import kotlinx.coroutines.cancelAndJoin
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

    @Test fun sustainedScrollCannotStarvePublication() = runBlocking {
        val budget = BrowseQuietWindow { 1_000L }
        budget.scrolling.incrementAndGet()
        budget.interact()
        withTimeout(2_000L) { budget.await(160L, 50L) }
        assertTrue(budget.recentlyInteracting(160L))
    }
}

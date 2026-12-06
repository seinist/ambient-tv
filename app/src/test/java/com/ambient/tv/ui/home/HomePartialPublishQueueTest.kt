package com.ambient.tv.ui.home

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class HomePartialPublishQueueTest {
    @Test fun simultaneousRepliesArePublishedOnlyOnce() = runBlocking {
        var published = 0
        val queue = HomePartialPublishQueue(this, minIntervalMs = 60_000L) { published++ }
        repeat(200) { queue.request() }
        yield()
        assertEquals(1, published)

        repeat(200) { queue.request() }
        yield()
        assertEquals(1, published)
        queue.stop()
        assertEquals(1, published)
    }

    @Test fun cachedUpdatesAreConflatedDuringNavigationAndPublishedOnIdle() = runBlocking {
        val quiet = CompletableDeferred<Unit>()
        var published = 0
        val queue = HomePartialPublishQueue(this, minIntervalMs = 0L, awaitPublishWindow = { quiet.await() }) {
            published++
        }
        queue.request()
        yield()
        repeat(80) { queue.request() }
        yield()
        assertEquals("No background snapshot should rebuild the rows during D-pad travel", 0, published)
        quiet.complete(Unit)
        withTimeout(2_000) {
            while (published == 0) yield()
        }
        yield()
        assertEquals("Conflated provider updates should publish one latest snapshot", 1, published)
        queue.stop()
    }

    @Test fun stopCancelsPendingAdmission() = runBlocking {
        val quiet = CompletableDeferred<Unit>()
        var published = 0
        val queue = HomePartialPublishQueue(this, awaitPublishWindow = { quiet.await() }) { published++ }
        queue.request()
        yield()
        queue.stop()
        quiet.complete(Unit)
        yield()
        assertEquals(0, published)
    }

    @Test fun separateRepliesCanPublishAfterCooldown() = runBlocking {
        var published = 0
        val queue = HomePartialPublishQueue(this, minIntervalMs = 0L) { published++ }
        queue.request()
        yield()
        assertEquals(1, published)
        queue.request()
        yield()
        assertEquals(2, published)
        queue.stop()
    }
}

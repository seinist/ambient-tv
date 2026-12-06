package com.ambient.tv.ui.common

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class DeferredBrowsePublisherTest {
    @Test fun backgroundRowsConflateWhileNavigatingAndPublishTheNewestOnIdle() = runBlocking {
        var moving = true
        val quiet = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val published = mutableListOf<Int>()
        val queue = DeferredBrowsePublisher<Int>(this, deferWhile = { moving }, awaitPublishWindow = {
            entered.complete(Unit)
            quiet.await()
        }) { published += it }

        queue.submit(1)
        withTimeout(2_000L) { entered.await() }
        (2..60).forEach(queue::submit)
        assertEquals(emptyList<Int>(), published)
        moving = false
        quiet.complete(Unit)
        withTimeout(2_000L) { while (published.isEmpty()) yield() }
        yield()
        assertEquals(listOf(60), published)
        queue.cancelPending()
    }

    @Test fun immediateFirstResultInvalidatesOlderDeferredSnapshots() = runBlocking {
        var moving = true
        val quiet = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val published = mutableListOf<String>()
        val queue = DeferredBrowsePublisher<String>(this, deferWhile = { moving }, awaitPublishWindow = {
            entered.complete(Unit)
            quiet.await()
        }) { published += it }

        queue.submit("obsolete background response")
        withTimeout(2_000L) { entered.await() }
        moving = false
        queue.submit("first usable result")
        quiet.complete(Unit)
        yield()
        assertEquals(listOf("first usable result"), published)
        queue.cancelPending()
    }

    @Test fun navigationAwayCancelsAnyPendingPublication() = runBlocking {
        val quiet = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val published = mutableListOf<Int>()
        val queue = DeferredBrowsePublisher<Int>(this, deferWhile = { true }, awaitPublishWindow = {
            entered.complete(Unit)
            quiet.await()
        }) { published += it }

        queue.submit(1)
        withTimeout(2_000L) { entered.await() }
        queue.cancelPending()
        quiet.complete(Unit)
        yield()
        assertEquals(emptyList<Int>(), published)
    }

    @Test fun newSubmissionDuringDeliveryGetsItsOwnAdmission() = runBlocking {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val published = mutableListOf<Int>()
        var attempts = 0
        lateinit var queue: DeferredBrowsePublisher<Int>
        queue = DeferredBrowsePublisher(this, deferWhile = { true }, awaitPublishWindow = {
            if (++attempts == 1) first.await() else second.await()
        }) {
            published += it
            if (it == 1) queue.submit(2)
        }
        queue.submit(1)
        first.complete(Unit)
        withTimeout(2_000L) { while (attempts < 2) yield() }
        assertEquals(listOf(1), published)
        second.complete(Unit)
        withTimeout(2_000L) { while (published.size < 2) yield() }
        assertEquals(listOf(1, 2), published)
        queue.cancelPending()
    }
}

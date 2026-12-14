package com.ambient.tv.tvheadend.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class TvheadendChannelGridPreviewTest {
    private data class Owner(val scope: String, val generation: Long, val epoch: Long)

    @Test fun earlyAndLateObserversShareOnlyTheActiveGrid() = runBlocking {
        withTimeout(5_000) {
            val preview = TvheadendChannelGridPreview<Owner, List<String>>()
            val owner = Owner("source-a", 1, 1)
            val rows = listOf("one", "two")
            val early = async(start = CoroutineStart.UNDISPATCHED) { preview.await { it == owner } }
            assertFalse(early.isCompleted)
            val first = preview.publish(owner, rows)
            assertSame(first, early.await())
            assertSame(rows, preview.await { it == owner }.value)
            preview.retire(first)
            assertFalse(preview.isCurrent(first))
            val after = async(start = CoroutineStart.UNDISPATCHED) { preview.await { it == owner } }
            assertFalse(after.isCompleted)
            after.cancelAndJoin()
            assertTrue(after.isCancelled)
        }
    }

    @Test fun obsoleteOwnersAndRetirementCannotDisturbReplacement() = runBlocking {
        withTimeout(5_000) {
            val preview = TvheadendChannelGridPreview<Owner, List<String>>()
            val oldOwner = Owner("source-a", 1, 1)
            val newOwner = Owner("source-a", 2, 2)
            val old = preview.publish(oldOwner, listOf("old"))
            val new = async(start = CoroutineStart.UNDISPATCHED) { preview.await { it == newOwner } }
            val other = async(start = CoroutineStart.UNDISPATCHED) { preview.await { it.scope == "source-b" } }
            assertFalse(new.isCompleted)
            assertFalse(other.isCompleted)
            val replacement = preview.publish(newOwner, listOf("new"))
            preview.retire(old)
            assertSame(replacement, new.await())
            assertTrue(preview.isCurrent(replacement))
            assertFalse(other.isCompleted)
            other.cancelAndJoin()
            preview.retire(replacement)
            assertFalse(preview.isCurrent(replacement))
        }
    }

    @Test fun waitingLiveViewCanShowHomeGridWhileFinalMetadataIsBlocked() = runBlocking {
        withTimeout(5_000) {
            val preview = TvheadendChannelGridPreview<Owner, List<String>>()
            val owner = Owner("source-a", 1, 1)
            val mutex = Mutex()
            val ready = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var calls = 0
            var cached: List<String>? = null
            val home = async {
                mutex.withLock {
                    calls++
                    val ticket = preview.publish(owner, listOf("one"))
                    try {
                        ready.complete(Unit)
                        release.await()
                        listOf("one-enriched").also { cached = it }
                    } finally {
                        preview.retire(ticket)
                    }
                }
            }
            ready.await()
            val displayed = CompletableDeferred<List<String>>()
            val live = async {
                coroutineScope {
                    val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                        val ticket = preview.await { it == owner }
                        if (preview.isCurrent(ticket)) displayed.complete(ticket.value)
                    }
                    try {
                        mutex.withLock { checkNotNull(cached) }
                    } finally {
                        observer.cancel()
                    }
                }
            }
            assertEquals(listOf("one"), displayed.await())
            assertFalse(live.isCompleted)
            assertEquals(1, calls)
            release.complete(Unit)
            assertSame(home.await(), live.await())
            assertEquals(1, calls)
        }
    }
}

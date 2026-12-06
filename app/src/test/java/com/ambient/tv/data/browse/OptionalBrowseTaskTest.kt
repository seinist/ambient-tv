package com.ambient.tv.data.browse

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class OptionalBrowseTaskTest {
    @Test fun revocationCancelsOnlyTheOptionalChildAndAllowsASeparateRetry() = runBlocking {
        val active = MutableStateFlow(true)
        val entered = CompletableDeferred<Unit>()
        val retired = CompletableDeferred<Unit>()
        suspend fun <T> admitted(block: suspend () -> T): T =
            runOptionalBrowseTask({ cancel, work ->
                interruptOptionalBrowseWork(active.map { Unit }, { active.value }, cancel, work)
            }, block)
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching {
                admitted {
                    try {
                        entered.complete(Unit)
                        awaitCancellation()
                    } finally { retired.complete(Unit) }
                }
            }
        }
        withTimeout(2_000) { entered.await() }
        active.value = false
        assertTrue(withTimeout(2_000) { result.await() }.exceptionOrNull() is OptionalBrowseRevoked)
        assertTrue(retired.isCompleted)
        active.value = true
        assertEquals(42, admitted { 42 })
    }

    @Test fun revokedOptionalConsumerCannotCancelAJoinedVisibleFlight() = runBlocking {
        val scheduler = BrowseLoadScheduler(maxConcurrent = 2)
        val admission = MutableStateFlow(true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val optional = async {
            runCatching {
                runOptionalBrowseTask({ cancel, work ->
                    interruptOptionalBrowseWork(admission.map { Unit }, { admission.value }, cancel, work)
                }) {
                    scheduler.load("shared", BrowseLoadPriority.BACKGROUND) {
                        entered.complete(Unit)
                        release.await()
                        "shared result"
                    }
                }
            }
        }
        withTimeout(2_000) { entered.await() }
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load<String>("shared", BrowseLoadPriority.VISIBLE) { error("duplicate flight") }
        }
        try {
            admission.value = false
            assertTrue(withTimeout(2_000) { optional.await() }.exceptionOrNull() is OptionalBrowseRevoked)
            assertFalse(visible.isCompleted)
            release.complete(Unit)
            assertEquals("shared result", withTimeout(2_000) { visible.await() })
            assertEquals(0, scheduler.inFlightCount)
        } finally {
            release.complete(Unit)
        }
    }

    @Test fun failureIsNotMistakenForRevocationAndCallerCancellationPropagates() = runBlocking {
        val active = MutableStateFlow(true)
        suspend fun <T> admitted(block: suspend () -> T): T =
            runOptionalBrowseTask({ cancel, work ->
                interruptOptionalBrowseWork(active.map { Unit }, { active.value }, cancel, work)
            }, block)
        val failure = IllegalArgumentException("bad signed metadata")
        val error = runCatching { admitted { throw failure } }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(failure.message, error?.message)
        val entered = CompletableDeferred<Unit>()
        val retired = CompletableDeferred<Unit>()
        val caller = async {
            admitted {
                try { entered.complete(Unit); awaitCancellation() }
                finally { retired.complete(Unit) }
            }
        }
        withTimeout(2_000) { entered.await() }
        caller.cancelAndJoin()
        assertTrue(caller.isCancelled)
        assertTrue(retired.isCompleted)
    }
}

package com.ambient.tv.tvheadend.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class TvheadendGuideFetchGateTest {
    @Test fun foregroundPreemptsIdleWithoutCancellingItsParent() = runBlocking {
        withTimeout(5_000) {
            val gate = TvheadendGuideFetchGate()
            val entered = CompletableDeferred<Unit>()
            val retired = CompletableDeferred<Unit>()
            val idle = async {
                gate.idle<Int> {
                    entered.complete(Unit)
                    try { awaitCancellation() } finally { retired.complete(Unit) }
                }
            }
            entered.await()
            assertEquals(42, gate.visible { retired.await(); 42 })
            assertNull(idle.await())
            assertEquals(7, gate.idle { 7 })
        }
    }

    @Test fun queuedVisibleReadsKeepIdleWorkOutAndCancellationReleasesAdmission() = runBlocking {
        withTimeout(5_000) {
            val gate = TvheadendGuideFetchGate()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val foreground = async { gate.visible { entered.complete(Unit); release.await(); 1 } }
            entered.await()
            val next = async { gate.visible { 2 } }
            assertNull(gate.idle<Int> { error("Idle must not run while visible work is active") })
            foreground.cancelAndJoin()
            assertEquals(2, next.await())
            assertEquals(3, gate.idle { 3 })
        }
    }

    @Test fun outerCancellationAndRealIdleFailureAreNotSwallowed() = runBlocking {
        withTimeout(5_000) {
            val gate = TvheadendGuideFetchGate()
            val entered = CompletableDeferred<Unit>()
            val idle = async { gate.idle<Int> { entered.complete(Unit); awaitCancellation() } }
            entered.await()
            idle.cancelAndJoin()
            assertTrue(idle.isCancelled)
            val failure = runCatching { gate.idle<Int> { error("transport") } }.exceptionOrNull()
            assertEquals("transport", failure?.message)
            assertEquals(9, gate.visible { 9 })
        }
    }
}

package com.ambient.tv.ui.games

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class GameLaunchSerialTest {
    @Test fun cancellingQueuedReplacementDoesNotOvertakeActualOwner() = runBlocking {
        withTimeout(5000) {
            val serial = GameLaunchSerial()
            val cleanupStarted = CompletableDeferred<Unit>()
            val allowCleanup = CompletableDeferred<Unit>()
            val calls = mutableListOf<String>()
            val first = launch(start = CoroutineStart.UNDISPATCHED) {
                serial.run {
                    calls.add("first")
                    try { awaitCancellation() } finally {
                        withContext(NonCancellable) {
                            cleanupStarted.complete(Unit)
                            allowCleanup.await()
                            calls.add("first-cleaned")
                        }
                    }
                }
            }
            try {
                first.cancel()
                cleanupStarted.await()
                val second = launch(start = CoroutineStart.UNDISPATCHED) { serial.run { calls.add("second") } }
                second.cancelAndJoin()
                val third = launch(start = CoroutineStart.UNDISPATCHED) { serial.run { calls.add("third") } }
                assertSame(first, serial.active)
                assertEquals(listOf("first"), calls)
                allowCleanup.complete(Unit)
                first.join()
                third.join()
                assertEquals(listOf("first", "first-cleaned", "third"), calls)
                assertNull(serial.active)
            } finally { allowCleanup.complete(Unit) }
        }
    }

    @Test fun failedOperationReleasesOwnershipAndAllowsNextRequest() = runBlocking {
        val serial = GameLaunchSerial()
        val failure = IllegalStateException("preparation failed")
        val caught = runCatching { serial.run { throw failure } }.exceptionOrNull()
        assertSame(failure, caught)
        assertNull(serial.active)
        var ran = false
        serial.run { ran = true }
        assertEquals(true, ran)
        assertNull(serial.active)
    }
}

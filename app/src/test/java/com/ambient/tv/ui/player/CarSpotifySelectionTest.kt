package com.ambient.tv.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarSpotifySelectionTest {
    @Test fun completedOperationWithoutCallbackReturnsFailure() = runBlocking {
        val operation = Job().apply { complete() }
        val result = CompletableDeferred<Boolean>()
        assertFalse(withTimeout(1_000) { awaitCarSpotifyStart(operation, result) })
    }

    @Test fun cancellationWithoutCallbackUnblocksSelection() = runBlocking {
        supervisorScope {
            val operation = Job()
            val result = CompletableDeferred<Boolean>()
            val awaiting = async { awaitCarSpotifyStart(operation, result) }
            operation.cancel(CancellationException("authorization retired"))
            val failure = runCatching { withTimeout(1_000) { awaiting.await() } }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertFalse(failure is kotlinx.coroutines.TimeoutCancellationException)
        }
    }

    @Test fun callerCancellationCancelsOnlyItsRepositoryOperation() = runBlocking {
        supervisorScope {
            val operation = Job()
            val other = Job()
            val result = CompletableDeferred<Boolean>()
            val entered = CompletableDeferred<Unit>()
            val awaiting = async {
                entered.complete(Unit)
                awaitCarSpotifyStart(operation, result)
            }
            entered.await()
            awaiting.cancel()
            awaiting.join()
            assertTrue(operation.isCancelled)
            assertTrue(other.isActive)
            other.cancel()
        }
    }

    @Test fun readyCallbackCannotConfirmAnAlreadyCancelledCaller() = runBlocking {
        val operation = Job()
        val result = CompletableDeferred(true)
        var published = false
        var cancelled = false
        val caller = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            try {
                published = awaitCarSpotifyStart(operation, result)
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        caller.join()
        assertFalse(published)
        assertTrue(cancelled)
        assertTrue(operation.isCancelled)
    }

    @Test fun unexpectedOperationFailureIsNotLostWithoutCallback() = runBlocking {
        val operation = Job()
        val result = CompletableDeferred<Boolean>()
        val expected = IllegalStateException("test failure")
        operation.completeExceptionally(expected)
        val actual = runCatching { awaitCarSpotifyStart(operation, result) }.exceptionOrNull()
        assertTrue(actual is IllegalStateException)
        org.junit.Assert.assertEquals(expected.message, actual?.message)
        // The operation failure must survive coroutine stacktrace recovery, not
        // necessarily preserve reference equality of the outer throwable.
        assertTrue(actual === expected || actual?.cause === expected)
    }

    @Test fun reportedSuccessAndFailureRemainAuthoritative() = runBlocking {
        for (success in listOf(true, false)) {
            val operation = Job()
            val result = CompletableDeferred<Boolean>()
            result.complete(success)
            operation.complete()
            org.junit.Assert.assertEquals(success, awaitCarSpotifyStart(operation, result))
        }
    }

    @Test fun restoreBeforeCancelPreventsReentrantWaiterFromConsumingRollback() = runBlocking {
        val selection = CarSpotifySelection()
        val previous = selection.begin(0L)
        selection.confirm(previous)
        val start = selection.begin(0L)
        val operation = Job()
        var waiterRestored = false
        val waiter = launch(Dispatchers.Unconfined) {
            try {
                awaitCarSpotifyStart(operation, CompletableDeferred())
            } catch (_: CancellationException) {
                waiterRestored = selection.rollbackFailed(start)
            }
        }
        // The actual service restores synchronously before cancelling the repository job.
        val restored = selection.rollbackFailed(start)
        operation.cancel()
        waiter.join()
        assertTrue(restored)
        assertFalse(waiterRestored)
        assertTrue(selection.active)
    }

    @Test fun pendingCleanupNeverCommandsARetiredAccountAndExplicitStopIsNotPause() {
        for (current in listOf(false, true)) {
            for (requestedStop in listOf(false, true)) {
                for (previous in listOf(false, true)) {
                    var stops = 0
                    var pauses = 0
                    val cleaned = cleanupPendingCarSpotify(requestedStop, previous,
                        withCurrentOwner = { action -> if (current) { action(); true } else false },
                        stop = { stops++ }, pause = { pauses++ })
                    org.junit.Assert.assertEquals(current, cleaned)
                    org.junit.Assert.assertEquals(if (current && (requestedStop || !previous)) 1 else 0, stops)
                    org.junit.Assert.assertEquals(if (current && !requestedStop && previous) 1 else 0, pauses)
                }
            }
        }
    }

    @Test fun directFutureCancellationAndExplicitCancellationCannotBothCleanUpAStart() = runBlocking {
        for (explicit in listOf(false, true)) {
            for (currentOwner in listOf(false, true)) {
                val selection = CarSpotifySelection()
                val request = selection.begin(0L)
                val operation = Job()
                var commands = 0
                fun rollbackAndClean() {
                    if (selection.rollbackFailed(request)) {
                        cleanupPendingCarSpotify(stopRequested = false, previouslyConfirmed = request.previousActive,
                            withCurrentOwner = { action -> if (currentOwner) { action(); true } else false },
                            stop = { commands++ }, pause = { commands++ })
                    }
                }
                val waiter = launch(Dispatchers.Unconfined) {
                    try {
                        awaitCarSpotifyStart(operation, CompletableDeferred())
                    } catch (_: CancellationException) {
                        rollbackAndClean()
                    }
                }
                if (explicit) {
                    rollbackAndClean()
                    operation.cancel()
                } else waiter.cancel()
                waiter.join()
                org.junit.Assert.assertEquals(if (currentOwner) 1 else 0, commands)
                assertFalse(selection.active)
                assertTrue(operation.isCancelled)
                assertFalse(selection.rollbackFailed(request))
            }
        }
    }

    @Test fun confirmedOwnerCannotControlReplacementAccountAndSameAccountFailureRestoresIt() {
        val selection = CarSpotifySelection()
        val first = selection.begin(10L)
        selection.confirm(first)
        assertTrue(selection.ownsAccount(10L, true))
        assertFalse(selection.ownsAccount(11L, true))
        assertFalse(selection.ownsAccount(10L, false))
        val retry = selection.begin(10L)
        assertTrue(retry.previousActive)
        assertTrue(selection.rollbackFailed(retry))
        assertTrue(selection.ownsAccount(10L, true))
        val replacement = selection.begin(11L)
        assertFalse(replacement.previousActive)
        assertFalse(selection.ownsAccount(10L, true))
        assertTrue(selection.rollbackFailed(replacement))
        assertFalse(selection.active)
    }

    @Test fun retiredAccountLateCallbacksCannotReviveConfirmedOwner() {
        val selection = CarSpotifySelection()
        val first = selection.begin(10L)
        selection.confirm(first)
        val pending = selection.begin(10L)
        selection.clear()
        val replacement = selection.begin(11L)
        assertFalse(selection.rollbackFailed(pending))
        selection.confirm(pending)
        assertTrue(selection.ownsAccount(11L, true))
        assertFalse(selection.ownsAccount(10L, true))
        assertFalse(replacement.previousActive)
        assertTrue(selection.rollbackFailed(replacement))
        assertFalse(selection.active)
    }

    @Test fun failedFirstStartRestoresBackgroundPlaybackOwner() {
        val selection = CarSpotifySelection()
        val request = selection.begin(0L)
        assertTrue(selection.active)
        assertTrue(selection.rollbackFailed(request))
        assertFalse(selection.active)
        assertFalse(selection.rollbackFailed(request))
    }

    @Test fun failedTrackChangeKeepsPreviouslyConfirmedSpotifySession() {
        val selection = CarSpotifySelection()
        val first = selection.begin(0L)
        selection.confirm(first)
        val nextTrack = selection.begin(0L)
        assertTrue(selection.rollbackFailed(nextTrack))
        assertTrue(selection.active)
    }

    @Test fun newerSelectionAndStopInvalidateLateFailureAndSuccessCallbacks() {
        val selection = CarSpotifySelection()
        val first = selection.begin(0L)
        selection.clear()
        val second = selection.begin(0L)
        assertFalse(selection.rollbackFailed(first))
        selection.confirm(second)
        assertTrue(selection.active)
        selection.clear()
        selection.confirm(second)
        assertFalse(selection.rollbackFailed(second))
        assertFalse(selection.active)
    }

    @Test fun overlappingUnconfirmedStartsCannotRestorePhantomSpotifyPlayback() {
        val selection = CarSpotifySelection()
        val firstPending = selection.begin(0L)
        val secondPending = selection.begin(0L)
        assertTrue(selection.rollbackFailed(secondPending))
        assertFalse(selection.active)
        selection.confirm(firstPending)
        assertFalse(selection.active)
    }
}

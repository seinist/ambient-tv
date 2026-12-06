package com.ambient.tv.ui.games

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GameFolderPickerRequestsTest {
    @Test fun oldCancellationCannotClearSuccessorBusyState() = runTest {
        val requests = GameFolderPickerRequests(this)
        val release = CompletableDeferred<Unit>()
        var oldFinished = 0
        var newFinished = 0
        var staleCleanup = false
        var published = false
        requests.replace({ oldFinished++ }) { owns ->
            assertTrue(owns())
            try { awaitCancellation() } finally {
                staleCleanup = true
                assertFalse(owns())
            }
        }
        runCurrent()
        requests.replace({ newFinished++ }) { owns ->
            assertTrue(owns())
            release.await()
            published = owns()
        }
        runCurrent()
        assertTrue(staleCleanup)
        assertEquals(0, oldFinished)
        assertEquals(0, newFinished)
        release.complete(Unit)
        runCurrent()
        assertTrue(published)
        assertEquals(1, newFinished)
    }

    @Test fun closeDuringNonCooperativeWakeCannotPublishOrRestartListing() = runTest {
        val requests = GameFolderPickerRequests(this)
        val wakeDone = CompletableDeferred<Unit>()
        var listed = false
        var finished = false
        requests.replace({ finished = true }) { owns ->
            withContext(NonCancellable) {
                wakeDone.await()
                listed = owns()
            }
        }
        runCurrent()
        requests.cancel()
        wakeDone.complete(Unit)
        runCurrent()
        assertFalse(listed)
        assertFalse(finished)
        var newFinished = 0
        requests.replace({ newFinished++ }) { owns -> assertTrue(owns()) }
        runCurrent()
        assertEquals(1, newFinished)
        requests.cancel()
        assertEquals(1, newFinished)
    }

    @Test fun duplicateManualWakeKeepsOriginalOwnerUntilCompletion() = runTest {
        val requests = GameFolderPickerRequests(this)
        val ready = CompletableDeferred<Unit>()
        var starts = 0
        var finishes = 0
        requests.replace({ finishes++ }, "source/path") { owns ->
            starts++
            ready.await()
            assertTrue(owns())
        }
        runCurrent()
        repeat(5) {
            requests.replace({ fail("Duplicate finished") }, "source/path") { fail("Duplicate started") }
        }
        runCurrent()
        assertEquals(1, starts)
        assertEquals(0, finishes)
        ready.complete(Unit)
        runCurrent()
        assertEquals(1, finishes)
        requests.replace({ finishes++ }, "source/path") { starts++ }
        runCurrent()
        assertEquals(2, starts)
        assertEquals(2, finishes)
    }
}

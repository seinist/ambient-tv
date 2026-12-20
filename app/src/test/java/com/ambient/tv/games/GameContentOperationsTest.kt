package com.ambient.tv.games

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class GameContentOperationsTest {
    @Test fun reportsDependenciesAndRetainsResultIndependentOfCollector() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val operations = GameContentOperations(scope)
            val gate = CompletableDeferred<Unit>()
            val reported = CompletableDeferred<Unit>()
            assertTrue(operations.start("doom-shareware", "Doom", false) { report ->
                report(GameContentProgress("PrBoom", GameContentStage.DOWNLOADING, 42))
                reported.complete(Unit)
                gate.await()
                report(GameContentProgress("Doom", GameContentStage.INDEXING))
            })
            withTimeout(5000) { reported.await() }
            val running = operations.state.value as GameContentOperationState.Running
            assertEquals("doom-shareware", running.id)
            assertEquals("PrBoom", running.progress.title)
            assertEquals(42, running.progress.percent)
            assertFalse(operations.start("other", "Other", false) {})
            gate.complete(Unit)
            val finished = withTimeout(5000) { operations.state.filterIsInstance<GameContentOperationState.Finished>().first() }
            assertEquals(GameContentOutcome.SUCCESS, finished.outcome)
            assertEquals("doom-shareware", finished.id)
            operations.dismiss()
            assertEquals(GameContentOperationState.Idle, operations.state.value)
        } finally { scope.cancel() }
    }

    @Test fun transfersExposeCancellationAndFailuresInsteadOfDisappearing() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val operations = GameContentOperations(scope)
            val gate = CompletableDeferred<Unit>()
            assertTrue(operations.start("one", "One", false) { gate.await() })
            operations.cancel()
            val cancelled = withTimeout(5000) { operations.state.filterIsInstance<GameContentOperationState.Finished>().first() }
            assertEquals(GameContentOutcome.CANCELLED, cancelled.outcome)
            assertTrue(operations.start("two", "Two", false) { throw IOException("HTTP 403") })
            val failed = withTimeout(5000) { operations.state.filterIsInstance<GameContentOperationState.Finished>().first { it.id == "two" } }
            assertEquals(GameContentOutcome.FAILED, failed.outcome)
            assertEquals("HTTP 403", failed.error)
        } finally { scope.cancel() }
    }
    @Test fun delayedProgressFromEarlierOperationCannotOverwriteNewTransfer() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val operations = GameContentOperations(scope)
            val oldCallback = CompletableDeferred<(GameContentProgress) -> Unit>()
            assertTrue(operations.start("old", "Old", false) { report -> oldCallback.complete(report) })
            val callback = withTimeout(5000) { oldCallback.await() }
            withTimeout(5000) { operations.state.filterIsInstance<GameContentOperationState.Finished>().first() }
            val gate = CompletableDeferred<Unit>()
            assertTrue(operations.start("new", "New", false) { gate.await() })
            callback(GameContentProgress("Old", GameContentStage.DOWNLOADING, 99))
            val running = operations.state.value as GameContentOperationState.Running
            assertEquals("new", running.id)
            assertEquals("New", running.progress.title)
            gate.complete(Unit)
            val completed = withTimeout(5000) { operations.state.filterIsInstance<GameContentOperationState.Finished>().first() }
            assertEquals(GameContentOutcome.SUCCESS, completed.outcome)
        } finally { scope.cancel() }
    }

    @Test fun publishedRunningStateAlreadyHasSingleFlightAndCancellationHandle() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val operations = GameContentOperations(scope)
            val nestedStart = CompletableDeferred<Boolean>()
            val observer = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                operations.state.filterIsInstance<GameContentOperationState.Running>().first()
                nestedStart.complete(operations.start("nested", "Nested", false) {})
                operations.cancel()
            }
            val gate = CompletableDeferred<Unit>()
            assertTrue(operations.start("original", "Original", false) { gate.await() })
            assertFalse(withTimeout(5000) { nestedStart.await() })
            val finished = withTimeout(5000) { operations.state.filterIsInstance<GameContentOperationState.Finished>().first() }
            assertEquals("original", finished.id)
            assertEquals(GameContentOutcome.CANCELLED, finished.outcome)
            observer.join()
        } finally { scope.cancel() }
    }

}

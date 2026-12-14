package com.ambient.tv.ui.player.backend

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class HdrAnalysisOwnershipTest {
    @Test fun leaseExistsBeforeCoroutineDispatchAndCancelBeforeEntrySettles() = runBlocking {
        val gate = AudioOutputReleaseGate()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        var entered = false
        val job = scope.launchHdrAnalysis(gate) { entered = true }
        val next = gate.snapshot()
        assertFalse(next.isDone)
        job.cancelAndJoin()
        assertFalse(entered)
        assertTrue(next.isDone)
        assertFalse(next.blocked)
        scope.cancel()
    }

    @Test fun nextRendererWaitsForLateChildAndNonCancellableCleanup() = runBlocking {
        val gate = AudioOutputReleaseGate()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val job = scope.launchHdrAnalysis(gate) {
            entered.complete(Unit)
            try { CompletableDeferred<Unit>().await() }
            finally {
                withContext(NonCancellable) {
                    val child = gate.beginRelease()
                    finish.await()
                    child.complete(Unit)
                }
            }
        }
        entered.await()
        val next = gate.snapshot()
        job.cancel()
        yield()
        assertFalse(next.isDone)
        finish.complete(Unit)
        job.join()
        assertTrue(next.isDone)
        assertFalse(next.blocked)
        scope.cancel()
    }

    @Test fun controlScopeCompletionWaitsForCancelledAnalysisFinally() = runBlocking {
        val gate = AudioOutputReleaseGate()
        val parent = SupervisorJob()
        val scope = CoroutineScope(coroutineContext + parent)
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val retired = CompletableDeferred<Unit>()
        scope.launchHdrAnalysis(gate) {
            entered.complete(Unit)
            try { CompletableDeferred<Unit>().await() }
            finally { withContext(NonCancellable) { finish.await() } }
        }
        entered.await()
        val next = gate.snapshot()
        scope.coroutineContext[Job]!!.invokeOnCompletion { retired.complete(Unit) }
        scope.cancel()
        yield()
        assertFalse(retired.isCompleted)
        assertFalse(next.isDone)
        finish.complete(Unit)
        retired.await()
        assertTrue(next.isDone)
    }

    @Test fun uncertaintyOfLateChildPropagatesToEarlierSnapshot() = runBlocking {
        val gate = AudioOutputReleaseGate()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val proceed = CompletableDeferred<Unit>()
        val job = scope.launchHdrAnalysis(gate) {
            proceed.await()
            gate.beginRelease().completeExceptionally(NativeOutputReleaseUncertain(IllegalStateException("child")))
        }
        val next = gate.snapshot()
        proceed.complete(Unit)
        job.join()
        assertTrue(next.blocked)
        scope.cancel()
    }
}

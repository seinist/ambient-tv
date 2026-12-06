package com.ambient.tv.moonlight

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
class MoonlightClipboardActionsTest {
    @Test fun revokedActionCancelsPendingWorkWithoutPublishing() = runTest {
        val actions = MoonlightClipboardActions()
        var cancelled = false
        var finished = false
        var current: (() -> Boolean)? = null
        actions.start(this, { finished = true }) { permit ->
            current = permit
            try { awaitCancellation() } finally { cancelled = true }
        }
        runCurrent()
        assertTrue(current!!())
        actions.revoke()
        assertFalse(current!!())
        runCurrent()
        assertTrue(cancelled)
        assertFalse(finished)
    }

    @Test fun lateCompletionCannotFinishReplacementAction() = runTest {
        val actions = MoonlightClipboardActions()
        val oldExit = CompletableDeferred<Unit>()
        var oldFinished = false
        var nextFinished = false
        var oldPermit: (() -> Boolean)? = null
        actions.start(this, { oldFinished = true }) { current ->
            oldPermit = current
            withContext(NonCancellable) { oldExit.await() }
        }
        runCurrent()
        val nextExit = CompletableDeferred<Unit>()
        actions.start(this, { nextFinished = true }) { current ->
            nextExit.await()
            assertTrue(current())
        }
        runCurrent()
        oldExit.complete(Unit)
        runCurrent()
        assertFalse(oldPermit!!())
        assertFalse(oldFinished)
        assertFalse(nextFinished)
        nextExit.complete(Unit)
        runCurrent()
        assertTrue(nextFinished)
    }
}

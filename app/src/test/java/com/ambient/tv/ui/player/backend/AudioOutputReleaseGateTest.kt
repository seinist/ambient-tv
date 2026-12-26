package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class AudioOutputReleaseGateTest {
    /** Manual clock for [PreviousRelease.whenSettled]. */
    private class Timers {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val delay: (Long, () -> Unit) -> Unit = { ms, block -> scheduled += ms to block }
        fun fire() { scheduled.toList().forEach { it.second() }; scheduled.clear() }
    }

    @Test fun queuedNativeCleanupMustFinishBeforeNextOwnerStarts() {
        val gate = AudioOutputReleaseGate()
        val scheduled = ArrayDeque<() -> Unit>()
        val queue = MpvCommandQueue({ scheduled.addLast(it) }, { throw AssertionError(it) })
        val released = gate.beginRelease()
        queue.close { released.complete(Unit) }
        var started = false
        gate.snapshot().future.thenRun { started = true }
        assertFalse(started)
        scheduled.removeFirst()()
        assertTrue(started)
    }

    @Test fun waitsForEveryRetiringOwner() {
        val gate = AudioOutputReleaseGate()
        val first = gate.beginRelease()
        val second = gate.beginRelease()
        val ready = gate.snapshot()
        second.complete(Unit)
        assertFalse(ready.isDone)
        first.complete(Unit)
        assertTrue(ready.isDone)
        assertFalse(ready.failed)
    }

    @Test fun failedReleaseOnlyReachesTheNextStart() {
        val gate = AudioOutputReleaseGate()
        gate.beginRelease().completeExceptionally(IllegalStateException("still owns output"))
        val next = gate.snapshot()
        assertTrue(next.failed)
        assertEquals("still owns output", next.failure?.message)
        // The start after that is no longer held back by the old failure.
        assertFalse(gate.snapshot().failed)
        assertEquals(0, gate.pendingCount())
    }

    @Test fun failureWhileWaitingIsSeenByTheWaitingStartOnly() {
        val gate = AudioOutputReleaseGate()
        val release = gate.beginRelease()
        val waiting = gate.snapshot()
        release.completeExceptionally(IllegalStateException("boom"))
        assertTrue(waiting.failed)
        gate.beginRelease().complete(Unit)
        assertFalse(gate.snapshot().failed)
    }

    @Test fun beginReleaseDropsFinishedEntriesIncludingFailed() {
        val gate = AudioOutputReleaseGate()
        gate.beginRelease().completeExceptionally(IllegalStateException())
        gate.beginRelease().complete(Unit)
        gate.beginRelease()
        assertEquals(1, gate.pendingCount())
    }

    @Test fun snapshotDoesNotWaitForItsOwnLaterRelease() {
        val gate = AudioOutputReleaseGate()
        val ready = gate.snapshot()
        gate.beginRelease()
        assertTrue(ready.isDone)
    }

    @Test fun settlesImmediatelyWithoutTimerWhenNothingIsClosing() {
        val timers = Timers()
        var outcome: PreviousReleaseOutcome? = null
        AudioOutputReleaseGate().snapshot().whenSettled(delay = timers.delay) { outcome = it }
        assertEquals(PreviousReleaseOutcome.READY, outcome)
        assertTrue(timers.scheduled.isEmpty())
    }

    @Test fun settlesWhenThePreviousPlayerClosesAndIgnoresTheLaterTimer() {
        val gate = AudioOutputReleaseGate()
        val release = gate.beginRelease()
        val timers = Timers()
        val outcomes = mutableListOf<PreviousReleaseOutcome>()
        gate.snapshot().whenSettled(delay = timers.delay) { outcomes += it }
        assertTrue(outcomes.isEmpty())
        assertEquals(PREVIOUS_RELEASE_LIMIT_MS, timers.scheduled.single().first)
        release.complete(Unit)
        timers.fire()
        assertEquals(listOf(PreviousReleaseOutcome.READY), outcomes)
    }

    @Test fun failedTeardownStartsAnywayWithFailureOutcome() {
        val gate = AudioOutputReleaseGate()
        val release = gate.beginRelease()
        val outcomes = mutableListOf<PreviousReleaseOutcome>()
        gate.snapshot().whenSettled(delay = Timers().delay) { outcomes += it }
        release.completeExceptionally(IllegalStateException())
        assertEquals(listOf(PreviousReleaseOutcome.READY_AFTER_FAILURE), outcomes)
    }

    @Test fun hungTeardownTimesOutOnceButRetainsOwnershipUntilCompletion() {
        val gate = AudioOutputReleaseGate()
        val hung = gate.beginRelease()
        val timers = Timers()
        val outcomes = mutableListOf<PreviousReleaseOutcome>()
        gate.snapshot().whenSettled(delay = timers.delay) { outcomes += it }
        timers.fire()
        assertEquals(listOf(PreviousReleaseOutcome.TIMED_OUT), outcomes)
        assertEquals(1, gate.pendingCount())
        val next = gate.snapshot()
        assertFalse(next.isDone)
        // Finishing late does not report a second time.
        hung.complete(Unit)
        assertTrue(next.isDone)
        gate.snapshot()
        assertEquals(1, outcomes.size)
        assertEquals(0, gate.pendingCount())
        assertTrue(gate.snapshot().isDone)
    }

    @Test fun ownerDeadlinePermanentlyBlocksLateNativeRelease() {
        val gate = AudioOutputReleaseGate()
        val release = gate.beginRelease()
        val timers = Timers()
        var retained = 0
        armNativeRetirementDeadline(release, delay = timers.delay) { retained++ }
        val waiting = gate.snapshot()
        timers.fire()
        assertTrue(waiting.blocked)
        assertFalse(release.complete(Unit))
        assertEquals(1, retained)
        assertTrue(gate.snapshot().blocked)
    }

    @Test fun successfulNativeReleaseDoesNotQuarantine() {
        val gate = AudioOutputReleaseGate()
        val release = gate.beginRelease()
        val timers = Timers()
        armNativeRetirementDeadline(release, delay = timers.delay) { fail("unexpected quarantine") }
        release.complete(Unit)
        timers.fire()
        assertFalse(gate.snapshot().blocked)
        assertTrue(gate.snapshot().isDone)
    }

    @Test fun outcomeRules() {
        assertNull(previousReleaseOutcome(done = false, failed = false, waitedMs = 14_999L))
        assertEquals(PreviousReleaseOutcome.TIMED_OUT, previousReleaseOutcome(false, false, 15_000L))
        assertEquals(PreviousReleaseOutcome.READY, previousReleaseOutcome(true, false, 20_000L))
        assertEquals(PreviousReleaseOutcome.READY_AFTER_FAILURE, previousReleaseOutcome(true, true, 0L))
    }
    @Test fun unknownNativeOwnershipBlocksEverySubsequentOwner() {
        val gate = AudioOutputReleaseGate()
        val nativeFailure = NativeOutputReleaseUncertain(IllegalStateException("destroy failed"))
        gate.beginRelease().completeExceptionally(nativeFailure)
        repeat(3) {
            val previous = gate.snapshot()
            assertTrue(previous.blocked)
            var result: PreviousReleaseOutcome? = null
            previous.whenSettled(delay = Timers().delay) { result = it }
            assertEquals(PreviousReleaseOutcome.BLOCKED, result)
            gate.beginRelease().complete(Unit)
        }
        assertTrue(gate.snapshot().blocked)
    }

    @Test fun uncertainLateCompletionDoesNotPermitAWaitingOwner() {
        val gate = AudioOutputReleaseGate()
        val release = gate.beginRelease()
        val previous = gate.snapshot()
        val timers = Timers()
        val outcomes = mutableListOf<PreviousReleaseOutcome>()
        previous.whenSettled(delay = timers.delay) { outcomes += it }
        timers.fire()
        release.completeExceptionally(NativeOutputReleaseUncertain(IllegalStateException()))
        assertEquals(listOf(PreviousReleaseOutcome.TIMED_OUT), outcomes)
        assertTrue(previous.blocked)
        assertTrue(gate.snapshot().blocked)
    }


    @Test fun overdueTeardownBlocksPlaybackUntilItReturns() {
        val gate = AudioOutputReleaseGate()
        val timers = Timers()
        val hanging = gate.beginRelease()
        var reported = 0
        armRecoverableRetirementDeadline(gate, hanging, delay = timers.delay) { reported++ }
        assertFalse(gate.hasUncertainOwnership())
        timers.fire()
        assertEquals(1, reported)
        assertTrue(gate.hasUncertainOwnership())
        // A new start does not wait another full limit for a teardown already past its deadline.
        var outcome: PreviousReleaseOutcome? = null
        gate.snapshot().whenSettled(delay = timers.delay) { outcome = it }
        assertEquals(PreviousReleaseOutcome.BLOCKED, outcome)
        assertTrue(timers.scheduled.isEmpty())
        // The native call returns after all: the block lifts without an app restart.
        hanging.complete(Unit)
        assertFalse(gate.hasUncertainOwnership())
        val next = gate.snapshot()
        assertTrue(next.isDone)
        assertFalse(next.blocked)
        assertEquals(0, gate.pendingCount())
    }

    @Test fun teardownThatFinishedInTimeIsNeverMarkedOverdue() {
        val gate = AudioOutputReleaseGate()
        val timers = Timers()
        val release = gate.beginRelease()
        var reported = 0
        armRecoverableRetirementDeadline(gate, release, delay = timers.delay) { reported++ }
        release.complete(Unit)
        timers.fire()
        assertEquals(0, reported)
        assertFalse(gate.hasUncertainOwnership())
        assertFalse(gate.markOverdue(release))
    }

    @Test fun startAlreadyWaitingStillTimesOutWhenTheTeardownBecomesOverdueLater() {
        val gate = AudioOutputReleaseGate()
        val waitTimers = Timers()
        val hanging = gate.beginRelease()
        var outcome: PreviousReleaseOutcome? = null
        val waiting = gate.snapshot()
        waiting.whenSettled(delay = waitTimers.delay) { outcome = it }
        assertNull(outcome)
        waitTimers.fire()
        assertEquals(PreviousReleaseOutcome.TIMED_OUT, outcome)
        assertTrue(gate.markOverdue(hanging))
        assertTrue(waiting.blocked)
        assertTrue(gate.hasUncertainOwnership())
    }
    @Test fun waitingRendererAllowsSlowVlcRetirementPastNormalDeadline() {
        val gate = AudioOutputReleaseGate()
        val vlc = gate.beginRelease(recoverableRetirement = true)
        val timers = Timers()
        val outcomes = mutableListOf<PreviousReleaseOutcome>()
        gate.snapshot().whenSettled(delay = timers.delay) { outcomes += it }
        assertEquals(VLC_RETIREMENT_LIMIT_MS, timers.scheduled.single().first)
        assertTrue(outcomes.isEmpty())
        vlc.complete(Unit)
        timers.fire()
        assertEquals(listOf(PreviousReleaseOutcome.READY), outcomes)
        val other = gate.beginRelease()
        gate.snapshot().whenSettled(delay = timers.delay) { }
        assertEquals(PREVIOUS_RELEASE_LIMIT_MS, timers.scheduled.single().first)
        other.complete(Unit)
    }
}

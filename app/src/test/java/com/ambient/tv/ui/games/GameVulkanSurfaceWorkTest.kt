package com.ambient.tv.ui.games

import org.junit.Assert.*
import org.junit.Test

class GameVulkanSurfaceWorkTest {
    @Test fun supersededNativeProbeRetiresObsoleteOwnershipAndRevokesFailedEvidence() {
        val key = GameVulkanPresentationEvidence.Key(1, 2, 3)
        val next = GameVulkanPresentationEvidence.Key(2, 3, 4)
        for (prior in listOf(false, true)) for (active in listOf(null, key, next))
            for (latest in listOf(false, true)) for (accepted in listOf(false, true)) {
                val evidence = GameVulkanPresentationEvidence()
                evidence.record(key, prior)
                assertEquals(!accepted || active != key,
                    evidence.finishAttempt(key, active, latest, accepted))
                val expected = if (active == key && (latest || !accepted)) accepted else prior
                assertEquals(expected, evidence.isAccepted(key))
                assertFalse(evidence.isAccepted(next))
                // The next actual GL operation may authorize its own generation.
                assertFalse(evidence.finishAttempt(next, next, true, true))
                assertTrue(evidence.isAccepted(next))
                assertFalse(evidence.isAccepted(key))
            }
    }

    @Test fun gateExceptionRevokesProofBeforeRetirementEvenForAnOldNegativeTicket() {
        val old = GameVulkanPresentationEvidence.Key(1, 1, 1)
        val active = GameVulkanPresentationEvidence.Key(2, 2, 2)
        for (prior in listOf(false, true)) for (key in listOf(null, old, active))
            for (applySucceeds in listOf(false, true)) for (retireOutcome in 0..2) {
                val evidence = GameVulkanPresentationEvidence()
                evidence.record(old, prior)
                var applied = 0
                var retired = 0
                var proofDuringRetirement = false
                assertEquals(applySucceeds, evidence.applyFullscreenGate(
                    current = { key },
                    apply = {
                        applied++
                        if (!applySucceeds) error("JNI gate exception")
                    },
                    retire = {
                        retired++
                        proofDuringRetirement = evidence.isAccepted(old) || evidence.isAccepted(active)
                        if (retireOutcome == 2) error("retirement exception")
                        retireOutcome == 1
                    },
                ))
                assertEquals(1, applied)
                assertEquals(if (applySucceeds) 0 else 1, retired)
                // Assertions outside the caught callback cannot be swallowed.
                assertFalse(proofDuringRetirement)
                assertEquals(applySucceeds && prior, evidence.isAccepted(old))
                assertFalse(evidence.isAccepted(active))
                if (!applySucceeds && key != null) {
                    var nativeReads = 0
                    assertEquals(GameVulkanSdrStatus.Phase.GLES_FALLBACK,
                        evidence.read({ key }) { nativeReads++; 71 }.phase)
                    assertEquals(0, nativeReads)
                }
                evidence.record(active, true)
                assertTrue(evidence.isAccepted(active))
            }
    }

    @Test fun failedGateCannotBeOvertakenByEnableOrStaleDisableCompletion() {
        // Exhaustive sequences compare against an independent revision
        // oracle, including overlapping UI/GL admissions and failures.
        for (sequence in 0 until 46656) {
            val barrier = GameVulkanGateFailureBarrier()
            val pending = mutableListOf<GameVulkanGateFailureBarrier.Admission>()
            var revision = 0L
            var blocked = false
            var bits = sequence
            repeat(6) {
                when (bits % 6) {
                    0, 1 -> {
                        val enable = bits % 6 == 1
                        val admission = barrier.admit(enable)
                        assertEquals(enable && !blocked, admission.enable)
                        assertEquals(revision, admission.revision)
                        pending += admission
                    }
                    2 -> {
                        barrier.failed()
                        revision++
                        blocked = true
                    }
                    3, 4 -> if (pending.isNotEmpty()) {
                        val admission = pending.removeAt(if (bits % 6 == 3) 0 else pending.lastIndex)
                        barrier.completed(admission)
                        if (!admission.enable && admission.revision == revision) blocked = false
                    }
                    5 -> if (pending.isNotEmpty()) {
                        pending.removeAt(0)
                        barrier.failed()
                        revision++
                        blocked = true
                    }
                }
                assertEquals(blocked, barrier.blocked())
                bits /= 6
            }
            val recovery = barrier.admit(false)
            barrier.completed(recovery)
            assertFalse(barrier.blocked())
            assertTrue(barrier.admit(true).enable)
        }
    }

    @Test fun gateQueueInterleavingsKeepExplicitBarriersAndLatestIntent() {
        for (bits in 0 until 4096) {
            val requests = GameVulkanFullscreenRequests()
            val tickets = mutableListOf<GameVulkanFullscreenRequests.Ticket>()
            var expected: GameVulkanFullscreenRequests.Ticket? = null
            var generation = 1L
            repeat(6) { step ->
                when ((bits shr (2 * step)) and 3) {
                    0, 1 -> {
                        val enable = ((bits shr (2 * step)) and 3) == 1
                        if (step == 3) generation++
                        val poll = step % 2 == 0
                        val duplicate = (enable || poll) && expected?.enable == enable &&
                            expected?.generation == generation
                        val ticket = requests.request(generation, enable, poll)
                        assertEquals(duplicate, ticket == null)
                        if (ticket != null) {
                            tickets.add(ticket)
                            expected = ticket
                        }
                    }
                    2 -> if (tickets.isNotEmpty()) {
                        val ticket = tickets.removeAt(0)
                        assertEquals(!ticket.enable || expected === ticket, requests.begin(ticket))
                        if (expected === ticket) expected = null
                    }
                    3 -> if (tickets.isNotEmpty()) {
                        val ticket = tickets.removeAt(tickets.lastIndex)
                        requests.enqueueFailed(ticket)
                        if (expected === ticket) expected = null
                    }
                }
            }
            for (ticket in tickets) {
                assertEquals(!ticket.enable || expected === ticket, requests.begin(ticket))
                if (expected === ticket) expected = null
            }
            val ticket = checkNotNull(requests.request(generation, true))
            repeat(8) { assertNull(requests.request(generation, true)) }
            assertTrue(requests.begin(ticket))
        }
    }

    @Test fun gateRequestsCoalesceOnlyWhilePositiveRequestIsQueued() {
        val requests = GameVulkanFullscreenRequests()
        val first = checkNotNull(requests.request(1, true))
        repeat(1000) { assertNull(requests.request(1, true)) }
        assertTrue(requests.begin(first))
        // Native may revoke on its own: a later poll must reassert the gate.
        val next = checkNotNull(requests.request(1, true))
        assertTrue(requests.begin(next))
        val failed = checkNotNull(requests.request(1, true))
        requests.enqueueFailed(failed)
        assertTrue(requests.begin(checkNotNull(requests.request(1, true))))
    }

    @Test fun fallbackPollsCoalesceButExplicitBarriersNeverDisappear() {
        val requests = GameVulkanFullscreenRequests()
        val first = checkNotNull(requests.request(1, false, statusPoll = true))
        repeat(1000) { assertNull(requests.request(1, false, statusPoll = true)) }
        val barrier = checkNotNull(requests.request(1, false))
        assertTrue(requests.begin(first))
        repeat(1000) { assertNull(requests.request(1, false, statusPoll = true)) }
        assertTrue(requests.begin(barrier))
        val retry = checkNotNull(requests.request(1, false, statusPoll = true))
        requests.enqueueFailed(retry)
        assertTrue(requests.begin(checkNotNull(requests.request(1, false, statusPoll = true))))
    }

    @Test fun negativeGateBarriersAndNewGenerationsSupersedeQueuedEnables() {
        val requests = GameVulkanFullscreenRequests()
        val old = checkNotNull(requests.request(1, true))
        val off = checkNotNull(requests.request(1, false))
        val secondOff = checkNotNull(requests.request(1, false))
        val next = checkNotNull(requests.request(2, true))
        assertFalse(requests.begin(old))
        assertTrue(requests.begin(off))
        assertTrue(requests.begin(secondOff))
        requests.enqueueFailed(old)
        assertNull(requests.request(2, true))
        assertTrue(requests.begin(next))
        val oldGeneration = checkNotNull(requests.request(2, true))
        val newGeneration = checkNotNull(requests.request(3, true))
        assertFalse(requests.begin(oldGeneration))
        assertTrue(requests.begin(newGeneration))
    }

    @Test fun metadataChangesDoNotRetireAnUnchangedWindow() {
        val work = GameVulkanSurfaceWork<String>()
        assertTrue(work.needsAttachment(1))
        work.attached(1)
        work.rememberFormats(1, "sdr", 3)
        assertEquals(3, work.cachedFormats(1, "sdr"))
        assertNull(work.cachedFormats(1, "hdr"))
        assertFalse(work.needsAttachment(1))
        work.rememberFormats(1, "hdr", 7)
        assertEquals(7, work.cachedFormats(1, "hdr"))
        assertFalse(work.needsAttachment(1))
    }

    @Test fun repeatedSurfaceObjectWithNewRevisionAlwaysReattaches() {
        val work = GameVulkanSurfaceWork<String>()
        work.attached(10)
        work.rememberFormats(10, "sdr", 3)
        assertTrue(work.needsAttachment(11))
        assertNull(work.cachedFormats(11, "sdr"))
        work.attached(11)
        assertFalse(work.needsAttachment(11))
        work.detached()
        assertTrue(work.needsAttachment(11))
    }

    @Test fun resizeAndReplacementRearmFullscreenWatchdogAndRejectOldSize() {
        val watchdog = GameVulkanSurfaceWatchdog()
        val initial = watchdog.advance()
        val replacement = watchdog.advance()
        assertFalse(watchdog.shouldDemote(initial, true, false))
        assertTrue(watchdog.shouldDemote(replacement, true, false))
        assertFalse(watchdog.shouldDemote(replacement, true, true))
        assertFalse(watchdog.shouldDemote(replacement, false, false))
        watchdog.advance()
        assertFalse(watchdog.shouldDemote(replacement, true, false))
        assertFalse(GameVulkanSurfaceWatchdog.matchesMode(true, 16, 16))
        assertTrue(GameVulkanSurfaceWatchdog.matchesMode(true, 1920, 1080))
        assertFalse(GameVulkanSurfaceWatchdog.matchesMode(false, 1920, 1080))
        assertTrue(GameVulkanSurfaceWatchdog.matchesMode(false, 16, 16))
    }

    @Test fun lostPresentationArmsOneRecoveryWindowWithoutExtendingItOnEveryPoll() {
        val watchdog = GameVulkanSurfaceWatchdog()
        watchdog.advance()
        assertFalse(watchdog.observeConfirmation(false))
        assertFalse(watchdog.observeConfirmation(true))
        assertTrue(watchdog.observeConfirmation(false))
        val recovery = watchdog.advance()
        repeat(100) { assertFalse(watchdog.observeConfirmation(false)) }
        assertTrue(watchdog.shouldDemote(recovery, true, false))
        assertFalse(watchdog.observeConfirmation(true))
        assertFalse(watchdog.shouldDemote(recovery, true, true))
        assertTrue(watchdog.observeConfirmation(false))
        val next = watchdog.advance()
        assertFalse(watchdog.shouldDemote(recovery, true, false))
        assertTrue(watchdog.shouldDemote(next, true, false))
    }

    @Test fun timeoutConfirmationRearmsRecoveryEvenWithoutAnInterveningStatusPoll() {
        for (prior in listOf(false, true)) for (stale in listOf(false, true))
            for (fullscreen in listOf(false, true)) for (confirmed in listOf(false, true)) {
                val watchdog = GameVulkanSurfaceWatchdog()
                val old = watchdog.advance()
                val current = watchdog.advance()
                watchdog.observeConfirmation(prior)
                assertEquals(!stale && fullscreen && !confirmed,
                    watchdog.timeoutExpired(if (stale) old else current, fullscreen, confirmed))
                assertEquals(prior || (!stale && fullscreen && confirmed),
                    watchdog.observeConfirmation(false))
                assertFalse(watchdog.observeConfirmation(false))
            }
    }

    @Test fun reenabledDiagnosticRequiresNewAttachmentEvenWhenDetachWasNotExecuted() {
        val work = GameVulkanSurfaceWork<String>()
        work.attached(10, 1)
        assertFalse(work.needsAttachment(10, 1))
        assertTrue(work.needsAttachment(10, 3))
        work.attached(10, 3)
        assertFalse(work.needsAttachment(10, 3))
        assertTrue(work.needsAttachment(11, 3))
    }

    @Test fun stalePresentingBitsNeverAuthorizeUnacknowledgedOrRejectedGenerations() {
        val evidence = GameVulkanPresentationEvidence()
        var key: GameVulkanPresentationEvidence.Key? = GameVulkanPresentationEvidence.Key(1, 1, 1)
        fun status() = evidence.read({ key }) { 71 }
        evidence.record(key!!, true)
        assertTrue(status().shaderPresenting)
        // Preset change, resize with the same Surface object, then diagnostic toggle.
        for (next in listOf(
            GameVulkanPresentationEvidence.Key(2, 1, 2),
            GameVulkanPresentationEvidence.Key(3, 2, 2),
            GameVulkanPresentationEvidence.Key(5, 2, 2),
        )) {
            key = next
            assertEquals(GameVulkanSdrStatus.Phase.REQUESTED, status().phase)
            assertFalse(evidence.isAccepted(key))
            evidence.record(next, false)
            assertEquals(GameVulkanSdrStatus.Phase.GLES_FALLBACK, status().phase)
            evidence.record(next, true)
            assertTrue(status().shaderPresenting)
        }
        key = null
        assertEquals(GameVulkanSdrStatus.Phase.OFF, status().phase)
    }

    @Test fun statusReadCrossingARevisionOrRejectedAcknowledgementIsDiscarded() {
        val evidence = GameVulkanPresentationEvidence()
        val first = GameVulkanPresentationEvidence.Key(1, 1, 1)
        val next = GameVulkanPresentationEvidence.Key(2, 2, 1)
        var key = first
        evidence.record(first, true)
        assertEquals(GameVulkanSdrStatus.Phase.REQUESTED,
            evidence.read({ key }) { key = next; 71 }.phase)
        evidence.record(next, true)
        assertEquals(GameVulkanSdrStatus.Phase.REQUESTED,
            evidence.read({ key }) { evidence.record(next, false); 71 }.phase)
        assertEquals(GameVulkanSdrStatus.Phase.GLES_FALLBACK,
            evidence.read({ key }) { 71 }.phase)
    }

    @Test fun inUseWindowAfterResizeKeepsMeasuredFormatsOnlyWhileAttached() {
        val work = GameVulkanSurfaceWork<String>()
        assertEquals(3, work.rememberFormats(1, "sdr", 3))
        work.attached(1)
        // Resize: new revision, but the native swapchain still owns the window.
        assertEquals(3, work.rememberFormats(2, "sdr", 0))
        assertNull("an in-use fallback is never cached as a measurement", work.cachedFormats(2, "sdr"))
        // Different display capabilities were never measured for this window.
        assertEquals(0, work.rememberFormats(2, "hdr", 0))
        work.detached()
        assertEquals(0, work.rememberFormats(3, "sdr", 0))
    }

    @Test fun replacementWindowNeverInheritsFormatsEvenWhenRetirementFailed() {
        val work = GameVulkanSurfaceWork<String>()
        assertEquals(7, work.rememberFormats(1, "hdr", 7, window = 100))
        work.attached(1, 1, window = 100)
        assertEquals(7, work.rememberFormats(2, "hdr", 0, window = 100))
        assertEquals(0, work.rememberFormats(3, "hdr", 0, window = 101))
        assertTrue(work.needsAttachment(3, 1, window = 101))
        assertNull(work.cachedFormats(1, "hdr", window = 101))
        // Even a successful new attachment without a measured format cannot
        // adopt the old window's capability result.
        work.attached(3, 1, window = 101)
        assertEquals(0, work.rememberFormats(4, "hdr", 0, window = 101))
        assertEquals(3, work.rememberFormats(4, "hdr", 3, window = 101))
        assertEquals(3, work.rememberFormats(5, "hdr", 0, window = 101))
    }

    @Test fun measurementOfUnattachedWindowCannotReplaceAttachedMeasurement() {
        val work = GameVulkanSurfaceWork<String>()
        work.rememberFormats(1, "sdr", 3, window = 1)
        work.attached(1, window = 1)
        work.rememberFormats(2, "sdr", 7, window = 2)
        assertEquals(3, work.rememberFormats(3, "sdr", 0, window = 1))
        assertEquals(0, work.rememberFormats(4, "sdr", 0, window = 2))
    }

    @Test fun failedProbeWithoutAttachmentReportsUnavailable() {
        val work = GameVulkanSurfaceWork<String>()
        assertEquals(3, work.rememberFormats(1, "sdr", 3))
        assertEquals(0, work.rememberFormats(2, "sdr", 0))
    }

    @Test fun sourceRetirementCannotAcknowledgeARejectedDetach() {
        for (bits in 0 until 4096) {
            val work = GameVulkanSurfaceWork<String>()
            var revision = 0L
            var retired = 0L
            var pending = false
            var calls = 0
            repeat(4) { step ->
                val state = (bits shr (3 * step)) and 7
                if (state and 1 != 0) revision++
                val attached = state and 2 != 0
                val succeeds = state and 4 != 0
                val needsRetirement = pending || (retired != revision && attached)
                val expected = !needsRetirement || succeeds
                val before = calls
                assertEquals(expected, work.retireForSourceRevision(revision, attached) {
                    calls++
                    succeeds
                })
                assertEquals(if (needsRetirement) 1 else 0, calls - before)
                pending = !expected
                if (expected) retired = revision
            }
            // A previously failed request may be retried, but an already
            // acknowledged revision must not detach the newly attached WSI.
            assertTrue(work.retireForSourceRevision(revision, true) { true })
            assertTrue(work.retireForSourceRevision(revision, true) { error("duplicate retirement") })
        }
    }

    @Test fun sourceRetirementClearsStaleProofAndRetriesExceptionsAcrossRevisions() {
        for (outcome in 0..2) for (nextAttached in listOf(false, true))
            for (sameRevision in listOf(false, true)) {
                val work = GameVulkanSurfaceWork<String>()
                work.rememberFormats(1, "hdr", 7, window = 3)
                work.attached(1, window = 3)
                var attempts = 0
                val retired = work.retireForSourceRevision(1, true) {
                    attempts++
                    if (outcome == 2) error("native retirement failed")
                    outcome == 1
                }
                assertEquals(outcome == 1, retired)
                assertTrue(work.needsAttachment(1, window = 3))
                assertNull(work.cachedFormats(1, "hdr", window = 3))
                assertEquals(0, work.rememberFormats(2, "hdr", 0, window = 3))
                val nextRevision = if (sameRevision) 1L else 2L
                assertTrue(work.retireForSourceRevision(nextRevision, nextAttached) {
                    attempts++
                    true
                })
                val needsRetry = outcome != 1 || (!sameRevision && nextAttached)
                assertEquals(if (needsRetry) 2 else 1, attempts)
                assertTrue(work.retireForSourceRevision(nextRevision, true) {
                    error("acknowledged retirement must not repeat")
                })
                work.rememberFormats(3, "hdr", 3, window = 4)
                work.attached(3, window = 4)
                assertEquals(3, work.rememberFormats(4, "hdr", 0, window = 4))
            }
    }

    @Test fun rejectedExplicitDetachBlocksEvenAnUnchangedRevision() {
        for (throwOnDetach in listOf(false, true)) for (attached in listOf(false, true)) {
            val work = GameVulkanSurfaceWork<String>()
            assertFalse(work.retireAttachment({}, {
                if (throwOnDetach) error("detach failure")
                false
            }))
            var attempts = 0
            repeat(3) {
                assertFalse(work.retireForSourceRevision(0, attached) { attempts++; false })
            }
            assertTrue(work.retireForSourceRevision(0, attached) { attempts++; true })
            assertEquals(4, attempts)
            assertTrue(work.retireForSourceRevision(0, true) { error("duplicate retirement") })
        }
    }

    @Test fun rejectedAttachmentAlwaysAttemptsNativeRetirementAndDropsProof() {
        for (gateFails in listOf(false, true)) for (detachResult in 0..2) {
            val work = GameVulkanSurfaceWork<String>()
            work.rememberFormats(1, "hdr", 7, window = 3)
            work.attached(1, 2, window = 3)
            val calls = mutableListOf<String>()
            val retired = work.retireAttachment(
                disableFullscreen = {
                    calls += "gate"
                    if (gateFails) error("gate failure")
                },
                detach = {
                    calls += "detach"
                    if (detachResult == 2) error("detach failure")
                    detachResult == 1
                },
            )
            assertEquals(listOf("gate", "detach"), calls)
            assertEquals(detachResult == 1, retired)
            assertTrue(work.needsAttachment(1, 2, window = 3))
            assertNull(work.cachedFormats(1, "hdr", window = 3))
            assertEquals(0, work.rememberFormats(2, "hdr", 0, window = 3))
        }
    }

    @Test fun retirementRevokesProofBeforeCallbacksAndBlocksNewMeasurementsUntilConfirmed() {
        for (explicit in listOf(false, true)) for (nativeAttached in listOf(false, true))
            for (outcome in 0..2) {
                val work = GameVulkanSurfaceWork<String>()
                work.rememberFormats(1, "hdr", 7, window = 3)
                if (nativeAttached) work.attached(1, window = 3)
                var calls = 0
                var observedProof = false
                val detach = {
                    calls++
                    observedProof = work.cachedFormats(1, "hdr", window = 3) != null ||
                        !work.needsAttachment(1, window = 3)
                    observedProof = observedProof ||
                        work.rememberFormats(1, "hdr", 9, window = 3) != 0
                    work.attached(1, window = 3)
                    observedProof = observedProof || !work.needsAttachment(1, window = 3)
                    if (outcome == 2) error("detach exception")
                    outcome == 1
                }
                val retired = if (explicit) work.retireAttachment({}, detach)
                    else work.retireForSourceRevision(1, nativeAttached, detach)
                val needed = explicit || nativeAttached
                assertEquals(!needed || outcome == 1, retired)
                assertEquals(if (needed) 1 else 0, calls)
                assertFalse(observedProof)
                assertNull(work.cachedFormats(1, "hdr", window = 3))
                assertTrue(work.needsAttachment(1, window = 3))
                if (!retired) {
                    assertEquals(0, work.rememberFormats(1, "hdr", 7, window = 3))
                    work.attached(1, window = 3)
                    assertTrue(work.needsAttachment(1, window = 3))
                }
                assertTrue(work.retireForSourceRevision(1, false) { true })
                assertEquals(7, work.rememberFormats(1, "hdr", 7, window = 3))
                work.attached(1, window = 3)
                assertFalse(work.needsAttachment(1, window = 3))
            }
    }

    @Test fun explicitOwnershipRevocationInvalidatesInFlightStatusRead() {
        val key = GameVulkanPresentationEvidence.Key(1, 2, 3)
        val evidence = GameVulkanPresentationEvidence()
        evidence.record(key, true)
        assertEquals(GameVulkanSdrStatus.Phase.REQUESTED,
            evidence.read({ key }) { evidence.revokeAccepted(); 71 }.phase)
        assertFalse(evidence.isAccepted(key))
        var reads = 0
        assertEquals(GameVulkanSdrStatus.Phase.GLES_FALLBACK,
            evidence.read({ key }) { reads++; 71 }.phase)
        assertEquals(0, reads)
        evidence.revokeAccepted()
        assertFalse(evidence.isAccepted(key))
        evidence.record(key, true)
        assertTrue(evidence.isAccepted(key))
    }

    @Test fun failedProbeIsNotCachedAndDetachDropsBothOwners() {
        val work = GameVulkanSurfaceWork<String>()
        work.attached(1)
        work.rememberFormats(1, "sdr", 3)
        work.rememberFormats(1, "sdr", 0)
        assertNull(work.cachedFormats(1, "sdr"))
        work.rememberFormats(1, "sdr", 3)
        work.detached()
        assertNull(work.cachedFormats(1, "sdr"))
        assertTrue(work.needsAttachment(1))
    }
}

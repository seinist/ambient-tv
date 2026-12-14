package com.ambient.tv.data.browse

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowseLoadCoordinatorTest {
    @Test fun retiredCallerCannotConsumeAnImmediatelyGrantedPermit() = runBlocking {
        for (priority in BrowseLoadPriority.entries) {
            for (cancelBeforeAdmission in listOf(false, true)) {
                val gate = BrowseLoadGate(limit = 1)
                var executed = false
                val request = launch(start = CoroutineStart.UNDISPATCHED) {
                    val owner = currentCoroutineContext().job
                    if (cancelBeforeAdmission) owner.cancel()
                    gate.withPermit({
                        // Model retirement while the permit is granted without suspension.
                        if (!cancelBeforeAdmission) owner.cancel()
                        priority
                    }) { executed = true }
                }
                request.join()
                org.junit.Assert.assertTrue(request.isCancelled)
                org.junit.Assert.assertFalse(executed)
                assertEquals(42, withTimeout(2_000) {
                    gate.withPermit({ BrowseLoadPriority.VISIBLE }) { 42 }
                })
                assertEquals(43, withTimeout(2_000) {
                    gate.withPermit({ BrowseLoadPriority.HOME }) { 43 }
                })
            }
        }
    }

    @Test fun retiredConsumerCannotRegisterAProviderFlight() = runBlocking {
        val scheduler = BrowseLoadScheduler()
        val calls = AtomicInteger()
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            scheduler.load("retired", BrowseLoadPriority.VISIBLE) { calls.incrementAndGet() }
        }
        request.join()
        org.junit.Assert.assertTrue(request.isCancelled)
        assertEquals(0, calls.get())
        assertEquals(0, scheduler.inFlightCount)
        assertEquals(1, scheduler.load("retired", BrowseLoadPriority.VISIBLE) { calls.incrementAndGet() })
    }

    @Test fun aDepartingViewDoesNotCancelOtherWaiters() = runBlocking {
        val scheduler = BrowseLoadScheduler()
        val started = CompletableDeferred<Unit>()
        val unblock = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("plex:sections", BrowseLoadPriority.HOME) {
                calls.incrementAndGet()
                started.complete(Unit)
                unblock.await()
                "done"
            }
        }
        withTimeout(2_000) { started.await() }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load<String>("plex:sections", BrowseLoadPriority.VISIBLE) {
                error("A duplicate provider request was started")
            }
        }
        first.cancelAndJoin()
        unblock.complete(Unit)
        assertEquals("done", withTimeout(2_000) { second.await() })
        assertEquals(1, calls.get())
        assertEquals(0, scheduler.inFlightCount)
    }

    @Test fun visibleWorkOvertakesQueuedSpeculation() = runBlocking {
        val gate = BrowseLoadGate(limit = 1)
        val active = CompletableDeferred<Unit>()
        val unblock = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val first = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.VISIBLE }) {
                active.complete(Unit)
                unblock.await()
            }
        }
        active.await()
        val background = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.BACKGROUND }) { order += "background" }
        }
        val visible = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.VISIBLE }) { order += "visible" }
        }
        unblock.complete(Unit)
        withTimeout(2_000) { first.await(); visible.await(); background.await() }
        assertEquals(listOf("visible", "background"), order)
    }

    @Test fun agedHomeReceivesNextEligiblePermitDuringVisibleDemand() = runBlocking {
        var clock = 0L
        val gate = BrowseLoadGate(limit = 1, nowMs = { clock })
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.VISIBLE }) { started.complete(Unit); release.await() }
        }
        started.await()
        val home = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.HOME }) { order += "home" }
        }
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.VISIBLE }) { order += "visible" }
        }
        clock = BROWSE_HOME_AGE_MS
        release.complete(Unit)
        withTimeout(2_000) { owner.await(); home.await(); visible.await() }
        assertEquals(listOf("home", "visible"), order)
    }

    @Test fun agedHomeCannotConsumeReservedVisibleCapacity() = runBlocking {
        var clock = 0L
        val gate = BrowseLoadGate(limit = 2, nowMs = { clock })
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.HOME }) { started.complete(Unit); release.await() }
        }
        started.await()
        val home = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.HOME }) { "home" }
        }
        clock = BROWSE_HOME_AGE_MS
        try {
            assertEquals("visible", withTimeout(2_000) {
                gate.withPermit({ BrowseLoadPriority.VISIBLE }) { "visible" }
            })
            org.junit.Assert.assertFalse(home.isCompleted)
        } finally {
            release.complete(Unit)
        }
        assertEquals("home", withTimeout(2_000) { owner.await(); home.await() })
    }

    @Test fun aVisibleConsumerPromotesIdleWaitingBackgroundWork() = runBlocking {
        val idle = MutableStateFlow(false)
        val scheduler = BrowseLoadScheduler(
            maxConcurrent = 1,
            idle = { idle.value },
            awaitBackgroundAdmission = { priority ->
                combine(idle, priority) { ready, demand -> ready || demand != BrowseLoadPriority.BACKGROUND }
                    .first { it }
            },
        )
        val background = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("same-key", BrowseLoadPriority.BACKGROUND) { "promoted" }
        }
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load<String>("same-key", BrowseLoadPriority.VISIBLE) { error("duplicate") }
        }
        assertEquals("promoted", withTimeout(2_000) { visible.await() })
        assertEquals("promoted", withTimeout(2_000) { background.await() })
        assertEquals(0, scheduler.inFlightCount)
    }

    @Test fun reprioritizeGrantsAlreadyQueuedWorkWhenReservedSlotIsFree() = runBlocking {
        val gate = BrowseLoadGate(limit = 2)
        val active = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.HOME }) {
                active.complete(Unit)
                release.await()
            }
        }
        active.await()
        var priority = BrowseLoadPriority.HOME
        val queued = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ priority }) { "promoted" }
        }
        org.junit.Assert.assertFalse(queued.isCompleted)
        priority = BrowseLoadPriority.VISIBLE
        gate.reprioritize()
        try {
            assertEquals("promoted", withTimeout(2_000) { queued.await() })
        } finally {
            release.complete(Unit)
            first.await()
        }
    }

    @Test fun promotedQueuedHomeUsesReservedVisibleSlotWithoutWaitingForRelease() = runBlocking {
        val scheduler = BrowseLoadScheduler(maxConcurrent = 2)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val active = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("active-home", BrowseLoadPriority.HOME) {
                started.complete(Unit)
                release.await()
            }
        }
        started.await()
        val queued = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("queued-home", BrowseLoadPriority.HOME) { "promoted" }
        }
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load<String>("queued-home", BrowseLoadPriority.VISIBLE) { error("duplicate") }
        }
        try {
            assertEquals("promoted", withTimeout(2_000) { visible.await() })
            assertEquals("promoted", withTimeout(2_000) { queued.await() })
            org.junit.Assert.assertFalse(active.isCompleted)
        } finally {
            release.complete(Unit)
            active.await()
        }
    }

    @Test fun backgroundResumesOnIdleEventAndRechecksAdmissionAfterQueueing() = runBlocking {
        val idle = MutableStateFlow(true)
        val firstAdmissionChecked = CompletableDeferred<Unit>()
        val scheduler = BrowseLoadScheduler(
            maxConcurrent = 1,
            idle = { idle.value.also { firstAdmissionChecked.complete(Unit) } },
            awaitBackgroundAdmission = { priority ->
                combine(idle, priority) { ready, demand -> ready || demand != BrowseLoadPriority.BACKGROUND }
                    .first { it }
            },
        )
        val occupied = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val active = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("active", BrowseLoadPriority.VISIBLE) {
                occupied.complete(Unit)
                release.await()
            }
        }
        occupied.await()
        val background = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("background", BrowseLoadPriority.BACKGROUND) { "done" }
        }
        firstAdmissionChecked.await()
        idle.value = false
        release.complete(Unit)
        active.await()
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("visible", BrowseLoadPriority.VISIBLE) { "ready" }
        }
        assertEquals("ready", withTimeout(2_000) { visible.await() })
        org.junit.Assert.assertFalse(background.isCompleted)
        idle.value = true
        assertEquals("done", withTimeout(2_000) { background.await() })
    }

    @Test fun coldStartHomeRequestsCannotOccupyTheLastVisibleSlot() = runBlocking {
        val gate = BrowseLoadGate(limit = 2)
        val firstStarted = CompletableDeferred<Unit>()
        val releaseHome = CompletableDeferred<Unit>()
        val firstHome = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.HOME }) {
                firstStarted.complete(Unit)
                releaseHome.await()
            }
        }
        firstStarted.await()
        val secondHome = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.HOME }) { "home-done" }
        }
        val opened = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.VISIBLE }) { "view-ready" }
        }
        assertEquals("view-ready", withTimeout(2_000) { opened.await() })
        releaseHome.complete(Unit)
        assertEquals("home-done", withTimeout(2_000) { secondHome.await() })
        firstHome.await()
    }

    @Test fun idleWaitingBackgroundNeverOccupiesTheVisiblePermit() = runBlocking {
        val scheduler = BrowseLoadScheduler(
            maxConcurrent = 1,
            idle = { false },
            awaitBackgroundAdmission = { priority -> priority.first { it != BrowseLoadPriority.BACKGROUND } },
        )
        val background = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("background-only", BrowseLoadPriority.BACKGROUND) {
                error("Idle-waiting work should never run")
            }
        }
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("visible-screen", BrowseLoadPriority.VISIBLE) { "ready" }
        }
        assertEquals("ready", withTimeout(2_000) { visible.await() })
        background.cancelAndJoin()
        assertEquals(0, scheduler.inFlightCount)
    }

    @Test fun extraVisibleSlotsRemainAvailableWhenHomeHasTwoSlowRequests() = runBlocking {
        val gate = BrowseLoadGate(limit = 4)
        val started = CompletableDeferred<Unit>()
        val releaseHome = CompletableDeferred<Unit>()
        val activeHome = (1..2).map { index ->
            async(start = CoroutineStart.UNDISPATCHED) {
                gate.withPermit({ BrowseLoadPriority.HOME }) {
                    if (index == 2) started.complete(Unit)
                    releaseHome.await()
                }
            }
        }
        started.await()
        val queuedHome = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.HOME }) { "home" }
        }
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withPermit({ BrowseLoadPriority.VISIBLE }) { "grid" }
        }
        assertEquals("grid", withTimeout(2_000) { visible.await() })
        org.junit.Assert.assertFalse(queuedHome.isCompleted)
        releaseHome.complete(Unit)
        activeHome.forEach { it.await() }
        assertEquals("home", withTimeout(2_000) { queuedHome.await() })
    }

    @Test fun sharedProviderWorkRunsOnIoInsteadOfCallersMainThread() = runBlocking {
        val caller = Thread.currentThread().name
        val worker = BrowseLoadScheduler().load("grid:page", BrowseLoadPriority.VISIBLE) {
            Thread.currentThread().name
        }
        org.junit.Assert.assertNotEquals(caller, worker)
    }

    @Test fun departedVisibleConsumerDoesNotLendPriorityToBackgroundWork() = runBlocking {
        val idle = MutableStateFlow(false)
        val scheduler = BrowseLoadScheduler(
            maxConcurrent = 1,
            idle = { idle.value },
            awaitBackgroundAdmission = { priority ->
                combine(idle, priority) { ready, demand -> ready || demand != BrowseLoadPriority.BACKGROUND }
                    .first { it }
            },
        )
        val occupied = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val blocker = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("blocker", BrowseLoadPriority.VISIBLE) { occupied.complete(Unit); release.await() }
        }
        occupied.await()
        val background = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("shared", BrowseLoadPriority.BACKGROUND) { "background" }
        }
        val visible = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load<String>("shared", BrowseLoadPriority.VISIBLE) { error("duplicate") }
        }
        visible.cancelAndJoin()
        release.complete(Unit)
        blocker.await()
        assertEquals("new foreground", withTimeout(2_000) {
            scheduler.load("new", BrowseLoadPriority.VISIBLE) { "new foreground" }
        })
        org.junit.Assert.assertFalse(background.isCompleted)
        idle.value = true
        assertEquals("background", withTimeout(2_000) { background.await() })
        assertEquals(0, scheduler.inFlightCount)
    }

    @Test fun lastConsumerCancelsUnusedWork() = runBlocking {
        val scheduler = BrowseLoadScheduler()
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            scheduler.load("retired", BrowseLoadPriority.HOME) {
                started.complete(Unit)
                never.await()
            }
        }
        started.await()
        pending.cancelAndJoin()
        assertEquals(0, scheduler.inFlightCount)
        assertEquals("next", scheduler.load("retired", BrowseLoadPriority.VISIBLE) { "next" })
    }
}

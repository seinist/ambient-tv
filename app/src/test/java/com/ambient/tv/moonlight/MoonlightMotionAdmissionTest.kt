package com.ambient.tv.moonlight

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MoonlightMotionAdmissionTest {
    @Test fun satisfiedOrIdleDemandDoesNotPoll() = runTest {
        var refreshes = 0
        reconcileMoonlightMotion({ true }, { refreshes++; false }, { error("unexpected stop") })
        advanceTimeBy(10_000)
        assertEquals(1, refreshes)
    }

    @Test fun registrationGapRetriesUntilSatisfied() = runTest {
        var refreshes = 0
        launch {
            reconcileMoonlightMotion({ true }, { ++refreshes < 3 }, { error("unexpected stop") })
        }
        runCurrent()
        assertEquals(1, refreshes)
        advanceTimeBy(250)
        runCurrent()
        assertEquals(2, refreshes)
        advanceTimeBy(250)
        runCurrent()
        advanceTimeBy(10_000)
        assertEquals(3, refreshes)
    }

    @Test fun lifecycleRevocationStopsBeforeAnotherRetry() = runTest {
        var allowed = true
        var refreshes = 0
        var stops = 0
        launch { reconcileMoonlightMotion({ allowed }, { refreshes++; true }, { stops++ }) }
        runCurrent()
        allowed = false
        advanceTimeBy(250)
        runCurrent()
        assertEquals(1, refreshes)
        assertEquals(1, stops)
    }

    @Test fun newerEventCanCancelPendingRetry() = runTest {
        var refreshes = 0
        val job = launch {
            reconcileMoonlightMotion({ true }, { refreshes++; true }, {})
        }
        runCurrent()
        job.cancelAndJoin()
        advanceTimeBy(10_000)
        assertEquals(1, refreshes)
    }

    @Test fun ownershipEventsWakeOnlyTheCurrentDemand() = runTest {
        val local = MutableStateFlow(0L)
        val native = MutableStateFlow(0L)
        var allowed = false
        var refreshes = 0
        var stops = 0
        val collector = launch {
            combine(local, native) { _, _ -> Unit }.collectLatest {
                reconcileMoonlightMotion({ allowed }, { refreshes++; false }, { stops++ })
            }
        }
        runCurrent()
        assertEquals(1, stops)
        allowed = true
        local.value++
        runCurrent()
        assertEquals(1, refreshes)
        native.value++
        runCurrent()
        assertEquals(2, refreshes)
        advanceTimeBy(10_000)
        assertEquals(2, refreshes)
        allowed = false
        local.value++
        runCurrent()
        assertEquals(2, stops)
        collector.cancelAndJoin()
    }
}

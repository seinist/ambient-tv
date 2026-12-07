package com.ambient.tv.data.browse

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrowsePressurePolicyTest {
    @Test fun thermalHysteresisDoesNotOscillateAtModerateOrTrustUnknownStatus() {
        val policy = BrowsePressurePolicy { 1_000L }
        assertEquals(0L, policy.delayMs())
        assertFalse(policy.thermalStatus(2))
        assertTrue(policy.thermalStatus(3))
        assertNull(policy.delayMs())
        assertFalse(policy.thermalStatus(2))
        assertFalse(policy.thermalStatus(-1))
        assertFalse(policy.thermalStatus(7))
        assertNull(policy.delayMs())
        assertFalse(policy.thermalStatus(6))
        assertTrue(policy.thermalStatus(1))
        assertEquals(0L, policy.delayMs())
    }

    @Test fun memoryHoldIsBoundedExtensibleAndIgnoresLifecycleTrim() {
        var clock = 1_000L
        val policy = BrowsePressurePolicy { clock }
        for (level in listOf(0, 5, 20, 100)) assertFalse(policy.memoryTrim(level))
        assertTrue(policy.memoryTrim(40))
        assertEquals(10_000L, policy.delayMs())
        assertFalse(policy.memoryTrim(10))
        clock += 5_000L
        assertTrue(policy.memoryTrim(15))
        assertEquals(30_000L, policy.delayMs())
        assertFalse(policy.memoryTrim(10))
        clock += 29_999L
        assertEquals(1L, policy.delayMs())
        clock++
        assertEquals(0L, policy.delayMs())
    }

    @Test fun admissionWaitsForLatestOfNavigationAndPressureDeadlines() = runTest {
        val clock = { 100_000L + currentTime }
        val window = BrowseQuietWindow(clock)
        val policy = BrowsePressurePolicy(clock)
        val external = MutableStateFlow(false)
        val promoted = MutableStateFlow(false)
        policy.memoryTrim(10)
        window.interact()
        var admitted = false
        val job = launch {
            window.awaitAdmission(1_500L, external, promoted, ready = { true }, additionalDelayMs = policy::delayMs)
            admitted = true
        }
        runCurrent()
        advanceTimeBy(9_000)
        window.interact()
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertFalse(admitted)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(admitted)
        assertTrue(job.isCompleted)
    }

    @Test fun severePressureWaitsForRecoveryAndVisiblePromotionBypassesIt() = runTest {
        val clock = { 100_000L + currentTime }
        val window = BrowseQuietWindow(clock)
        val policy = BrowsePressurePolicy(clock)
        val external = MutableStateFlow(false)
        val promoted = MutableStateFlow(false)
        policy.thermalStatus(3)
        val recovered = launch {
            window.awaitAdmission(0L, external, promoted, ready = { true }, additionalDelayMs = policy::delayMs)
        }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertFalse(recovered.isCompleted)
        assertFalse(policy.thermalStatus(2))
        window.signal()
        runCurrent()
        assertFalse(recovered.isCompleted)
        assertTrue(policy.thermalStatus(1))
        window.signal()
        runCurrent()
        assertTrue(recovered.isCompleted)

        policy.thermalStatus(4)
        val visible = launch {
            window.awaitAdmission(0L, external, promoted, ready = { true }, additionalDelayMs = policy::delayMs)
        }
        runCurrent()
        assertFalse(visible.isCompleted)
        promoted.value = true
        runCurrent()
        assertTrue(visible.isCompleted)
        assertNull(policy.delayMs())

        promoted.value = false
        val cancelled = launch {
            window.awaitAdmission(0L, external, promoted, ready = { true }, additionalDelayMs = policy::delayMs)
        }
        runCurrent()
        cancelled.cancelAndJoin()
        assertEquals(0, external.subscriptionCount.value)
        assertEquals(0, promoted.subscriptionCount.value)
    }
}

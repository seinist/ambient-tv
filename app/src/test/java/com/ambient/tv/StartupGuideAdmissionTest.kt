package com.ambient.tv

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupGuideAdmissionTest {
    @Test fun unusedProcessProviderIsNotConstructedUntilConfiguredAndStartsOnce() = runTest {
        val configured = MutableStateFlow(false)
        var starts = 0
        val job = launch { startConfiguredProvider(configured.map { Unit }, { configured.value }) { starts++ } }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(0, starts)
        configured.value = true
        runCurrent()
        assertEquals(1, starts)
        assertTrue(job.isCompleted)
        configured.value = false
        configured.value = true
        runCurrent()
        assertEquals(1, starts)
        assertEquals(0, configured.subscriptionCount.value)
    }

    @Test fun providerGateRechecksAfterDeliveryAndRetiresOnCancellation() = runTest {
        val configured = MutableStateFlow(true)
        var checks = 0
        var starts = 0
        val job = launch {
            startConfiguredProvider(configured.map { Unit }, {
                if (++checks == 2) configured.value = false
                configured.value
            }) { starts++ }
        }
        runCurrent()
        assertEquals(0, starts)
        assertFalse(job.isCompleted)
        job.cancelAndJoin()
        assertEquals(0, configured.subscriptionCount.value)
        assertEquals(0, starts)
    }

    @Test fun disabledProviderDoesNotPollAndStartsOnlyWhenIdleAfterEnable() = runTest {
        val configured = MutableStateFlow(false)
        val idle = MutableStateFlow(false)
        var waits = 0
        var admitted = false
        val job = launch {
            awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, { idle.value }) {
                waits++
                idle.first { it }
            }
            admitted = true
        }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(0, waits)
        assertFalse(admitted)
        configured.value = true
        runCurrent()
        assertEquals(1, waits)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, waits)
        assertFalse(admitted)
        idle.value = true
        runCurrent()
        assertTrue(admitted)
        assertTrue(job.isCompleted)
    }

    @Test fun disablingDuringIdleWaitCancelsSubscriptionUntilReenabled() = runTest {
        val configured = MutableStateFlow(true)
        val idle = MutableStateFlow(false)
        var waits = 0
        val job = launch {
            awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, { idle.value }) {
                waits++
                idle.first { it }
            }
        }
        runCurrent()
        assertEquals(1, idle.subscriptionCount.value)
        configured.value = false
        runCurrent()
        assertEquals(0, idle.subscriptionCount.value)
        idle.value = true
        advanceTimeBy(60_000)
        runCurrent()
        assertFalse(job.isCompleted)
        assertEquals(1, waits)
        configured.value = true
        runCurrent()
        assertTrue(job.isCompleted)
        assertEquals(0, idle.subscriptionCount.value)
        assertEquals(0, configured.subscriptionCount.value)
    }

    @Test fun alreadyConfiguredIdleProviderAdmitsAndCancellationDisposesWait() = runTest {
        val configured = MutableStateFlow(true)
        awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, { true }, {})
        assertEquals(0, configured.subscriptionCount.value)
        configured.value = false
        val waiting = launch {
            awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, { error("Disabled") }) {
                error("Disabled")
            }
        }
        runCurrent()
        assertEquals(1, configured.subscriptionCount.value)
        waiting.cancelAndJoin()
        assertEquals(0, configured.subscriptionCount.value)
    }

    @Test fun initialSubscriptionReadCatchesConfigurationChangeBeforeRegistration() = runTest {
        var configured = false
        val changes = kotlinx.coroutines.flow.flow {
            configured = true
            emit(Unit)
        }
        awaitStartupGuideAdmission(changes, { configured }, { true }, {})
        assertTrue(configured)
    }

    @Test fun rechecksConfigurationBeforeAdmittingAfterIdleProbe() = runTest {
        val configured = MutableStateFlow(true)
        var idleChecks = 0
        val job = launch {
            awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, {
                idleChecks++
                if (idleChecks == 1) configured.value = false
                true
            }, {})
        }
        runCurrent()
        assertFalse(job.isCompleted)
        configured.value = true
        runCurrent()
        assertTrue(job.isCompleted)
        assertTrue(idleChecks >= 2)
    }

    @Test fun idleLostDuringDeliveryWaitsAgainWithoutAnotherSettingsChange() = runTest {
        val configured = MutableStateFlow(true)
        val idle = MutableStateFlow(true)
        var checks = 0
        val job = launch {
            awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, {
                if (++checks == 2) idle.value = false
                idle.value
            }, { idle.first { it } })
        }
        runCurrent()
        assertFalse(job.isCompleted)
        idle.value = true
        runCurrent()
        assertTrue(job.isCompleted)
    }
}

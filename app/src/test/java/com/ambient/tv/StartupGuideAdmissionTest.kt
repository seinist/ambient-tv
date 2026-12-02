package com.ambient.tv

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupGuideAdmissionTest {
    @Test fun disabledProviderDoesNotPollAndStartsOnlyWhenIdleAfterEnable() = runTest {
        val configured = MutableStateFlow(false)
        var idle = false
        var checks = 0
        var admitted = false
        val job = launch {
            awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, { checks++; idle })
            admitted = true
        }
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(0, checks)
        assertFalse(admitted)
        configured.value = true
        runCurrent()
        assertEquals(1, checks)
        assertFalse(admitted)
        idle = true
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(admitted)
        assertTrue(job.isCompleted)
    }

    @Test fun disablingDuringIdleWaitSuspendsUntilReenabled() = runTest {
        val configured = MutableStateFlow(true)
        var idle = false
        var checks = 0
        var admitted = false
        val job = launch {
            awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, { checks++; idle })
            admitted = true
        }
        runCurrent()
        assertEquals(1, checks)
        configured.value = false
        idle = true
        advanceTimeBy(60_000)
        runCurrent()
        assertFalse(admitted)
        assertEquals(1, checks)
        configured.value = true
        runCurrent()
        assertTrue(admitted)
        assertTrue(job.isCompleted)
    }

    @Test fun alreadyConfiguredIdleProviderAdmitsImmediatelyAndCancellationDisposesWait() = runTest {
        val configured = MutableStateFlow(true)
        var checks = 0
        awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, { checks++; true })
        assertEquals(1, checks)
        configured.value = false
        val waiting = launch {
            awaitStartupGuideAdmission(configured.map { Unit }, { configured.value }, { error("Disabled") })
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
        awaitStartupGuideAdmission(changes, { configured }, { true }, { error("Should not poll") })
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
            })
        }
        runCurrent()
        assertFalse(job.isCompleted)
        configured.value = true
        runCurrent()
        assertTrue(job.isCompleted)
        assertEquals(2, idleChecks)
    }
}

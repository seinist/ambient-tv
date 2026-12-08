package com.ambient.tv.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncWizardStepsTest {
    @Test
    fun accountsStepOnlyWhenAccountsAreSent() {
        assertEquals(listOf(SyncStep.TARGET, SyncStep.CONTENT, SyncStep.REVIEW), syncSteps(navSounds = false, includeAccounts = false))
        assertEquals(SyncStep.entries.toList(), syncSteps(navSounds = false, includeAccounts = true))
    }

    @Test
    fun soundsOnlyTransferSkipsTheContentChoice() {
        assertEquals(listOf(SyncStep.TARGET, SyncStep.REVIEW), syncSteps(navSounds = true, includeAccounts = false))
    }

    @Test
    fun aStepThatNoLongerAppliesFallsToTheNextOne() {
        val steps = syncSteps(navSounds = false, includeAccounts = false)
        assertEquals(2, syncStepIndex(steps, SyncStep.ACCOUNTS))
        assertEquals(1, syncStepIndex(steps, SyncStep.CONTENT))
        assertEquals(1, syncStepIndex(listOf(SyncStep.TARGET, SyncStep.REVIEW), SyncStep.CONTENT))
    }

    @Test
    fun nextNeedsADeviceAndAnAccount() {
        assertFalse(syncStepReady(SyncStep.TARGET, hasTarget = false, accountsReady = true))
        assertTrue(syncStepReady(SyncStep.TARGET, hasTarget = true, accountsReady = false))
        assertFalse(syncStepReady(SyncStep.ACCOUNTS, hasTarget = true, accountsReady = false))
        assertTrue(syncStepReady(SyncStep.CONTENT, hasTarget = false, accountsReady = false))
    }
}

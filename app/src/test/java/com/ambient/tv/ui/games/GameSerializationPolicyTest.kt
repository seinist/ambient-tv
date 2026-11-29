package com.ambient.tv.ui.games

import org.junit.Assert.*
import org.junit.Test

class GameSerializationPolicyTest {
    @Test fun incompleteOrVariableStatesRemainUsefulForManualSavesButNotFrameExactFeatures() {
        for (quirk in listOf(GameSerializationPolicy.INCOMPLETE, GameSerializationPolicy.VARIABLE_SIZE)) {
            val policy = GameSerializationPolicy(quirk)
            assertTrue(policy.persistentStates)
            assertFalse(policy.frameExact)
        }
    }

    @Test fun acceptedStateIsNotRolledBack() {
        val requested = byteArrayOf(1)
        val previous = byteArrayOf(2)
        val attempts = mutableListOf<ByteArray>()
        assertEquals(GameStateRestoreResult.RESTORED, restoreGameState(requested, previous) {
            attempts.add(it); true
        })
        assertEquals(listOf(requested), attempts)
    }

    @Test fun rejectionOrExceptionRestoresThePreviousCheckpoint() {
        val requested = byteArrayOf(1)
        val previous = byteArrayOf(2)
        for (throws in listOf(false, true)) {
            val attempts = mutableListOf<ByteArray>()
            assertEquals(GameStateRestoreResult.REJECTED, restoreGameState(requested, previous) {
                attempts.add(it)
                if (it === requested && throws) error("Core rejected the state")
                it === previous
            })
            assertEquals(listOf(requested, previous), attempts)
        }
    }

    @Test fun failedRollbackRequiresRecoveryRatherThanResuming() {
        assertEquals(GameStateRestoreResult.RECOVERY_FAILED,
            restoreGameState(byteArrayOf(1), byteArrayOf(2)) { false })
    }

    @Test fun singleSessionStatesMustNeverBeOfferedAsPersistentCheckpoints() {
        val policy = GameSerializationPolicy(GameSerializationPolicy.SINGLE_SESSION)
        assertFalse(policy.persistentStates)
        assertFalse(policy.frameExact)
    }

    @Test fun initializationRequirementAllowsRetryWithoutDisablingSupportedFeatures() {
        val policy = GameSerializationPolicy(GameSerializationPolicy.MUST_INITIALIZE)
        assertTrue(policy.mustInitialize)
        assertTrue(policy.persistentStates)
        assertTrue(policy.frameExact)
        assertFalse(GameSerializationPolicy().mustInitialize)
    }
}

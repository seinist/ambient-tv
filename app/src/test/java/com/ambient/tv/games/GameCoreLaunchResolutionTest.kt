package com.ambient.tv.games

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GameCoreLaunchResolutionTest {
    private val system = checkNotNull(GameSystems.byId("snes"))
    private val preferred = checkNotNull(system.core("snes9x2010"))
    private val fallback = system.core

    @Test fun signedFallbackIsPreferredOverUnnecessaryConsent() = runBlocking {
        val attempts = mutableListOf<GameCore>()
        val result = resolveGameCoreLaunch(listOf(preferred, fallback)) { core ->
            attempts += core
            if (core == preferred) throw GameCoreBuildbotConsentRequired("preferred absent")
            GameCoreSource.AMBIENT
        }
        assertEquals(GameCoreLaunchResolution.Ready(fallback, GameCoreSource.AMBIENT), result)
        assertEquals(listOf(preferred, fallback), attempts)
    }

    @Test fun successfulFirstCandidateDoesNotProbeAnother() = runBlocking {
        for (source in GameCoreSource.regular) {
            val result = resolveGameCoreLaunch(listOf(preferred, fallback)) { core ->
                assertEquals(preferred, core)
                source
            }
            assertEquals(GameCoreLaunchResolution.Ready(preferred, source), result)
        }
    }

    @Test fun allAbsentCandidatesRetainPreferredConsentAndPinnedCoreNeverChanges() = runBlocking {
        for (candidates in listOf(listOf(preferred), listOf(preferred, fallback))) {
            val attempts = mutableListOf<GameCore>()
            val result = resolveGameCoreLaunch(candidates) { core ->
                attempts += core
                throw GameCoreBuildbotConsentRequired(core.id)
            }
            assertEquals(GameCoreLaunchResolution.Consent(preferred, preferred.id), result)
            assertEquals(candidates, attempts)
        }
    }

    @Test fun integrityTransportAndCancellationErrorsDoNotTriggerFallbackOrConsent() = runBlocking {
        for (error in listOf(GameCoreSignatureException("signature"), IOException("network"),
            GameCoreIncompatibleException("incompatible"), CancellationException("cancelled"))) {
            for (failFirst in listOf(false, true)) {
                val attempts = mutableListOf<GameCore>()
                val failure = runCatching {
                    resolveGameCoreLaunch(listOf(preferred, fallback)) { core ->
                        attempts += core
                        if (failFirst || core == fallback) throw error
                        throw GameCoreBuildbotConsentRequired("preferred absent")
                    }
                }.exceptionOrNull()
                assertSame(error, failure)
                assertEquals(if (failFirst) listOf(preferred) else listOf(preferred, fallback), attempts)
            }
        }
    }
}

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
        val result = resolveGameCoreLaunch(listOf(preferred, fallback), "arm64-v8a") { core ->
            attempts += core
            if (core == preferred) throw GameCoreBuildbotConsentRequired("preferred absent")
            GameCoreSource.AMBIENT
        }
        assertEquals(GameCoreLaunchResolution.Ready(fallback, GameCoreSource.AMBIENT), result)
        assertEquals(listOf(preferred, fallback), attempts)
    }

    @Test fun successfulFirstCandidateDoesNotProbeAnother() = runBlocking {
        for (source in GameCoreSource.regular) {
            val result = resolveGameCoreLaunch(listOf(preferred, fallback), "arm64-v8a") { core ->
                assertEquals(preferred, core)
                source
            }
            assertEquals(GameCoreLaunchResolution.Ready(preferred, source), result)
        }
    }

    @Test fun allAbsentCandidatesRetainPreferredConsentAndPinnedCoreNeverChanges() = runBlocking {
        for (candidates in listOf(listOf(preferred), listOf(preferred, fallback))) {
            val attempts = mutableListOf<GameCore>()
            val result = resolveGameCoreLaunch(candidates, "arm64-v8a") { core ->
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
                    resolveGameCoreLaunch(listOf(preferred, fallback), "arm64-v8a") { core ->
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

    @Test fun firmwareAndAbiAreCheckedBeforeSourceAndOnlyAsNeeded() = runBlocking {
        val incompatible = preferred.copy(supportedAbis = setOf("x86"))
        val firmware = mutableListOf<GameCore>()
        val network = mutableListOf<GameCore>()
        val result = resolveGameCoreLaunch(listOf(incompatible, preferred, fallback), "arm64-v8a",
            missingFirmware = { core -> firmware += core; if (core == preferred) "bios.bin" else null }) { core ->
            network += core
            GameCoreSource.AMBIENT
        }
        assertEquals(GameCoreLaunchResolution.Ready(fallback, GameCoreSource.AMBIENT), result)
        assertEquals(listOf(preferred, fallback), firmware)
        assertEquals(listOf(fallback), network)

        val noAbi = resolveGameCoreLaunch(listOf(incompatible), "arm64-v8a",
            missingFirmware = { error("must not check firmware") }) { error("must not resolve source") }
        assertEquals(GameCoreLaunchResolution.NoAbi(incompatible), noAbi)

        val noFirmware = resolveGameCoreLaunch(listOf(preferred, fallback), "arm64-v8a",
            missingFirmware = { it.id + ".bin" }) { error("must not resolve source") }
        assertEquals(GameCoreLaunchResolution.MissingFirmware(preferred, preferred.id + ".bin"), noFirmware)

        val exact = resolveGameCoreLaunch(listOf(preferred), "arm64-v8a", GameCoreSource.BUILDBOT,
            missingFirmware = { null }) { error("exact origin must not resolve source") }
        assertEquals(GameCoreLaunchResolution.Ready(preferred, GameCoreSource.BUILDBOT), exact)

        val unsupportedOrigin = resolveGameCoreLaunch(listOf(preferred), "armeabi-v7a", GameCoreSource.OPTIMIZED_A57,
            missingFirmware = { error("must not check firmware") }) { error("must not resolve source") }
        assertEquals(GameCoreLaunchResolution.Incompatible(preferred), unsupportedOrigin)

        val firstReady = resolveGameCoreLaunch(listOf(preferred, fallback), "arm64-v8a",
            missingFirmware = { assertEquals(preferred, it); null }) { GameCoreSource.AMBIENT }
        assertEquals(GameCoreLaunchResolution.Ready(preferred, GameCoreSource.AMBIENT), firstReady)
    }

    @Test fun consentRemainsAvailableWhenOtherCoreNeedsFirmware() = runBlocking {
        val result = resolveGameCoreLaunch(listOf(preferred, fallback), "arm64-v8a",
            missingFirmware = { if (it == fallback) "missing.bin" else null }) {
            assertEquals(preferred, it)
            throw GameCoreBuildbotConsentRequired("absent")
        }
        assertEquals(GameCoreLaunchResolution.Consent(preferred, "absent"), result)
    }
}

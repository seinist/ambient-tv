package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test

class GameCoreResolverTest {
    private val system = GameSystems.byId("snes")!!

    @Test fun allPublishedApplicableVariantsParticipateWithoutExperimentGate() {
        val core = system.core("snes9x2010")!!
        val builds = GameCoreResolver.builds(core, "arm64-v8a", GameCoreStrategy.PERFORMANCE, true)
        assertTrue(GameCoreSource.AMBIENT in builds)
        assertTrue(GameCoreSource.BUILDBOT in builds)
        assertTrue(GameCoreSource.OPTIMIZED in builds)
        assertTrue(GameCoreSource.OPTIMIZED_A57 in builds)
        assertFalse(GameCoreSource.CITRA_ARM64_JIT in builds)
        assertFalse(GameCoreSource.OPTIMIZED_A57 in GameCoreResolver.builds(core, "arm64-v8a", GameCoreStrategy.PERFORMANCE, false))
    }

    @Test fun oneSessionSelectionAcceptsOriginalAndOptimizedButRejectsUnknown() {
        for (source in GameCoreSource.regular) {
            val selection = GameCoreExperiment("snes9x", source)
            assertEquals(selection, GameCoreExperiment.fromSelectionKey(selection.key))
        }
        assertNull(GameCoreExperiment.fromSelectionKey("snes9x:bogus"))
    }

    @Test fun exactGameSelectionOverridesSystemAndInheritanceRestoresIt() {
        val core = system.core("snes9x2010")!!
        val state = GameSettingsState()
            .withSystemCoreSelection(system, core, GameCoreSource.OPTIMIZED)
        val own = state.withGameCoreSelection(system, "game", system.core, GameCoreSource.BUILDBOT)
        assertEquals(system.core, own.gameCore(system, "game"))
        assertEquals(GameCoreSource.BUILDBOT, own.gameCoreSource(system, "game"))
        assertTrue(own.exactGameCoreSource(system, "game"))
        val inherited = own.withGameCoreSelection(system, "game", null, null)
        assertEquals(core, inherited.gameCore(system, "game"))
        assertEquals(GameCoreSource.OPTIMIZED, inherited.gameCoreSource(system, "game"))
        assertTrue(inherited.exactGameCoreSource(system, "game"))
    }

    @Test fun automaticGameOverridesPinnedSystemButManualChoiceWins() {
        val core = system.core("snes9x2010")!!
        val state = GameSettingsState().withCoreStrategy(GameCoreStrategy.ACCURACY)
            .withSystemCoreSelection(system, core, GameCoreSource.OPTIMIZED)
        val automatic = state.withGameCoreSelection(system, "game", null, GameCoreSource.AUTO)
        assertEquals("bsnes", automatic.automaticCoreCandidates(system, "game", "sfc").first().id)
        assertFalse(automatic.exactGameCoreSource(system, "game"))
        val manual = automatic.withGameCoreSelection(system, "game", core, GameCoreSource.AUTO)
        assertEquals(listOf(core), manual.automaticCoreCandidates(system, "game", "sfc"))
    }

    @Test fun malformedStoredSourceDoesNotBecomeAnExplicitAutomaticOverride() {
        val state = GameSettingsState(mapOf("gamecoresource.game" to "invalid"))
            .withSystemCoreSelection(system, system.core, GameCoreSource.BUILDBOT)
        assertNull(state.ownGameCoreSource("game"))
        assertEquals(GameCoreSource.BUILDBOT, state.gameCoreSource(system, "game"))
    }

    @Test fun automaticStrategyRetainsDefaultForUnknownContentAndFiltersAbi() {
        assertEquals(system.core, GameCoreResolver.cores(system, GameCoreStrategy.ACCURACY, "zip").first())
        val core = system.core
        val builds = GameCoreResolver.builds(core, "armeabi-v7a", GameCoreStrategy.PERFORMANCE, true)
        assertFalse(GameCoreSource.OPTIMIZED_A57 in builds)
    }
    @Test fun everyRegisteredCoreUsesOnlyThreeSignedAutomaticProfiles() {
        for (core in GameSystems.cores) {
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
                for (strategy in GameCoreStrategy.entries) {
                    for (a57 in listOf(false, true)) {
                        val applicable = core.supportedAbis.isEmpty() || abi in core.supportedAbis
                        val tuned = abi == "arm64-v8a" && a57
                        val standard = listOf(GameCoreSource.AMBIENT, GameCoreSource.OPTIMIZED) +
                            listOfNotNull(GameCoreSource.OPTIMIZED_A57.takeIf { tuned })
                        val performance = listOfNotNull(GameCoreSource.OPTIMIZED_A57.takeIf { tuned }) +
                            listOf(GameCoreSource.OPTIMIZED, GameCoreSource.AMBIENT)
                        val expected = if (!applicable) emptyList() else
                            (if (strategy == GameCoreStrategy.PERFORMANCE) performance else standard) +
                                GameCoreSource.BUILDBOT
                        assertEquals("${core.id}/$abi/$strategy/a57=$a57", expected,
                            GameCoreResolver.builds(core, abi, strategy, a57))
                    }
                }
            }
        }
    }

}

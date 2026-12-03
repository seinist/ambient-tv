package com.ambient.tv.games

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

/** Folding the retired app-wide core source must not change which build any system or game resolves. */
class GameGlobalCoreSourceFoldTest {
    private val gameKey = "a".repeat(40)

    private fun assertSameResolution(before: GameSettingsState, after: GameSettingsState) {
        for (system in GameSystems.all) {
            assertEquals(system.id, before.systemCoreSource(system), after.systemCoreSource(system))
            assertEquals(system.id, before.exactSystemCoreSource(system), after.exactSystemCoreSource(system))
            assertEquals(system.id, before.systemCore(system), after.systemCore(system))
            assertEquals(system.id, before.gameCoreSource(system, gameKey), after.gameCoreSource(system, gameKey))
            assertEquals(system.id, before.gameCore(system, gameKey), after.gameCore(system, gameKey))
            assertEquals(system.id, before.exactGameCoreSource(system, gameKey), after.exactGameCoreSource(system, gameKey))
        }
        assertEquals(before.coreStrategy, after.coreStrategy)
    }

    @Test
    fun everyGlobalSourceKeepsTheResolvedBuilds() {
        val doom = GameSystems.byId("doom")!!
        val sources = GameCoreSource.regular + listOf(GameCoreSource.HOTPATHS, GameCoreSource.TUNE_A57)
        for (global in sources) for (own in listOf<GameCoreSource?>(null) + GameCoreSource.regular) {
            val values = buildMap {
                put("core_source", global.key)
                put("syscore.doom", doom.cores.last().id)
                put("syscoreexact.doom", "1")
                own?.let { put("syscoresource.doom", it.key) }
                put("syscoresource.quake", "not-a-source")
                put("syscoreexact.quake", "1")
                put("gamecoresource.$gameKey", GameCoreSource.OPTIMIZED.key)
                put("rumble", "0")
            }
            val before = GameSettingsState(values).migrateCoreSource()
            val after = before.foldGlobalCoreSource()
            assertFalse("core_source" in after.values)
            assertEquals("0", after.values["rumble"])
            assertSameResolution(before, after)
            assertSame(after, after.foldGlobalCoreSource())
        }
    }

    @Test
    fun nothingToFoldKeepsTheSameState() {
        val state = GameSettingsState(mapOf("syscoresource.doom" to GameCoreSource.OPTIMIZED.key))
        assertSame(state, state.foldGlobalCoreSource())
    }
}

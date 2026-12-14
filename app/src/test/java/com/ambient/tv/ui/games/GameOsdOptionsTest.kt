package com.ambient.tv.ui.games

import com.ambient.tv.games.GameStateEntry
import com.ambient.tv.games.GameStateKind
import com.ambient.tv.ui.player.OsdButton
import com.ambient.tv.ui.player.OsdPlayer
import com.ambient.tv.ui.player.osdButtonVisible
import com.ambient.tv.ui.player.osdHiddenAfterToggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameOsdOptionsTest {
    private val manual = GameStateEntry("m1", GameStateKind.MANUAL, 1, "core", "sha256:current", number = 1)

    private fun ready() = GameOsdAvailability(
        loaded = true, stateAvailable = true, frameExact = true,
        supportsCheats = true, supportsNetplay = true, achievements = true,
        discCount = 2, states = listOf(manual), coreId = "core", rewindAvailable = true, rewindHistoryFrames = 1200L,
    )

    @Test fun everyGameActionCanBeHiddenWithoutChangingVideoVisibility() {
        var hidden = setOf("MEDIA/EXIT", "YOUTUBE/NEXT")
        ready().buttons().forEach { button ->
            // This also covers optional actions that start hidden.
            hidden = osdHiddenAfterToggle(hidden, OsdPlayer.GAMES, button, visible = true)
            assertTrue(osdButtonVisible(button, OsdPlayer.GAMES, hidden))
            hidden = osdHiddenAfterToggle(hidden, OsdPlayer.GAMES, button, visible = false)
            assertFalse(osdButtonVisible(button, OsdPlayer.GAMES, hidden))
        }
        assertTrue(hidden.containsAll(setOf("MEDIA/EXIT", "YOUTUBE/NEXT")))
        assertTrue(osdButtonVisible(OsdButton.EXIT, OsdPlayer.YOUTUBE, hidden))
        OsdPlayer.GAMES.buttons.forEach { button ->
            hidden = osdHiddenAfterToggle(hidden, OsdPlayer.GAMES, button, visible = true)
        }
        assertEquals(setOf("MEDIA/EXIT", "YOUTUBE/NEXT"),
            hidden.filterNot { it.removePrefix("+").startsWith("GAMES/") || it.endsWith("/PERFORMANCE") }.toSet())
        OsdPlayer.GAMES.buttons.forEach { assertTrue(osdButtonVisible(it, OsdPlayer.GAMES, hidden)) }
    }

    @Test fun performanceToggleIsSharedAcrossPlayers() {
        val enabled = osdHiddenAfterToggle(emptySet(), OsdPlayer.GAMES, OsdButton.PERFORMANCE, true)
        OsdPlayer.entries.forEach { assertTrue(osdButtonVisible(OsdButton.PERFORMANCE, it, enabled)) }
        val disabled = osdHiddenAfterToggle(enabled, OsdPlayer.RADIO, OsdButton.PERFORMANCE, false)
        OsdPlayer.entries.forEach { assertFalse(osdButtonVisible(OsdButton.PERFORMANCE, it, disabled)) }
        assertTrue(disabled.isEmpty())
    }

    @Test fun supportedActionsUseTheSameOrderingAsTheSharedGameBar() {
        assertEquals(OsdPlayer.GAMES.buttons, ready().buttons())
        assertEquals(listOf(OsdButton.GAME_REWIND, OsdButton.GAME_RESET, OsdButton.EXIT,
            OsdButton.GAME_FAST_FORWARD, OsdButton.GAME_ACCELERATE, OsdButton.GAME_SAVE, OsdButton.GAME_LOAD,
            OsdButton.GAME_STATES), ready().buttons().take(8))
        val offered = ready().copy(achievements = false, discCount = 1).buttons()
        assertFalse(OsdButton.GAME_ACHIEVEMENTS in offered)
        assertFalse(OsdButton.GAME_DISC in offered)
        assertTrue(OsdButton.GAME_PICTURE in offered)
        assertTrue(OsdButton.GAME_CONTROLS in offered)
        assertTrue(OsdButton.EXIT in offered)
    }

    @Test fun unsupportedStateCoreStillAllowsManagingExistingFiles() {
        val actions = ready().copy(stateAvailable = false, frameExact = false,
            supportsCheats = false, supportsNetplay = false, rewindAvailable = false)
        val offered = actions.buttons()
        listOf(OsdButton.GAME_SAVE, OsdButton.GAME_LOAD,
            OsdButton.GAME_CHEATS, OsdButton.GAME_NETPLAY).forEach { assertFalse(it in offered) }
        assertTrue(OsdButton.GAME_STATES in offered)
        assertFalse(actions.canLoad(manual))
    }

    @Test fun hardcoreHidesLoadingCheatsRewindAndNewNetplayButKeepsSavingAndStateManagement() {
        val actions = ready().copy(hardcore = true)
        val offered = actions.buttons()
        listOf(OsdButton.GAME_CHEATS,
            OsdButton.GAME_NETPLAY).forEach { assertFalse(it in offered) }
        assertTrue(OsdButton.GAME_SAVE in offered)
        assertTrue(OsdButton.GAME_STATES in offered)
        assertFalse(actions.canLoad(manual))
    }

    @Test fun netplayHidesTimelineAndCoreMutationsButRetainsDisconnectPanel() {
        val actions = ready().copy(netplay = true)
        val offered = actions.buttons()
        listOf(OsdButton.GAME_CHEATS, OsdButton.GAME_CORE).forEach { assertFalse(it in offered) }
        assertTrue(OsdButton.GAME_SAVE in offered)
        assertTrue(OsdButton.GAME_STATES in offered)
        assertTrue(OsdButton.GAME_NETPLAY in offered)
        assertTrue(OsdButton.GAME_DISC in offered)
        assertFalse(actions.discs)
        assertTrue(actions.copy(stateAvailable = false, frameExact = false, directContent = true,
            supportsNetplay = false, hardcore = true).netplaySetup)
    }

    @Test fun busyAndNotReadyHideUnavailableOperationsWithoutRemovingExit() {
        for (actions in listOf(ready().copy(busy = true), ready().copy(loaded = false))) {
            val offered = actions.buttons()
            listOf(OsdButton.GAME_CORE,
                OsdButton.GAME_CHEATS, OsdButton.GAME_NETPLAY)
                .forEach { assertFalse(it in offered) }
            assertTrue(OsdButton.EXIT in offered)
            assertTrue(OsdButton.GAME_INFO in offered)
        }
        assertFalse(ready().copy(busy = true).manageStates)
        assertTrue(ready().copy(loaded = false).manageStates)
    }

    @Test fun stateCompatibilityUsesCoreIdentityNotBuildStamp() {
        val actions = ready()
        val legacy = manual.copy(coreStamp = "1024:1234")
        assertTrue(actions.canLoad(manual))
        assertTrue(actions.canLoad(legacy))
        assertFalse(actions.canLoad(manual.copy(coreId = "different-core")))
        assertTrue(actions.canLoad(manual.copy(coreStamp = "sha256:different")))
        assertTrue(actions.canLoad(manual.copy(coreStamp = "romm:other")))
        assertFalse(actions.copy(coreId = "").canLoad(manual))
    }

    @Test fun quickloadUsesNewestCompatibleManualRatherThanNewestIncompatibleOrAutoState() {
        val newer = manual.copy(id = "m2", createdAt = 2, number = 2)
        val newestIncompatible = manual.copy(id = "m3", createdAt = 3, coreId = "other-core", coreStamp = "sha256:other")
        val auto = manual.copy(id = "auto", kind = GameStateKind.AUTO, createdAt = 4)
        val undo = manual.copy(id = "undo", kind = GameStateKind.UNDO, createdAt = 5)
        val actions = ready().copy(states = listOf(newestIncompatible, auto, undo, manual, newer))
        assertEquals(newer, actions.latestLoadableManual)
        assertEquals(newestIncompatible.copy(coreId = "core"),
            actions.copy(states = listOf(newer, newestIncompatible.copy(coreId = "core"))).latestLoadableManual)
        assertTrue(actions.available(OsdButton.GAME_LOAD))
        assertNull(actions.copy(states = listOf(newestIncompatible, auto, undo)).latestLoadableManual)
        assertNull(actions.copy(hardcore = true).latestLoadableManual)
        assertNull(actions.copy(netplay = true).latestLoadableManual)
    }

    @Test fun unrecoveredStateAllowsResetAndLoadButNotTimelineMutations() {
        val actions = ready().copy(recoveryRequired = true)
        assertTrue(actions.reset)
        assertTrue(actions.canLoad(manual))
        assertFalse(actions.save)
        assertFalse(actions.rewind)
        assertFalse(actions.fastForward)
        assertFalse(actions.accelerate)
        assertFalse(actions.cheats)
        assertFalse(actions.netplaySetup)
        assertFalse(actions.discs)
        assertFalse(actions.coreOptions)
    }

    @Test fun loadRestrictionExplainsWhyStateCannotBeRestored() {
        assertNull(ready().loadBlockedReason(manual))
        assertEquals(com.ambient.tv.R.string.game_message_load_other_core,
            ready().loadBlockedReason(manual.copy(coreId = "different")))
        assertEquals(com.ambient.tv.R.string.game_message_hardcore_blocked,
            ready().copy(hardcore = true).loadBlockedReason(manual))
        assertEquals(com.ambient.tv.R.string.game_message_netplay_blocked,
            ready().copy(netplay = true).loadBlockedReason(manual))
        assertEquals(com.ambient.tv.R.string.game_state_load_unsupported,
            ready().copy(stateAvailable = false).loadBlockedReason(manual))
        assertEquals(com.ambient.tv.R.string.game_state_working,
            ready().copy(busy = true).loadBlockedReason(manual))
    }

    @Test fun rewindAndNetplayRespectTheirSpecificContracts() {
        for (actions in listOf(ready().copy(rewindAvailable = false), ready().copy(netplay = true), ready().copy(busy = true))) {
            assertFalse(actions.rewind)
            assertTrue(OsdButton.GAME_REWIND in actions.buttons())
            assertTrue(OsdButton.GAME_FAST_FORWARD in actions.buttons())
        }
        assertFalse(ready().copy(netplay = true).fastForward)
        assertFalse(ready().copy(busy = true).fastForward)
        assertFalse(ready().copy(rewindAvailable = false).rewind)
        assertFalse(ready().copy(frameExact = false).rewind)
        assertFalse(ready().copy(frameExact = false).netplaySetup)
        assertFalse(ready().copy(directContent = true).netplaySetup)
        assertFalse(ready().copy(supportsNetplay = false).netplaySetup)
        assertFalse(ready().copy(supportsCoreOptions = false).coreOptions)
        assertFalse(ready().available(OsdButton.SEEK))
        assertFalse(ready().copy(states = emptyList()).manageStates)
    }
    @Test fun timelineDirectionsUseConfirmedNativeBoundsAndAccelerationIsIndependent() {
        val live = ready()
        assertTrue(live.seekBack)
        assertFalse(live.fastForward)
        assertTrue(live.accelerate)
        val middle = live.copy(rewindShownFrames = 600L)
        assertTrue(middle.seekBack)
        assertTrue(middle.fastForward)
        val oldest = live.copy(rewindShownFrames = 1200L)
        assertFalse(oldest.seekBack)
        assertTrue(oldest.fastForward)
        val empty = live.copy(rewindAvailable = false, rewindHistoryFrames = 0L)
        assertFalse(empty.seekBack)
        assertFalse(empty.fastForward)
        assertTrue(empty.accelerate)
        assertFalse(oldest.copy(netplay = true).fastForward)
        assertFalse(oldest.copy(netplay = true).accelerate)
        assertFalse(middle.copy(previewPending = true).save)
        assertFalse(middle.copy(previewPending = true).load)
        assertTrue(middle.copy(previewPending = true).fastForward)
        assertFalse(osdButtonVisible(OsdButton.GAME_ACCELERATE, OsdPlayer.GAMES, emptySet()))
        assertTrue(OsdButton.GAME_ACCELERATE in empty.buttons())
    }
}

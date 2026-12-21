package com.ambient.tv.ui.navigation

import android.net.Uri
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ambient.tv.data.files.FileKeys
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.ManagedGameContentSource
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.TokenStore
import com.ambient.tv.ui.FULLSCREEN_ROUTES
import com.ambient.tv.ui.NO_VIEW_TRANSITION_ROUTES
import com.ambient.tv.games.GameContentPolicy
import com.ambient.tv.games.GameCoreExperiment
import com.ambient.tv.games.GameCoreSource
import com.ambient.tv.games.library.LibraryGame
import com.ambient.tv.data.local.MediaSelectionPreferences
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class GameDetailNavigationTest {
    @Test fun sourcePathsStayInOneEncodedDetailArgument() {
        val fileId = "files:NAS/Games/A&B #1?edition=EU|copy"
        val route = Destinations.gameDetail(fileId)
        assertEquals(fileId, Uri.decode(route.removePrefix("game_detail/")))
        assertEquals(1, route.count { it == '/' })
        assertTrue(Destinations.isDetailRoute(Destinations.GAME_DETAIL))
    }

    @Test fun gameDetailsUseDetailChromeAndReclaimFocusAfterPlaying() {
        assertTrue(Destinations.GAME_DETAIL in FULLSCREEN_ROUTES)
        assertFalse(Destinations.GAME_DETAIL in NO_VIEW_TRANSITION_ROUTES)
        assertTrue(returnsFromFullscreenPlayer(Destinations.GAME_PLAYER, Destinations.GAME_DETAIL))
    }

    @Test fun homeSelectionAndExplicitInfoResolveTheSameEncodedRom() {
        val fileId = "files:source:ROM/日本語 & #1?edition=EU|copy"
        val home = com.ambient.tv.ui.home.gameHomeKey(fileId, "snes")
        assertEquals(fileId, gameSelectionFileId(home))
        assertEquals(fileId, Uri.decode(Destinations.gamePlayer(fileId, "snes")
            .removePrefix("game_player/").substringBefore('?')))
        assertNull(gameSelectionFileId("game-home:|snes"))
        assertNull(gameSelectionFileId("game-home:broken|unknown-system"))
        assertNull(gameSelectionFileId("files:source:rom"))
    }

    @Test fun freshStartIsOnlyInTheRouteWhenAsked() {
        assertEquals("game_player/a?system=snes", Destinations.gamePlayer("a", "snes"))
        assertEquals("game_player/a?system=snes&fresh=true", Destinations.gamePlayer("a", "snes", fresh = true))
        assertEquals("game_player/a?fresh=true", Destinations.gamePlayer("a", fresh = true))
        assertEquals("game_player/a", Destinations.gamePlayer("a"))
    }

    @Test fun sourceSnapshotIncludesGamesOnlyFoldersAndRetiresDeletedSourceIncarnations() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("game-selection-source", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val preferences = AppPreferences(prefs)
        val tokens = TokenStore(prefs, preferences)
        val source = FileSource(id = "snes", name = "SNES", kind = "local",
            treeUri = "content://storage/tree/primary%3ARoms", showInFiles = false)
        preferences.fileSources = listOf(source)
        preferences.filesEnabled = false
        val fileId = FileKeys.key(source.id, "primary:Roms/A game.sfc")
        val first = gameSelectionSource(preferences, tokens, fileId)
        assertNotNull(first)
        assertFalse(first!!.source.showInFiles)
        assertFalse(preferences.filesEnabled)
        preferences.fileSources = emptyList()
        assertNull(gameSelectionSource(preferences, tokens, fileId))
        preferences.fileSources = listOf(source)
        assertNotEquals(first, gameSelectionSource(preferences, tokens, fileId))
    }

    @Test fun changedCredentialsInvalidateADeferredGameStart() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("game-selection-credentials", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val preferences = AppPreferences(prefs)
        val tokens = TokenStore(prefs, preferences)
        preferences.fileSources = listOf(FileSource(id = "nas", name = "NAS", kind = "smb",
            host = "nas", share = "games", username = "player", showInFiles = false))
        val fileId = FileKeys.key("nas", "A game.sfc")
        tokens.setSmbPassword("nas", "first test password")
        val first = gameSelectionSource(preferences, tokens, fileId)
        tokens.setSmbPassword("nas", "replacement test password")
        assertNotEquals(first, gameSelectionSource(preferences, tokens, fileId))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun allManagedCatalogueGamesReachThePlayerWithoutAConfiguredFileSource() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("managed-game-selection", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val preferences = AppPreferences(prefs)
        val tokens = TokenStore(prefs, preferences)
        preferences.filesEnabled = false
        assertTrue(preferences.fileSources.isEmpty())
        val catalogue = listOf(File("src/main/assets/libretro-content.json"),
            File("app/src/main/assets/libretro-content.json")).first { it.isFile }
        val packages = GameContentPolicy.decode(catalogue.readBytes()).packages.filter { it.kind == "playable" }
        assertTrue(packages.any { it.system == "quake" })
        assertTrue(packages.any { it.system == "doom" })
        val games = packages.map { p ->
            val path = "${p.system}/${p.id}/${requireNotNull(p.launch)}"
            val id = FileKeys.key(ManagedGameContentSource.ID, path)
            LibraryGame(id, p.system, ManagedGameContentSource.ID, path, path.substringAfterLast('/'),
                p.system, p.title, null, p.files.single { it.path == p.launch }.bytes, 0, false, 0)
        }.associateBy { it.fileId }.toMutableMap()
        val starts = mutableListOf<String>()
        val details = mutableListOf<String>()
        val fresh = mutableListOf<String>()
        val experiments = mutableListOf<String>()
        val coordinator = GameSelectionCoordinator(this, origin = { "games" },
            source = { gameSelectionSource(preferences, tokens, it) }, lookup = { games[it] },
            needsWake = { error("Managed packages must never query WOL") },
            wake = { error("Managed packages must never send WOL") },
            openDetails = { details += it.fileId },
            launch = { game, complete -> complete { starts += game.fileId } },
            launchFresh = { game, complete -> complete { fresh += game.fileId } },
            launchExperiment = { game, _, complete -> complete { experiments += game.fileId } })
        for (game in games.values) {
            val source = requireNotNull(gameSelectionSource(preferences, tokens, game.fileId))
            assertEquals(ManagedGameContentSource.source, source.source)
            assertFalse(source.source.network)
            assertFalse(source.source.showInFiles)
            coordinator.details(game.fileId)
            runCurrent()
            coordinator.select(game.fileId, MediaSelectionPreferences.ASK)
            runCurrent()
            assertEquals(GameSelectionPhase.OPTIONS, coordinator.state.value?.phase)
            coordinator.playPending()
            runCurrent()
            assertNull(coordinator.state.value)
        }
        assertEquals(games.keys.toList(), details)
        assertEquals(games.keys.toList(), starts)
        val quake = games.values.first { it.systemId == "quake" }
        val identity = gameSelectionSource(preferences, tokens, quake.fileId)
        preferences.fileSources = listOf(FileSource(id = "other", name = "Other", kind = "local",
            treeUri = "content://storage/tree/primary%3ARoms"))
        assertEquals(identity, gameSelectionSource(preferences, tokens, quake.fileId))
        coordinator.playFresh(quake.fileId)
        runCurrent()
        coordinator.play(quake.fileId, GameCoreExperiment("tyrquake", GameCoreSource.OPTIMIZED))
        runCurrent()
        coordinator.playScheduled(quake.fileId, fresh = false)
        runCurrent()
        assertEquals(listOf(quake.fileId), fresh)
        assertEquals(listOf(quake.fileId), experiments)
        assertEquals(quake.fileId, starts.last())
        // A known source is not proof of installation: removal still fails the catalog lookup.
        games.remove(quake.fileId)
        coordinator.play(quake.fileId)
        runCurrent()
        assertEquals(GameSelectionFailure.MISSING, coordinator.state.value?.failure)
        assertEquals(packages.size + 1, starts.size)
    }
}

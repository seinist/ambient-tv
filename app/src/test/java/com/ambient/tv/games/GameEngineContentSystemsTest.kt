package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileListing
import com.ambient.tv.games.library.GameDiscGrouping
import com.ambient.tv.games.metadata.gameCatalogFilename
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quake II mission packs, Wolfenstein 3D (ECWolf) and Cave Story (NXEngine) as engine content. */
class GameEngineContentSystemsTest {
    private fun file(path: String, size: Long = 1) = FileEntry("nas", path, path.substringAfterLast('/'), false, size, 1)
    private fun dir(path: String) = FileEntry("nas", path, path.substringAfterLast('/'), true)
    private fun page(vararg entries: FileEntry) = FileListing(entries.toList(), false)

    @Test fun missionPackFoldersPickQuakeOrQuakeIIByTheEnclosingGame() {
        assertEquals("quake2", GameSystems.forSourceFile("pak0.pak", "/Games/Quake II/rogue/pak0.pak")?.id)
        assertEquals("quake2", GameSystems.forSourceFile("pak0.pak", "/Games/quake2/rogue/pak0.pak")?.id)
        assertEquals("quake", GameSystems.forSourceFile("pak0.pak", "/Games/Quake/rogue/pak0.pak")?.id)
        assertEquals("quake", GameSystems.forSourceFile("pak0.pak", "/Games/rogue/pak0.pak")?.id)
        assertEquals("quake2", GameSystems.forSourceFile("pak0.pak", "/Games/xatrix/pak0.pak")?.id)
        assertEquals("quake2", GameSystems.forSourceFile("pak0.pak", "/Games/zaero/pak0.pak")?.id)
        assertEquals("rogue", engineContentRoot("quake2", "rogue"))
        assertEquals("xatrix", engineContentRoot("quake2", "XATRIX"))
        assertEquals("baseq2", engineContentRoot("quake2", "Quake II"))
        assertNull(engineContentRoot("quake2", "hipnotic"))
    }

    @Test fun eachMissionPackLaunchesWithItsOwnCore() {
        val quake2 = GameSystems.byId("quake2")!!
        for ((root, core) in mapOf("baseq2" to "vitaquake2", "rogue" to "vitaquake2_rogue",
                "xatrix" to "vitaquake2_xatrix", "zaero" to "vitaquake2_zaero")) {
            for (strategy in GameCoreStrategy.entries)
                assertEquals(listOf(core), GameCoreResolver.cores(quake2, strategy, "pak", root).map { it.id })
            assertEquals(listOf(core), GameSettingsState(emptyMap())
                .automaticCoreCandidates(quake2, "game", "pak", root).map { it.id })
        }
        // Unknown directories keep the registered default.
        assertEquals("vitaquake2", GameCoreResolver.cores(quake2, GameCoreStrategy.BALANCED, "pak").single().id)
        // A mission-pack core chosen for the system does not open the base game.
        val rogue = quake2.core("vitaquake2_rogue")!!
        assertFalse(rogue.opens("pak", "baseq2"))
        assertTrue(rogue.opens("pak", "rogue"))
        val chosen = GameSettingsState().withSystemCore(quake2, rogue)
        assertEquals(listOf("vitaquake2"), chosen.automaticCoreCandidates(quake2, "game", "pak", "baseq2").map { it.id })
        assertEquals(listOf("vitaquake2_rogue"), chosen.automaticCoreCandidates(quake2, "game", "pak", "rogue").map { it.id })
        assertEquals("vitaquake2-rogue", rogue.buildbotId)
        assertEquals("vitaquake2", quake2.core.buildbotId)
    }

    @Test fun missionPackStagesTheSiblingBaseGame() {
        runBlocking {
            val selected = file("games/rogue/pak0.pak", 5)
            val pages = mapOf(
                "games/rogue" to page(selected, dir("games/rogue/maps"), file("games/rogue/gamearm.so")),
                "games/rogue/maps" to page(file("games/rogue/maps/rmine1.bsp", 2)),
                "games" to page(dir("games/baseq2"), dir("games/rogue")),
                "games/baseq2" to page(file("games/baseq2/pak0.pak", 7)),
            )
            val result = collectEngineContent(selected, "quake2", 100) { path, _ -> pages.getValue(path) }
            assertEquals("rogue/pak0.pak", result.selected)
            assertEquals(setOf("rogue/pak0.pak", "rogue/maps/rmine1.bsp", "baseq2/pak0.pak"), result.assets.keys)
            val missing = mapOf("games/rogue" to page(selected), "games" to page(dir("games/rogue")))
            assertTrue(runCatching {
                collectEngineContent(selected, "quake2", 100) { path, _ -> missing.getValue(path) }
            }.exceptionOrNull() is IOException)
        }
    }

    @Test fun wolfensteinShowsOneEntryPerGameFolder() {
        assertEquals("wolf3d", GameSystems.forFile("GAMEMAPS.WL6")?.id)
        assertEquals("wolf3d", GameSystems.forFile("gamemaps.sod")?.id)
        val folder = listOf("GAMEMAPS.WL6", "VSWAP.WL6", "AUDIOT.WL6", "AUDIOHED.WL6", "VGAGRAPH.WL6",
            "VGAHEAD.WL6", "VGADICT.WL6", "MAPHEAD.WL6", "CONFIG.WL6", "SAVEGAM0.WL6").map { "Wolf3D/$it" }
        val engines = folder.associateWith { "wolf3d" }
        assertEquals(setOf("Wolf3D/GAMEMAPS.WL6"), GameDiscGrouping.visiblePaths(engines.keys, emptyMap(), engines))
        assertTrue(GameDiscGrouping.isNumberedEngineCompanion("Wolf3D/VSWAP.WL6"))
        assertFalse(GameDiscGrouping.isNumberedEngineCompanion("Wolf3D/GAMEMAPS.WL6"))
        // Without the map file nothing is hidden.
        val partial = engines - "Wolf3D/GAMEMAPS.WL6"
        assertEquals(partial.keys, GameDiscGrouping.visiblePaths(partial.keys, emptyMap(), partial))
        assertEquals("Spear of Destiny", gameCatalogFilename("wolf3d", "GAMEMAPS.SOD"))
        assertEquals("Wolfenstein 3D (Shareware)", gameCatalogFilename("wolf3d", "gamemaps.wl1"))
        assertEquals("", engineContentRoot("wolf3d", "anything"))
        assertTrue(engineContentFileAllowed("wolf3d", "VSWAP.WL6"))
        assertTrue(engineContentFileAllowed("wolf3d", "mod.pk3"))
        assertFalse(engineContentFileAllowed("wolf3d", "WOLF3D.EXE"))
        assertFalse(engineContentDirectoryAllowed("wolf3d", "music"))
    }

    @Test fun caveStoryIsRecognizedByItsExecutableOnly() {
        assertEquals("cavestory", GameSystems.forSourceFile("Doukutsu.exe", "/Games/Doukutsu.exe")?.id)
        assertEquals("cavestory", GameSystems.forFile("DOUKUTSU.EXE")?.id)
        assertTrue(GameSystems.isGame("Doukutsu.exe"))
        assertTrue(GameSystems.acceptsFile(GameSystems.byId("cavestory")!!, "Doukutsu.exe"))
        // The configuration tool beside it and other executables are never games.
        assertFalse(GameSystems.isGame("DoConfig.exe"))
        assertFalse(GameSystems.isGame("DoConfig.exe", "/Games/Cave Story/DoConfig.exe"))
        assertNull(GameSystems.forSourceFile("setup.exe", "/Games/Cave Story/setup.exe"))
        assertFalse(GameSystems.acceptsFile(GameSystems.byId("dos")!!, "Doukutsu.exe"))
        assertEquals("Cave Story", gameCatalogFilename("cavestory", "Doukutsu.exe"))
        assertTrue(engineContentDirectoryAllowed("cavestory", "data"))
        assertTrue(engineContentDirectoryAllowed("cavestory", "Stage", depth = 1))
        assertFalse(engineContentDirectoryAllowed("cavestory", "Saves"))
        assertTrue(engineContentFileAllowed("cavestory", "Cave.pxm"))
        assertFalse(engineContentFileAllowed("cavestory", "DoConfig.exe"))
    }

    @Test fun scummvmStagesTheWholeGameFolder() {
        assertEquals("scummvm", GameSystems.forFile("Monkey Island.scummvm")?.id)
        assertTrue(GameSystems.isGame("monkey.scummvm"))
        assertEquals("", engineContentRoot("scummvm", "Monkey Island"))
        assertTrue(engineContentDirectoryAllowed("scummvm", "VIDEO"))
        assertTrue(engineContentDirectoryAllowed("scummvm", "audio", depth = 3))
        assertFalse(engineContentDirectoryAllowed("scummvm", ".git"))
        for (name in listOf("MONKEY.000", "MONKEY.001", "MONKEY.EXE", "monster.sou", "readme.txt"))
            assertTrue(name, engineContentFileAllowed("scummvm", name))
        assertFalse(engineContentFileAllowed("scummvm", ".DS_Store"))
        runBlocking {
            val selected = file("Games/Monkey/monkey.scummvm", 6)
            val pages = mapOf(
                "Games/Monkey" to page(selected, file("Games/Monkey/MONKEY.000", 8), dir("Games/Monkey/CD"),
                    file("Games/Monkey/.DS_Store"), dir("Games/Monkey/.git")),
                "Games/Monkey/CD" to page(file("Games/Monkey/CD/track1.ogg", 4)),
            )
            val result = collectEngineContent(selected, "scummvm", 100) { path, _ -> pages.getValue(path) }
            assertEquals("monkey.scummvm", result.selected)
            assertEquals(setOf("monkey.scummvm", "MONKEY.000", "CD/track1.ogg"), result.assets.keys)
        }
    }

    @Test fun anEmptyScummvmFileLetsScummvmDetectTheGame() {
        val folder = kotlin.io.path.createTempDirectory("scummvm").toFile()
        try {
            val named = java.io.File(folder, "monkey.scummvm").apply { writeText("monkey\n") }
            assertEquals(named, scummvmLaunchFile("scummvm", named))
            val empty = java.io.File(folder, "Monkey Island.scummvm").apply { writeText(" \n") }
            val marker = scummvmLaunchFile("scummvm", empty)
            assertEquals(java.io.File(folder, SCUMMVM_AUTODETECT), marker)
            assertTrue(marker.isFile)
            assertFalse(marker.name.endsWith(".scummvm"))
            // A second launch reuses the marker; other systems and files are untouched.
            assertEquals(marker, scummvmLaunchFile("scummvm", empty))
            assertEquals(empty, scummvmLaunchFile("doom", empty))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun caveStoryStagesTheExecutableAndItsDataTree() {
        runBlocking {
            val selected = file("CaveStory/Doukutsu.exe", 9)
            val pages = mapOf(
                "CaveStory" to page(selected, file("CaveStory/DoConfig.exe"), dir("CaveStory/data"),
                    file("CaveStory/Manual.html")),
                "CaveStory/data" to page(file("CaveStory/data/ArmsImage.pbm", 2), dir("CaveStory/data/Stage")),
                "CaveStory/data/Stage" to page(file("CaveStory/data/Stage/Cave.pxm", 3)),
            )
            val result = collectEngineContent(selected, "cavestory", 100) { path, _ -> pages.getValue(path) }
            assertEquals("Doukutsu.exe", result.selected)
            assertEquals(setOf("Doukutsu.exe", "data/ArmsImage.pbm", "data/Stage/Cave.pxm"), result.assets.keys)
        }
    }
}

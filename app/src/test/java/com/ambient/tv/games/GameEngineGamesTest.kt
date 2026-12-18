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

/** Tomb Raider (OpenLara), Quake III (vitaQuake 3), OutRun, Flashback, Rick Dangerous and Mr. Boom. */
class GameEngineGamesTest {
    private fun file(path: String, size: Long = 1) = FileEntry("nas", path, path.substringAfterLast('/'), false, size, 1)
    private fun dir(path: String) = FileEntry("nas", path, path.substringAfterLast('/'), true)
    private fun page(vararg entries: FileEntry) = FileListing(entries.toList(), false)

    @Test fun tombRaiderIsItsTitleLevel() {
        for (name in listOf("TITLE.PHD", "title.tr2", "TITLE.PSX", "title.sat"))
            assertEquals(name, "tombraider", GameSystems.forFile(name)?.id)
        // Other levels are not separate games.
        assertFalse(GameSystems.isGame("LEVEL1.PHD"))
        assertFalse(GameSystems.isGame("GYM.PHD"))
        assertEquals("Tomb Raider", gameCatalogFilename("tombraider", "TITLE.PHD"))
        assertEquals("Tomb Raider II", gameCatalogFilename("tombraider", "TITLE.TR2", "/Games/Tomb Raider II/data/TITLE.TR2"))
        assertEquals("TITLE", gameCatalogFilename("tombraider", "TITLE.TR2"))
        assertEquals("", engineContentRoot("tombraider", "DATA"))
        assertNull(engineContentRoot("tombraider", "Tomb Raider"))
        assertTrue(engineContentDirectoryAllowed("tombraider", "FMV"))
        assertTrue(engineContentDirectoryAllowed("tombraider", "1", depth = 1))
        assertFalse(engineContentDirectoryAllowed("tombraider", "Saves"))
        assertFalse(engineContentFileAllowed("tombraider", "TOMB.EXE"))
        val core = GameSystems.byId("tombraider")!!.core
        assertTrue(core.hardware)
        assertFalse(core.supportsVulkan)
    }

    @Test fun tombRaiderStagesTheGameFolderAroundData() {
        runBlocking {
            val selected = file("Games/TR1/DATA/TITLE.PHD", 5)
            val pages = mapOf(
                "Games/TR1" to page(dir("Games/TR1/DATA"), dir("Games/TR1/FMV"), dir("Games/TR1/audio"),
                    file("Games/TR1/TOMB.EXE"), file("Games/TR1/track_02.ogg", 3), dir("Games/TR1/SAVES")),
                "Games/TR1/DATA" to page(selected, file("Games/TR1/DATA/LEVEL1.PHD", 7)),
                "Games/TR1/FMV" to page(file("Games/TR1/FMV/CAFE.RPL", 2)),
                "Games/TR1/audio" to page(dir("Games/TR1/audio/1")),
                "Games/TR1/audio/1" to page(file("Games/TR1/audio/1/track_03.ogg", 4)),
            )
            val result = collectEngineContent(selected, "tombraider", 100) { path, _ -> pages.getValue(path) }
            assertEquals("DATA/TITLE.PHD", result.selected)
            assertEquals(setOf("DATA/TITLE.PHD", "DATA/LEVEL1.PHD", "FMV/CAFE.RPL", "audio/1/track_03.ogg",
                "track_02.ogg"), result.assets.keys)
            // The title level must sit in the DATA folder of a game folder.
            val loose = file("TITLE.PHD")
            assertTrue(runCatching {
                collectEngineContent(loose, "tombraider", 100) { _, _ -> page(loose) }
            }.exceptionOrNull() is IOException)
        }
    }

    @Test fun quakeIIIPacksFoldIntoOneEntryAndTeamArenaStagesBaseq3() {
        assertEquals("quake3", GameSystems.forSourceFile("pak0.pk3", "/Games/Quake III Arena/baseq3/pak0.pk3")?.id)
        assertEquals("quake3", GameSystems.forSourceFile("pak0.pk3", "/Games/Quake 3/missionpack/pak0.pk3")?.id)
        // A PK3 elsewhere stays a Doom mod.
        assertEquals("doom", GameSystems.forSourceFile("brutal.pk3", "/Games/Mods/brutal.pk3")?.id)
        assertEquals("doom", GameSystems.forFile("brutal.pk3")?.id)
        assertEquals("baseq3", engineContentRoot("quake3", "Quake III Arena"))
        assertEquals("missionpack", engineContentRoot("quake3", "missionpack"))
        assertNull(engineContentRoot("quake3", "Games"))
        val packs = (0..8).associate { "Q3/baseq3/pak$it.pk3" to "quake3" }
        assertEquals(setOf("Q3/baseq3/pak0.pk3"), GameDiscGrouping.visiblePaths(packs.keys, emptyMap(), packs))
        assertEquals("Quake III Arena", gameCatalogFilename("quake3", "pak0.pk3", "/Q3/baseq3/pak0.pk3"))
        assertEquals("Quake III: Team Arena", gameCatalogFilename("quake3", "pak0.pk3", "/Q3/missionpack/pak0.pk3"))
        runBlocking {
            val selected = file("q3/missionpack/pak0.pk3", 5)
            val pages = mapOf(
                "q3/missionpack" to page(selected),
                "q3" to page(dir("q3/baseq3"), dir("q3/missionpack")),
                "q3/baseq3" to page(file("q3/baseq3/pak0.pk3", 7), file("q3/baseq3/q3config.cfg")),
            )
            val result = collectEngineContent(selected, "quake3", 100) { path, _ -> pages.getValue(path) }
            assertEquals("missionpack/pak0.pk3", result.selected)
            assertEquals(setOf("missionpack/pak0.pk3", "baseq3/pak0.pk3", "baseq3/q3config.cfg"), result.assets.keys)
        }
    }

    @Test fun outRunStagesOnlyItsRomChips() {
        assertEquals("cannonball", GameSystems.forFile("epr-10187.88")?.id)
        assertEquals("cannonball", GameSystems.forFile("OutRun.game")?.id)
        assertEquals("OutRun", gameCatalogFilename("cannonball", "epr-10187.88"))
        assertFalse(GameSystems.byId("cannonball")!!.core.freeLicense)
        runBlocking {
            val selected = file("roms/outrun/epr-10187.88", 1)
            val pages = mapOf("roms/outrun" to page(selected, file("roms/outrun/epr-10380b.133", 2),
                file("roms/outrun/MPR-10371.9", 3), file("roms/outrun/readme.txt"), dir("roms/outrun/x")))
            val result = collectEngineContent(selected, "cannonball", 100) { path, _ -> pages.getValue(path) }
            assertEquals(setOf("epr-10187.88", "epr-10380b.133", "MPR-10371.9"), result.assets.keys)
        }
    }

    @Test fun flashbackStagesItsDataFolder() {
        assertEquals("flashback", GameSystems.forFile("LEVEL1.MAP")?.id)
        assertEquals("flashback", GameSystems.forFile("DEMO_UK.ABA")?.id)
        assertFalse(GameSystems.isGame("LEVEL2.MAP"))
        assertEquals("Flashback", gameCatalogFilename("flashback", "LEVEL1.MAP"))
        runBlocking {
            val selected = file("FB/DATA/LEVEL1.MAP", 5)
            val pages = mapOf(
                "FB/DATA" to page(selected, file("FB/DATA/GLOBAL.ICN", 2), dir("FB/DATA/VOICE"), file("FB/DATA/.DS_Store")),
                "FB/DATA/VOICE" to page(file("FB/DATA/VOICE/VOICE.VCE", 3)),
            )
            val result = collectEngineContent(selected, "flashback", 100) { path, _ -> pages.getValue(path) }
            assertEquals(setOf("LEVEL1.MAP", "GLOBAL.ICN", "VOICE/VOICE.VCE"), result.assets.keys)
        }
    }

    @Test fun rickDangerousIsItsDataArchiveInItsFolder() {
        assertEquals("rickdangerous", GameSystems.archiveContentSystem("data.zip", "/Games/Rick Dangerous/data.zip")?.id)
        assertEquals("rickdangerous", GameSystems.archiveContentSystem("data.zip", "/Games/xrick/data.zip")?.id)
        assertNull(GameSystems.archiveContentSystem("data.zip", "/Games/Misc/data.zip"))
    }

    @Test fun mrBoomNeedsOnlyItsLauncherFile() {
        assertEquals("mrboom", GameSystems.forFile("mrboom.desktop")?.id)
        assertEquals("mrboom", GameSystems.forFile("Mr. Boom.mrboom")?.id)
        assertFalse(GameSystems.isGame("firefox.desktop"))
        assertEquals("Mr. Boom", gameCatalogFilename("mrboom", "mrboom.desktop"))
        assertFalse(GameSystems.byId("mrboom")!!.directoryContent)
    }
}

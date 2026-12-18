package com.ambient.tv.games

import com.ambient.tv.games.metadata.GameNameDatabases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Arcade sets and DOSBox installations are the archive itself, never unpacked. */
class GameArchiveContentTest {
    @Test fun aSystemFolderOrAssignmentClaimsTheArchive() {
        assertEquals("arcade", GameSystems.archiveContentSystem("sf2.zip", "/ROMs/FBNeo/sf2.zip")?.id)
        assertEquals("arcade", GameSystems.archiveContentSystem("mslug.7z", "/roms/Neo Geo/mslug.7z")?.id)
        assertEquals("arcade", GameSystems.archiveContentSystem("pacman.zip", "/MAME 2003-Plus/pacman.zip")?.id)
        assertEquals("dos", GameSystems.archiveContentSystem("Doom.zip", "/Games/DOS/Doom.zip")?.id)
        assertEquals("arcade", GameSystems.archiveContentSystem("sf2.zip", "/roms/sf2.zip", "arcade")?.id)
        assertEquals("dos", GameSystems.archiveContentSystem("Keen.zip", "/roms/Keen.zip", "dos")?.id)
        // Elsewhere a ZIP holds an ordinary ROM and is unpacked as before.
        assertNull(GameSystems.archiveContentSystem("Mario.zip", "/roms/SNES/Mario.zip"))
        assertNull(GameSystems.archiveContentSystem("Mario.zip", "/roms/Mario.zip"))
        assertNull(GameSystems.archiveContentSystem("Mario.zip", "/arcade/Mario.zip", "snes"))
        // DOSBox Pure opens ZIP installations only; Amiga disks inside a ZIP are unpacked.
        assertNull(GameSystems.archiveContentSystem("Keen.7z", "/DOS/Keen.7z"))
        assertNull(GameSystems.archiveContentSystem("Turrican.zip", "/Amiga/Turrican.zip"))
        assertNull(GameSystems.archiveContentSystem("Turrican.zip", "/roms/Turrican.zip", "amiga"))
    }

    @Test fun biosSetsInAnArcadeFolderAreFirmwareNotGames() {
        assertNull(GameSystems.archiveContentSystem("neogeo.zip", "/arcade/neogeo.zip"))
        assertNull(GameSystems.archiveContentSystem("neogeo.zip", "/arcade/neogeo.zip", "arcade"))
        assertFalse(GameSystems.isGame("neogeo.zip"))
        assertTrue(GameSystems.isBios("PGM.ZIP"))
        assertFalse(GameSystems.acceptsFile(GameSystems.byId("arcade")!!, "neogeo.zip"))
    }

    @Test fun preparedArchivesKeepTheirSystemAndForeignAssignmentsStayRejected() {
        val arcade = GameSystems.byId("arcade")!!
        assertTrue(GameSystems.acceptsFile(arcade, "sf2.zip"))
        assertTrue(GameSystems.acceptsFile(arcade, "sf2.7z"))
        assertFalse(GameSystems.acceptsFile(arcade, "sf2.rar"))
        assertEquals("arcade", GameSystems.forAssignedFile("sf2.zip", "arcade")?.id)
        assertEquals("arcade", GameSystems.forSourceFile("sf2.zip", "/fbneo/sf2.zip")?.id)
        assertNull(GameSystems.forSourceFile("sf2.zip", "/roms/sf2.zip"))
        assertNull(GameSystems.forAssignedFile("sf2.zip", "snes"))
        assertEquals("dos", GameSystems.forAssignedFile("Game.dosz", "auto")?.id)
    }

    @Test fun probingAnArchiveContentGameReadsNothingAndNamesTheSet() {
        val arcade = GameArchives.archiveContentMetadata("sf2.zip", "/arcade/sf2.zip")!!
        assertEquals("sf2.zip", arcade.innerName)
        assertEquals("arcade", arcade.system?.id)
        assertEquals("S:sf2", arcade.datCrc32)
        assertNull(arcade.crc32)
        val dos = GameArchives.archiveContentMetadata("Keen.zip", "/dos/Keen.zip")!!
        assertEquals("dos", dos.system?.id)
        assertNull(dos.datCrc32)
        assertNull(GameArchives.archiveContentMetadata("Mario.zip", "/snes/Mario.zip"))
    }

    @Test fun setKeysAreCaseInsensitiveFileStems() {
        assertEquals("S:sf2", GameNameDatabases.setKey("SF2.ZIP"))
        assertEquals("S:kof98", GameNameDatabases.setKey("/roms/arcade/kof98.7z"))
        assertNull(GameNameDatabases.setKey(".zip"))
        assertTrue(GameNameDatabases.keysBySetName("arcade"))
        assertFalse(GameNameDatabases.keysBySetName("snes"))
        assertFalse(GameNameDatabases.usesChecksums("dos"))
    }

    @Test fun anAlternativeCoreIsOnlyChosenForFormatsItOpens() {
        val arcade = GameSystems.byId("arcade")!!
        val mame = arcade.core("mame2003_plus")!!
        assertTrue(mame.opens("zip"))
        assertFalse(mame.opens("7z"))
        assertTrue(arcade.core.opens("7z"))
        for (strategy in GameCoreStrategy.entries) {
            assertEquals(listOf("fbneo"), GameCoreResolver.cores(arcade, strategy, "7z").map { it.id })
        }
        val state = GameSettingsState().withSystemCore(arcade, mame)
        assertEquals(listOf("fbneo"), state.automaticCoreCandidates(arcade, "game", "7z").map { it.id })
        assertEquals(listOf("mame2003_plus"), state.automaticCoreCandidates(arcade, "game", "zip").map { it.id })
    }

    @Test fun newSystemsHaveFolderNamesAndDiscFormats() {
        assertEquals("amiga", GameSystems.forSourceFile("Game.cue", "/Amiga CD32/Game.cue")?.id)
        assertEquals("dos", GameSystems.forSourceFile("Disk.img", "/MS-DOS/Disk.img")?.id)
        assertNull(GameSystems.forSourceFile("Disk.img", "/roms/Disk.img"))
        assertEquals("amiga", GameSystems.forFile("Turrican.adf")?.id)
        assertEquals("amiga", GameSystems.forFile("Game.LHA")?.id)
    }
}

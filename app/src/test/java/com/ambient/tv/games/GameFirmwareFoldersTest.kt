package com.ambient.tv.games

import com.ambient.tv.romm.rommFirmwareName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Firmware a core reads from its own subfolder of the system directory, and the Japanese computers using it. */
class GameFirmwareFoldersTest {
    @Test fun subfolderFirmwareIsRecognizedByItsPlainName() {
        assertTrue(GameSystems.isBios("bios.rom"))
        assertTrue(GameSystems.isBios("/NAS/PC98/BIOS.ROM"))
        assertEquals(listOf("np2kai/bios.rom"), GameSystems.bios("bios.rom").map { it.second.file })
        assertEquals("bios.rom", GameSystems.bios("bios.rom").single().second.name)
        // The same name in different folders keeps both candidates; the checksum decides on import.
        assertEquals(setOf("DISK.ROM", "quasi88/disk.rom"), GameSystems.bios("disk.rom").map { it.second.file }.toSet())
        assertFalse(GameSystems.isGame("iplrom.dat"))
    }

    @Test fun firmwarePathsStayInsideOneSubfolder() {
        for (path in listOf("../tos.img", "a/b/c.rom", "/abs.rom", "np2kai/", "./x.rom", "dir\\x.rom", "")) {
            assertThrows(path, IllegalArgumentException::class.java) { GameBios(path, "0", "x") }
        }
        GameBios("keropi/cgrom.dat", "0", "x")
    }

    @Test fun rommNeverRenamesFirmwareIntoACoreSubfolder() {
        val pc98 = GameSystems.byId("pc98")!!.bios
        assertEquals("bios.rom", rommFirmwareName("bios.rom", "cd237e16e7e77c06bb58540e9e9fca68", pc98))
        assertEquals("BIOS.ROM", rommFirmwareName("BIOS.ROM", null, pc98))
        val fx = GameSystems.byId("pcfx")!!.bios
        assertEquals("pcfx.rom", rommFirmwareName("PCFX.ROM", null, fx))
    }

    @Test fun japaneseDiskImagesFollowTheirFolder() {
        assertNull(GameSystems.forSourceFile("Game.d88", "/roms/Game.d88"))
        assertEquals("pc88", GameSystems.forSourceFile("Game.d88", "/PC-8801/Game.d88")?.id)
        assertEquals("pc98", GameSystems.forSourceFile("Game.d88", "/PC98/Game.d88")?.id)
        assertEquals("x68000", GameSystems.forSourceFile("Game.dim", "/X68000/Game.dim")?.id)
        assertEquals("atarist", GameSystems.forSourceFile("Game.dim", "/roms/Game.dim")?.id)
        assertEquals("pc98", GameSystems.forFile("Game.hdi")?.id)
        assertEquals("pc88", GameSystems.forFile("Game.u88")?.id)
        assertEquals("pcfx", GameSystems.forSourceFile("Disc.cue", "/PC-FX/Disc.cue")?.id)
        assertEquals("saturn", GameSystems.forSourceFile("Disc.ccd", "/roms/Disc.ccd")?.id)
        assertEquals("pcfx", GameSystems.forSourceFile("Disc.ccd", "/PC-FX/Disc.ccd")?.id)
        assertTrue(GameSystems.byId("x68000")!!.core.needsBios)
    }
}

class GameNeoGeoSystemsTest {
    @Test fun neoGeoCartridgesDiscsAndArcadeSetsStaySeparate() {
        assertEquals("neogeo", GameSystems.forSourceFile("mslug.neo", "/neogeo/mslug.neo")?.id)
        assertEquals("arcade", GameSystems.forSourceFile("mslug.zip", "/neogeo/mslug.zip")?.id)
        assertEquals("neogeocd", GameSystems.forSourceFile("Game.cue", "/Neo Geo CD/Game.cue")?.id)
        // The arcade folder name does not claim a disc; the PlayStation default stays.
        assertEquals("psx", GameSystems.forSourceFile("Game.cue", "/neogeo/Game.cue")?.id)
        val cd = GameSystems.byId("neogeocd")!!
        assertEquals(listOf("neocd", "geolith"), cd.cores.map { it.id })
        assertTrue(GameSystems.byId("neogeo")!!.core === cd.core("geolith"))
        // One BIOS file shared by FinalBurn Neo and Geolith is recognized for both systems.
        assertEquals(setOf("arcade", "neogeo"), GameSystems.bios("neogeo.zip").map { it.first.id }.toSet())
        assertTrue(GameSystems.isBios("neocd_f.rom"))
    }
}

class GameFantasyConsolesTest {
    @Test fun cartridgesAreSingleFilesAndPngNeedsAPicoFolder() {
        assertEquals("tic80", GameSystems.forFile("game.tic")?.id)
        assertEquals("pico8", GameSystems.forFile("celeste.p8")?.id)
        assertEquals("wasm4", GameSystems.forFile("2048.wasm")?.id)
        assertNull(GameSystems.forSourceFile("celeste.p8.png", "/Pictures/celeste.p8.png"))
        assertFalse(GameSystems.isGame("holiday.png", "/Pictures/holiday.png"))
        assertEquals("pico8", GameSystems.forSourceFile("celeste.p8.png", "/PICO-8/celeste.p8.png")?.id)
    }
}

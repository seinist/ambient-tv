package com.ambient.tv.games

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Disk and tape suffixes shared by several home computers follow the folder, never a guess. */
class GameHomeComputerFormatsTest {
    @Test fun sharedImagesFollowTheirFolderAndKeepTheEstablishedDefault() {
        assertEquals("c64", GameSystems.forSourceFile("Game.tap", "/roms/Game.tap")?.id)
        assertEquals("zxspectrum", GameSystems.forSourceFile("Game.tap", "/ZX Spectrum/Game.tap")?.id)
        assertEquals("c64", GameSystems.forSourceFile("Game.tap", "/Commodore 64/Game.tap")?.id)
        assertNull(GameSystems.forSourceFile("Game.dsk", "/roms/Game.dsk"))
        assertEquals("cpc", GameSystems.forSourceFile("Game.dsk", "/Amstrad CPC/Game.dsk")?.id)
        assertEquals("msx", GameSystems.forSourceFile("Game.dsk", "/MSX2/Game.dsk")?.id)
        assertEquals("zxspectrum", GameSystems.forSourceFile("Game.dsk", "/Spectrum/Game.dsk")?.id)
        assertEquals("amiga", GameSystems.forSourceFile("Game.ipf", "/roms/Game.ipf")?.id)
        assertEquals("atarist", GameSystems.forSourceFile("Game.ipf", "/Atari ST/Game.ipf")?.id)
        assertEquals("msx", GameSystems.forSourceFile("Game.cas", "/MSX/Game.cas")?.id)
        assertEquals("a800", GameSystems.forSourceFile("Game.cas", "/Atari 8-bit/Game.cas")?.id)
        assertEquals("msx", GameSystems.forSourceFile("Game.rom", "/MSX/Game.rom")?.id)
        assertNull(GameSystems.forSourceFile("Game.rom", "/roms/Game.rom"))
        assertEquals("atarist", GameSystems.forSourceFile("Disk.vhd", "/Atari ST/Disk.vhd")?.id)
        assertEquals("dos", GameSystems.forSourceFile("Disk.vhd", "/DOS/Disk.vhd")?.id)
    }

    @Test fun uniqueSuffixesNeedNoFolder() {
        mapOf("Game.st" to "atarist", "Game.msa" to "atarist", "Game.atr" to "a800", "Game.xex" to "a800",
            "Game.mx2" to "msx", "Game.tzx" to "zxspectrum", "Game.z80" to "zxspectrum", "Game.cdt" to "cpc",
            "Game.cpr" to "cpc").forEach { (name, id) ->
            assertEquals(name, id, GameSystems.forFile(name)?.id)
        }
    }

    @Test fun atari800AlsoPlaysThe5200WithItsBuiltInOs() {
        val a5200 = GameSystems.byId("a5200")!!
        assertEquals(listOf("a5200", "atari800"), a5200.cores.map { it.id })
        assertTrue(GameSystems.byId("a800")!!.core === a5200.core("atari800"))
        assertTrue(GameSystems.byId("atarist")!!.core.needsBios)
        assertTrue(GameSystems.byId("msx")!!.core.needsBios)
    }
}

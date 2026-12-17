package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GameFormatRecognitionTest {
    @Test fun cachedCatalogLookupsPreserveAllRegisteredIdentitiesAndSharedFirmware() {
        val expectedCores = GameSystems.all.flatMap { it.cores }.distinctBy { it.id }
        assertEquals(expectedCores, GameSystems.cores)
        for (system in GameSystems.all) {
            assertSame(system, GameSystems.byId(system.id))
            for (core in system.cores) {
                val canonical = expectedCores.first { it.id == core.id }
                assertSame(canonical, GameSystems.coreForFile("ARM64-V8A--${core.id}_libretro_android.so.zip"))
            }
            for (bios in system.bios) {
                // Firmware is recognized by its plain name: MSX's DISK.ROM and QUASI88's
                // quasi88/disk.rom are both candidates for a file called DISK.ROM.
                val expected = GameSystems.all.flatMap { owner ->
                    owner.bios.filter { it.name.equals(bios.name, ignoreCase = true) }.map { owner to it }
                }
                assertEquals(expected, GameSystems.bios(bios.file.uppercase(java.util.Locale.ROOT)))
                assertTrue(GameSystems.isBios("firmware/${bios.file}"))
                assertFalse(GameSystems.isGame(bios.file))
                assertFalse(GameSystems.acceptsFile(system, bios.file))
            }
        }
        assertNull(GameSystems.byId("unknown"))
        assertTrue(GameSystems.bios("unknown.bin").isEmpty())
        assertFalse(GameSystems.isGame("movie.mkv"))
    }

    @Test fun smallConsoleRawFormatsRequireRecognizedDirectoryOrExplicitAssignment() {
        for ((id, dir) in listOf("vectrex" to "GCE - Vectrex", "odyssey2" to "Videopac+",
            "colecovision" to "ColecoVision", "intellivision" to "Intellivision")) {
            assertEquals(id, GameSystems.forAssignedFile("Game.bin", id)?.id)
            assertEquals(id, GameSystems.forSourceFile("Game.bin", "/nas/$dir/Game.bin")?.id)
            assertTrue(GameSystems.isGame("Game.bin", "/nas/$dir/Game.bin"))
            assertEquals("Game.bin", GameArchives.choose(listOf("Game.bin"), null, "/nas/$dir/Game.zip") { it })
        }
        assertEquals("colecovision", GameSystems.forAssignedFile("Game.rom", "colecovision")?.id)
        assertEquals("colecovision", GameSystems.forSourceFile("Game.rom", "/nas/ColecoVision/Game.rom")?.id)
        assertEquals("vectrex", GameSystems.forFile("Game.vec")?.id)
        assertEquals("colecovision", GameSystems.forFile("Game.cv")?.id)
        assertNull(GameSystems.forFile("Game.bin"))
        assertNull(GameSystems.forFile("Game.rom"))
        assertFalse(GameSystems.isGame("Game.bin", "/nas/unknown/Game.bin"))
        assertNull(GameArchives.choose(listOf("Game.bin"), null, "/nas/unknown/Game.zip") { it })
        assertNull(GameSystems.forAssignedFile("Game.rom", "odyssey2"))
        assertNull(GameSystems.forAssignedFile("Game.rom", "vectrex"))
        assertNull(GameSystems.forAssignedFile("Game.ddp", "colecovision"))
        assertNull(GameSystems.forAssignedFile("Game.dsk", "colecovision"))
        for (name in listOf("o2rom.bin", "c52.bin", "g7400.bin", "jopac.bin", "colecovision.rom", "eos.rom", "writer.rom")) {
            assertFalse(name, GameSystems.isGame(name, "/nas/ColecoVision/$name"))
        }
        assertNull(GameArchives.choose(listOf("colecovision.rom", "eos.rom", "writer.rom"), "colecovision") { it })
        assertEquals("Vectrex/Game.bin", GameArchives.choose(listOf("Vectrex/Game.bin")) { it })
    }

    @Test fun signedReleaseAssetNamesAreRecognizedAsLocalCoreFilesNotRoms() {
        for (id in listOf("prboom", "tyrquake", "vitaquake2", "pokemini", "freeintv", "virtualjaguar", "opera")) {
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
                val name = "$abi--${id}_libretro_android.so.zip"
                assertEquals(id, GameSystems.coreForFile("downloads/$name")?.id)
                assertFalse(name, GameSystems.isGame(name))
            }
            assertEquals(id, GameSystems.coreForFile("${id}_libretro.so")?.id)
            assertEquals(id, GameSystems.coreForFile("${id}_libretro_android.so.zip")?.id)
        }
        assertNull(GameSystems.coreForFile("unknown--prboom_libretro_android.so.zip"))
        assertNull(GameSystems.coreForFile("arm64-v8a--unknown_libretro_android.so.zip"))
        assertNull(GameSystems.coreForFile("arm64-v8a--prboom_libretro.so.zip"))
        assertNull(GameSystems.coreForFile("arm64-v8a--prboom_libretro_android.so"))
        assertNull(GameSystems.coreForFile("arm64-v8a--arm64-v8a--prboom_libretro_android.so.zip"))
    }

    @Test fun jaguarPrgDoesNotStealTheExistingCommodoreDefault() {
        val extensions = GameSystems.all.flatMap { it.extensions }
        assertEquals(extensions.size, extensions.toSet().size)
        assertEquals("c64", GameSystems.forFile("Game.prg")?.id)
        assertEquals("c64", GameSystems.forSourceFile("Game.prg", "/mixed/Game.prg")?.id)
        assertEquals("c128", GameSystems.forSourceFile("Game.prg", "/c128/Game.prg")?.id)
        assertEquals("jaguar", GameSystems.forSourceFile("Game.prg", "/Atari Jaguar/Game.prg")?.id)
        assertEquals("jaguar", GameSystems.forAssignedFile("Game.prg", "jaguar")?.id)
        assertNull(GameSystems.forAssignedFile("Game.prg", "3do"))
    }

    @Test fun signatureRequiredFormatsNeverUseSpeculativeListingIdentity() {
        assertTrue(GameSystems.requiresHeaderProbe("Game.WAD"))
        assertTrue(GameSystems.requiresHeaderProbe("Game.iso"))
        assertFalse(GameSystems.requiresHeaderProbe("Game.pak"))
        assertFalse(GameSystems.requiresHeaderProbe("Game.min"))
    }

    @Test fun shortRemoteReadsPreserveAuthoritativeWadSignatures() {
        fun read(data: ByteArray): ByteArray? = GameSystems.readClassificationHeader { offset, buffer, length ->
            val start = offset.toInt()
            val n = minOf(length, 3, data.size - start)
            if (n <= 0) -1 else {
                data.copyInto(buffer, 0, start, start + n)
                n
            }
        }
        val doom = read("IWAD".toByteArray())
        val wii = read(ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
            .putInt(32).putShort(0x4973.toShort()).array())
        assertEquals("doom", GameSystems.forDiscHeader("content.wad", doom)?.id)
        assertEquals("wii", GameSystems.forDiscHeader("content.wad", wii)?.id)
        assertNull(GameSystems.forAssignedFile("content.wad", "wii",
            GameSystems.forDiscHeader("content.wad", doom), systemFromHeader = true))
        assertNull(GameSystems.forDiscHeader("content.iso", doom))
        assertNull(read(byteArrayOf()))
    }

    @Test fun nestedFirmwareAndEngineResourcesAreNotPlayableEntries() {
        for (name in listOf("extras/bios.min", "extras\\bios.min", "data/prboom.wad",
            "data/gzdoom.pk3", "data/zdoom.pk3")) assertFalse(name, GameSystems.isGame(name))
        assertFalse(GameSystems.acceptsFile(GameSystems.byId("doom")!!, "gzdoom.pk3"))
        assertTrue(GameSystems.acceptsFile(GameSystems.byId("doom")!!, "custom.pk3"))
    }

    @Test fun doomModPlaylistsUseContextWithoutStealingExistingDiscDefaults() {
        val doom = GameSystems.byId("doom")!!
        assertTrue(GameSystems.acceptsFile(doom, "mods.M3U"))
        assertEquals("doom", GameSystems.forAssignedFile("mods.m3u", "doom")?.id)
        assertEquals("doom", GameSystems.forSourceFile("mods.m3u", "/nas/Doom/Mods/mods.m3u")?.id)
        assertEquals("doom", GameSystems.forSourceFile("mods.m3u", "/nas/Doom2/mods.m3u")?.id)
        assertEquals("psx", GameSystems.forFile("game.m3u")?.id)
        assertEquals("psx", GameSystems.forSourceFile("game.m3u", "/mixed/game.m3u")?.id)
        assertEquals("dreamcast", GameSystems.forSourceFile("game.m3u", "/nas/Dreamcast/game.m3u")?.id)
        assertNull(GameSystems.forAssignedFile("game.m3u", "gba"))
        assertFalse(GameSystems.acceptsFile(doom, "game.ipk3"))
        assertFalse(GameSystems.isGame("game.ipk3"))
        assertNull(GameSystems.forAssignedFile("game.ipk3", "doom"))
        assertTrue(GameSystems.acceptsFile(doom, "mod.pk3"))
        assertTrue(GameSystems.isGame("mods.m3u", "/nas/Doom/mods.m3u"))
    }

    @Test fun engineAndDiscFolderAliasesMatchTheActualContentRoots() {
        assertEquals("quake", GameSystems.forSourceFile("pak0.pak", "/nas/Quake 1/pak0.pak")?.id)
        assertEquals("quake", GameSystems.forSourceFile("pak0.pak", "/nas/quoth/pak0.pak")?.id)
        assertEquals("jaguar", GameSystems.forSourceFile("Game.cdi", "/nas/Atari Jaguar CD/Game.cdi")?.id)
        assertEquals("3do", GameSystems.forSourceFile("Game.iso", "/nas/The 3DO Company - 3DO/Game.iso")?.id)
        assertNull(GameSystems.forSourceFile("Game.cdi", "/nas/unknown/Game.cdi"))
        assertEquals("baseq2\\pak0.pak", GameArchives.choose(
            listOf("baseq2\\pak1.pak", "baseq2\\pak0.pak"), "quake2") { it })
    }
}

package com.ambient.tv.games.metadata

import com.ambient.tv.games.GameSystems
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameNameDatabasesTest {
    @Test fun everyDatabaseBelongsToASupportedSystem() {
        assertTrue(GameNameDatabases.systems.isNotEmpty())
        for (system in GameNameDatabases.systems) {
            assertTrue(system, GameSystems.byId(system) != null)
            for (path in GameNameDatabases.files(system)) {
                assertTrue(path, path.startsWith("metadat/no-intro/") || path.startsWith("metadat/headered/") || path.startsWith("metadat/redump/") || path.startsWith("metadat/tosec/") ||
                    path.startsWith("metadat/fbneo-split/") || path.startsWith("metadat/mame-nonmerged/") ||
                    path in setOf("dat/Nintendo - Wii U.dat", "dat/DOOM.dat", "dat/Quake.dat", "dat/Quake II.dat", "dat/DOS.dat", "dat/SNK - Neo Geo.dat",
                        "dat/TIC-80.dat", "dat/PICO-8.dat", "dat/WASM-4.dat", "dat/Wolfenstein 3D.dat", "dat/Cave Story.dat", "dat/ScummVM.dat",
                        "dat/Tomb Raider.dat", "dat/Quake III.dat", "dat/Cannonball.dat", "dat/Flashback.dat",
                        "dat/Rick Dangerous.dat", "dat/MrBoom.dat"))
                assertTrue(path, path.endsWith(".dat"))
            }
        }
        // Disc release catalogs supply title candidates, never full-image checksums.
        for (disc in listOf("psx", "ps2", "saturn", "dreamcast", "gamecube", "wii", "wiiu", "psp", "3do")) {
            assertTrue(disc, GameNameDatabases.files(disc).isNotEmpty())
            assertFalse(disc, GameNameDatabases.usesChecksums(disc))
        }
        // Engine DAT entries have actual file checksums, unlike disc-image catalogs.
        for (engine in listOf("doom", "quake", "quake2")) {
            assertTrue(engine, GameNameDatabases.files(engine).isNotEmpty())
            assertTrue(engine, GameNameDatabases.usesChecksums(engine))
        }
        assertEquals(listOf("metadat/no-intro/Atari - Jaguar.dat", "metadat/redump/Atari - Jaguar CD.dat"),
            GameNameDatabases.files("jaguar"))
        assertTrue(GameNameDatabases.usesChecksums("jaguar"))
        assertEquals(2, GameNameDatabases.files("nds").size)
        assertTrue(GameNameDatabases.usesChecksums("nds"))
        // Combined systems take every console they play.
        assertEquals(2, GameNameDatabases.files("gb").size)
        assertEquals(4, GameNameDatabases.files("megadrive").size)
    }

    @Test fun allSupportedSystemsHaveCatalogsExceptExplicitUpstreamGaps() {
        assertEquals(setOf("c128", "cbm2", "doom3"), GameSystems.all.map { it.id }.toSet() - GameNameDatabases.systems)
        assertEquals(listOf("metadat/no-intro/GCE - Vectrex.dat"), GameNameDatabases.files("vectrex"))
        assertEquals(listOf("metadat/no-intro/Magnavox - Odyssey2.dat", "metadat/no-intro/Philips - Videopac+.dat"),
            GameNameDatabases.files("odyssey2"))
        assertEquals(listOf("metadat/no-intro/Coleco - ColecoVision.dat"), GameNameDatabases.files("colecovision"))
        for (system in listOf("vectrex", "odyssey2", "colecovision")) assertTrue(GameNameDatabases.usesChecksums(system))
        assertTrue(GameNameDatabases.usesChecksums("pet"))
        assertFalse(GameNameDatabases.usesChecksums("wiiu"))
        // Arcade catalogs name whole ROM sets; DOS entries describe single files of an installation.
        assertEquals(listOf("metadat/fbneo-split/FBNeo - Arcade Games.dat", "metadat/mame-nonmerged/MAME 2003-Plus.dat"),
            GameNameDatabases.files("arcade"))
        assertTrue(GameNameDatabases.keysBySetName("arcade"))
        assertFalse(GameNameDatabases.usesChecksums("dos"))
        assertTrue(GameNameDatabases.usesChecksums("amiga"))
        assertTrue("dat/DOS.dat" in GameNameDatabases.rootDatFiles)
    }

    @Test fun onlyLibretroDatabaseFilesMayBeFetched() {
        val path = GameNameDatabases.files("gba").single()
        val url = HttpUrl.Builder().scheme("https").host(GameMetadataProviders.LIBRETRO_DATABASE_HOST)
            .addPathSegments(GameMetadataProviders.LIBRETRO_DATABASE_ROOT)
            .apply { path.split('/').forEach(::addPathSegment) }.build()
        assertEquals("https://raw.githubusercontent.com/libretro/libretro-database/master/metadat/no-intro/" +
            "Nintendo%20-%20Game%20Boy%20Advance.dat", url.toString())
        assertTrue(allowedGameProviderHost(GameMetadataProviderIds.LIBRETRO_DATABASE, url))
        assertFalse(allowedGameProviderHost(GameMetadataProviderIds.LIBRETRO_DATABASE,
            "https://raw.githubusercontent.com/someone/else/master/metadat/x.dat".toHttpUrl()))
        assertFalse(allowedGameProviderHost(GameMetadataProviderIds.LIBRETRO_DATABASE,
            "https://raw.githubusercontent.com/libretro/libretro-database/master/scripts/x.sh".toHttpUrl()))
        assertTrue(allowedGameProviderHost(GameMetadataProviderIds.LIBRETRO_DATABASE,
            "https://raw.githubusercontent.com/libretro/libretro-database/master/dat/Nintendo%20-%20Wii%20U.dat".toHttpUrl()))
        for (engine in listOf("doom" to "DOOM", "quake" to "Quake", "quake2" to "Quake II")) {
            assertEquals(listOf("dat/${engine.second}.dat"), GameNameDatabases.files(engine.first))
            val engineUrl = HttpUrl.Builder().scheme("https").host(GameMetadataProviders.LIBRETRO_DATABASE_HOST)
                .addPathSegments(GameMetadataProviders.LIBRETRO_DATABASE_ROOT).addPathSegment("dat")
                .addPathSegment("${engine.second}.dat").build()
            assertTrue(engine.first, allowedGameProviderHost(GameMetadataProviderIds.LIBRETRO_DATABASE, engineUrl))
        }
        assertFalse(allowedGameProviderHost(GameMetadataProviderIds.LIBRETRO_DATABASE,
            "https://raw.githubusercontent.com/libretro/libretro-database/master/dat/unapproved.dat".toHttpUrl()))
        // Name databases are not artwork: an image URL there is never accepted for Libretro.
        assertFalse(allowedGameProviderHost(GameMetadataProviderIds.LIBRETRO, url))
    }
}

package com.ambient.tv.games.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDiscGroupingTest {
    @Test fun numberedEngineCompanionsAreHiddenOnlyUnderTheirOwnPrimary() {
        val engines = mapOf("quake/id1/pak0.pak" to "quake", "quake/id1/PAK1.PAK" to "quake",
            "quake/hipnotic/pak0.pak" to "quake", "quake/hipnotic/pak2.pak" to "quake",
            "quake2/baseq2/pak0.pak" to "quake2", "quake2/baseq2/pak1.pak" to "quake2",
            "quake/standalone/pak1.pak" to "quake", "quake/id1/custom.pak" to "quake",
            "quake/id1/pak3.pak" to "quake2")
        val visible = GameDiscGrouping.visiblePaths(engines.keys, emptyMap(), engines)
        assertEquals(engines.keys - setOf("quake/id1/PAK1.PAK", "quake/hipnotic/pak2.pak", "quake2/baseq2/pak1.pak"), visible)
        assertTrue(GameDiscGrouping.isNumberedEngineCompanion("id1/PAK1.PAK"))
        assertFalse(GameDiscGrouping.isNumberedEngineCompanion("id1/pak0.pak"))
        assertFalse(GameDiscGrouping.isNumberedEngineCompanion("id1/custom.pak"))
    }

    @Test fun doomModPlaylistsNeverHideStandaloneWads() {
        val paths = setOf("Doom/mods.m3u", "Doom/base.wad", "Doom/mod.wad",
            "PSX/game.m3u", "PSX/disc.chd")
        val references = mapOf("Doom/mods.m3u" to setOf("Doom/base.wad", "Doom/mod.wad"),
            "PSX/game.m3u" to setOf("PSX/disc.chd"))
        assertEquals(paths - "PSX/disc.chd", GameDiscGrouping.visiblePaths(paths, references,
            modPlaylists = setOf("Doom/mods.m3u")))
        assertFalse(GameDiscGrouping.groupsDiscTitles(com.ambient.tv.games.GameSystems.byId("doom")!!))
        assertTrue(GameDiscGrouping.groupsDiscTitles(com.ambient.tv.games.GameSystems.byId("psx")!!))
    }

    @Test fun onePlaylistRepresentsTwoDiscsWithoutHidingOtherGames() {
        val paths = setOf("PSX/game.m3u", "PSX/disc1.cue", "PSX/disc2.chd", "PSX/other.chd")
        val refs = GameDiscGrouping.referenced("PSX/game.m3u", "disc1.cue\ndisc2.chd\n")
        val visible = GameDiscGrouping.visiblePaths(paths, mapOf("PSX/game.m3u" to refs))
        assertEquals(setOf("PSX/game.m3u", "PSX/other.chd"), visible)
    }
    @Test fun unsafeReferencesNeverHideCatalogItems() {
        val refs = GameDiscGrouping.referenced("Games/movie.m3u", "../Movies/movie.iso\n/absolute.iso\nSafe.chd")
        assertFalse("Movies/movie.iso" in refs)
        assertFalse("/absolute.iso" in refs)
        assertTrue("Unsafe playlist must hide nothing", refs.isEmpty())
    }
    @Test fun incompletePlaylistNeverHidesItsStillPlayableDiscs() {
        val paths = setOf("PSX/game.m3u", "PSX/disc1.cue", "PSX/other.chd")
        val refs = GameDiscGrouping.referenced("PSX/game.m3u", "disc1.cue\ndisc2.chd\n")
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, mapOf("PSX/game.m3u" to refs)))
    }

    @Test fun completePlaylistStillHidesEveryReferencedDisc() {
        val paths = setOf("PSX/game.m3u", "PSX/disc1.cue", "PSX/disc2.chd", "PSX/other.chd")
        val refs = GameDiscGrouping.referenced("PSX/game.m3u", "disc1.cue\ndisc2.chd\n")
        assertEquals(setOf("PSX/game.m3u", "PSX/other.chd"),
            GameDiscGrouping.visiblePaths(paths, mapOf("PSX/game.m3u" to refs)))
    }

    @Test fun standaloneCueRemainsAVisiblePlayableGame() {
        val paths = setOf("Dreamcast/game.gdi", "PSX/game.cue")
        val refs = mapOf("PSX/game.cue" to setOf("PSX/game.bin"))
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, refs))
    }

    @Test fun explicitRawDiscTracksAreHiddenUnderTheirDescriptorOnly() {
        val paths = setOf("PSX/game.cue", "PSX/track1.bin", "PSX/track2.bin", "PSX/standalone.bin")
        val refs = GameDiscGrouping.referenced("PSX/game.cue",
            "FILE track1.bin BINARY\nFILE track2.bin BINARY")
        assertEquals(setOf("PSX/game.cue", "PSX/standalone.bin"),
            GameDiscGrouping.visiblePaths(paths, mapOf("PSX/game.cue" to refs)))
        assertEquals(paths - "PSX/game.cue",
            GameDiscGrouping.visiblePaths(paths - "PSX/game.cue", mapOf("PSX/game.cue" to refs)))
    }
}

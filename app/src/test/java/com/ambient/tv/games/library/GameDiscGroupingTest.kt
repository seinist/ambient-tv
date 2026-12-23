package com.ambient.tv.games.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDiscGroupingTest {
    @Test fun boom3KeepsBaseAndExpansionSeparateAndHidesNumberedCompanions() {
        val games = listOf("base/pak000.pk4", "base/PAK001.PK4", "d3xp/pak000.pk4",
            "d3xp/pak001.pk4", "other/pak001.pk4", "demo/demo00.pk4", "demo/demo01.pk4").associateWith { "doom3" }
        assertEquals(setOf("base/pak000.pk4", "d3xp/pak000.pk4", "other/pak001.pk4", "demo/demo00.pk4"),
            GameDiscGrouping.visiblePaths(games.keys, emptyMap(), games))
    }

    @Test fun numberedEngineCompanionsAreHiddenOnlyUnderTheirOwnPrimary() {
        val engines = mapOf("quake/id1/pak0.pak" to "quake", "quake/id1/PAK1.PAK" to "quake",
            "quake/hipnotic/pak0.pak" to "quake", "quake/hipnotic/pak2.pak" to "quake",
            "quake2/baseq2/pak0.pak" to "quake2", "quake2/baseq2/pak1.pak" to "quake2",
            "quake/standalone/pak1.pak" to "quake", "quake/id1/custom.pak" to "quake",
            "quake/id1/pak3.pak" to "quake2")
        val visible = GameDiscGrouping.visiblePaths(engines.keys, emptyMap(), engines)
        assertEquals(engines.keys - setOf("quake/id1/PAK1.PAK", "quake/hipnotic/pak2.pak", "quake2/baseq2/pak1.pak",
            "quake/id1/custom.pak"), visible)
        assertTrue(GameDiscGrouping.isNumberedEngineCompanion("id1/PAK1.PAK"))
        assertFalse(GameDiscGrouping.isNumberedEngineCompanion("id1/pak0.pak"))
        assertFalse(GameDiscGrouping.isNumberedEngineCompanion("id1/custom.pak"))
    }

    @Test fun aQuakeDataFolderIsOneEntryEvenWithoutPak0() {
        val engines = mapOf("Quake 3/baseq3/pak1.pk3" to "quake3", "Quake 3/baseq3/pak8.pk3" to "quake3",
            "Quake 3/baseq3/zz-hires.pk3" to "quake3", "Quake 3/missionpack/pak0.pk3" to "quake3",
            "Quake 3/missionpack/pak1.pk3" to "quake3", "Quake 2/baseq2/pak2.pak" to "quake2",
            "Quake 2/baseq2/pak10.pak" to "quake2")
        assertEquals(setOf("Quake 3/baseq3/pak1.pk3", "Quake 3/missionpack/pak0.pk3", "Quake 2/baseq2/pak2.pak"),
            GameDiscGrouping.visiblePaths(engines.keys, emptyMap(), engines))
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
        val visible = GameDiscGrouping.visiblePaths(paths, mapOf("PSX/game.m3u" to refs, "PSX/disc1.cue" to setOf("PSX/track1.bin")))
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
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, mapOf("PSX/game.m3u" to refs, "PSX/disc1.cue" to setOf("PSX/track1.bin"))))
    }

    @Test fun completePlaylistStillHidesEveryReferencedDisc() {
        val paths = setOf("PSX/game.m3u", "PSX/disc1.cue", "PSX/disc2.chd", "PSX/other.chd")
        val refs = GameDiscGrouping.referenced("PSX/game.m3u", "disc1.cue\ndisc2.chd\n")
        assertEquals(setOf("PSX/game.m3u", "PSX/other.chd"),
            GameDiscGrouping.visiblePaths(paths, mapOf("PSX/game.m3u" to refs, "PSX/disc1.cue" to setOf("PSX/track1.bin"))))
    }

    @Test fun standaloneCueRemainsAVisiblePlayableGame() {
        val paths = setOf("Dreamcast/game.gdi", "PSX/game.cue")
        val refs = mapOf("PSX/game.cue" to setOf("PSX/game.bin"))
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, refs))
    }

    @Test fun malformedCueFileDirectivesNeverHidePlayableTracksOrDiscs() {
        val cue = "PSX/game.cue"
        val paths = setOf(cue, "PSX/track.bin", "PSX/other.chd")
        val valid = "FILE \"track.bin\" BINARY"
        val references = GameDiscGrouping.referenced(cue, valid)
        assertEquals(setOf("PSX/track.bin"), references)
        assertEquals(paths - "PSX/track.bin", GameDiscGrouping.visiblePaths(paths, mapOf(cue to references)))
        for (bad in listOf("FILE", "FILE \"missing.bin", "FILE missing.bin",
            "FILE \"missing.bin\" BINARY extra", "FILE \"missing.bin\"BINARY", "FILE ../bad.bin BINARY")) {
            val broken = GameDiscGrouping.referenced(cue, "$valid\n$bad")
            assertTrue(broken.isEmpty())
            assertEquals(paths, GameDiscGrouping.visiblePaths(paths, mapOf(cue to broken)))
            val playlist = "PSX/game.m3u"
            assertEquals(paths + playlist, GameDiscGrouping.visiblePaths(paths + playlist,
                mapOf(cue to broken, playlist to setOf(cue, "PSX/other.chd"))))
        }
        try {
            Thread.currentThread().interrupt()
            org.junit.Assert.assertThrows(java.io.InterruptedIOException::class.java) {
                GameDiscGrouping.referenced(cue, valid)
            }
        } finally { Thread.interrupted() }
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

    @Test fun cyclicAndSelfReferencingDescriptorsHideNothingRegardlessOfOrder() {
        val paths = setOf("a.m3u", "b.m3u", "disc.chd", "self.cue", "track.bin")
        val refs = linkedMapOf("a.m3u" to setOf("b.m3u", "disc.chd"),
            "b.m3u" to setOf("a.m3u"), "self.cue" to setOf("self.cue", "track.bin"))
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, refs))
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, refs.entries.reversed().associate { it.toPair() }))
    }

    @Test fun invalidNestedDescriptorsDoNotHidePlayableDiscs() {
        val paths = setOf("game.m3u", "nested.m3u", "disc.cue", "other.chd")
        val refs = mapOf("game.m3u" to setOf("nested.m3u", "other.chd"),
            "nested.m3u" to setOf("disc.cue"))
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, refs))
        val incomplete = refs + ("disc.cue" to setOf("missing.m3u"))
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, incomplete))
    }

    @Test fun validNestedPlaylistsAndSharedTracksAreGrouped() {
        val paths = setOf("game.m3u", "nested.m3u", "disc1.cue", "disc2.cue", "track.bin", "other.chd")
        val refs = mapOf("game.m3u" to setOf("nested.m3u"), "nested.m3u" to setOf("disc1.cue", "disc2.cue"),
            "disc1.cue" to setOf("track.bin"), "disc2.cue" to setOf("track.bin"))
        assertEquals(setOf("game.m3u", "other.chd"), GameDiscGrouping.visiblePaths(paths, refs))
    }

    @Test fun modPlaylistsCannotBeHiddenByDiscPlaylists() {
        val paths = setOf("game.m3u", "mods.m3u", "disc.chd")
        val refs = mapOf("game.m3u" to setOf("mods.m3u", "disc.chd"))
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, refs, modPlaylists = setOf("mods.m3u")))
    }

    @Test fun interruptedGroupingPropagatesCancellation() {
        try {
            Thread.currentThread().interrupt()
            org.junit.Assert.assertThrows(java.io.InterruptedIOException::class.java) {
                GameDiscGrouping.visiblePaths(setOf("game.cue", "track.bin"),
                    mapOf("game.cue" to setOf("track.bin")))
            }
        } finally { Thread.interrupted() }
    }

    @Test fun caseCollisionsAndFileDirectoryConflictsNeverHideTracks() {
        for (tracks in listOf(setOf("TRACK.bin", "track.bin"), setOf("track", "track/part.bin"))) {
            val paths = tracks + "disc.cue"
            assertEquals(paths, GameDiscGrouping.visiblePaths(paths, mapOf("disc.cue" to tracks)))
        }
    }

    @Test fun rootOverDepthLimitCannotHideItsImmediateChild() {
        val refs = (0..8).associate { "$it.m3u" to setOf("${it + 1}.m3u") } +
            ("9.m3u" to setOf("disc.chd"))
        val paths = refs.keys + "disc.chd"
        assertTrue("1.m3u" in GameDiscGrouping.visiblePaths(paths, refs))
    }

    @Test fun malformedGdiAndRootAbsoluteReferencesAreHandledConsistently() {
        assertTrue(GameDiscGrouping.referenced("disc.gdi", "2\n1 0 4 2352 track.bin 0").isEmpty())
        assertEquals(setOf("/track.bin"),
            GameDiscGrouping.referenced("/disc.gdi", "1\n1 0 4 2352 track.bin 0"))
    }

    @Test fun cancellationWithoutDescriptorsAndDuringFinalVisibilityIsPropagated() {
        fun expectInterrupted(action: () -> Unit) {
            try {
                org.junit.Assert.assertThrows(java.io.InterruptedIOException::class.java) { action() }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        }
        Thread.currentThread().interrupt()
        expectInterrupted { GameDiscGrouping.visiblePaths(emptySet(), emptyMap()) }
        Thread.currentThread().interrupt()
        expectInterrupted { GameDiscGrouping.referenced("not-a-descriptor.bin", "") }

        val original = linkedSetOf("quake/id1/pak0.pak", "quake/id1/pak1.pak", "other.chd")
        for (interruptAt in 1..original.size) {
            val paths = object : Set<String> by original {
                override fun iterator(): Iterator<String> {
                    val source = original.iterator()
                    var count = 0
                    return object : Iterator<String> {
                        override fun hasNext() = source.hasNext()
                        override fun next(): String = source.next().also {
                            if (++count == interruptAt) Thread.currentThread().interrupt()
                        }
                    }
                }
            }
            expectInterrupted { GameDiscGrouping.visiblePaths(paths, emptyMap()) }
        }
        val engines = mapOf("quake/id1/pak0.pak" to "quake", "quake/id1/pak1.pak" to "quake")
        val interruptingPaths = object : Set<String> by original {
            override fun contains(element: String): Boolean {
                Thread.currentThread().interrupt()
                return original.contains(element)
            }
        }
        expectInterrupted { GameDiscGrouping.visiblePaths(interruptingPaths, emptyMap(), engines) }
        assertEquals(listOf("quake/id1/pak0.pak", "other.chd"),
            GameDiscGrouping.visiblePaths(original, emptyMap(), engines).toList())
    }
    @Test fun crossSystemPlaylistsCannotHideUnrelatedGamesOrNestedDescriptors() {
        val paths = setOf("game.m3u", "nested.m3u", "psx.chd", "saturn.chd")
        val refs = mapOf("game.m3u" to setOf("nested.m3u", "psx.chd"),
            "nested.m3u" to setOf("saturn.chd"))
        val systems = mapOf("game.m3u" to "psx", "nested.m3u" to "saturn",
            "psx.chd" to "psx", "saturn.chd" to "saturn")
        assertEquals(paths - "saturn.chd", GameDiscGrouping.visiblePaths(paths, refs, systems = systems))
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, mapOf("game.m3u" to setOf("psx.chd", "saturn.chd")),
            systems = systems))
    }

    @Test fun explicitAssignmentsSurviveDiscAndEngineGrouping() {
        val paths = setOf("game.cue", "track.bin", "other.bin", "id1/pak0.pak", "id1/pak1.pak")
        val refs = mapOf("game.cue" to setOf("track.bin", "other.bin"))
        val engines = mapOf("id1/pak0.pak" to "quake", "id1/pak1.pak" to "quake")
        val systems = mapOf("game.cue" to "psx", "track.bin" to "genesis", "other.bin" to "psx") + engines
        assertEquals(setOf("game.cue", "id1/pak0.pak"), GameDiscGrouping.visiblePaths(paths, refs, engines,
            systems = systems))
        assertEquals(paths, GameDiscGrouping.visiblePaths(paths, refs, engines, systems = systems,
            protectedPaths = setOf("track.bin", "id1/pak1.pak")))
        assertEquals(paths - "track.bin", GameDiscGrouping.visiblePaths(paths, refs, engines, systems = systems,
            protectedPaths = setOf("other.bin", "id1/pak1.pak")))
    }

    @Test fun groupingChecksCooperativeCancellationAtEveryTraversalBoundary() {
        val paths = setOf("game.m3u", "nested.m3u", "disc.cue", "track.bin", "other.chd")
        val refs = mapOf("game.m3u" to setOf("nested.m3u", "other.chd"),
            "nested.m3u" to setOf("disc.cue"), "disc.cue" to setOf("track.bin"))
        var checkpoints = 0
        assertEquals(setOf("game.m3u"), GameDiscGrouping.visiblePaths(paths, refs, checkActive = { checkpoints++ }))
        assertTrue(checkpoints > paths.size)
        for (cancelAt in 1..checkpoints) {
            var count = 0
            org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
                GameDiscGrouping.visiblePaths(paths, refs, checkActive = {
                    if (++count == cancelAt) throw java.util.concurrent.CancellationException()
                })
            }
            assertEquals(cancelAt, count)
        }
    }

    @Test fun conflictingScanIdentitiesNeverSilentlyReplaceEarlierObservations() {
        data class Row(val id: String, val path: String, val size: Long)
        val snapshot = GameScanIdentity<Row>(Row::id, Row::path)
        val first = Row("1", "game.cue", 10)
        val second = Row("2", "track.bin", 20)
        assertTrue(snapshot.add(first))
        assertFalse(snapshot.add(first.copy()))
        assertTrue(snapshot.add(second))
        for (bad in listOf(first.copy(size = 11), first.copy(path = "other.cue"),
            first.copy(id = "3"), second.copy(id = first.id))) {
            org.junit.Assert.assertThrows(java.io.IOException::class.java) { snapshot.add(bad) }
            assertEquals(listOf(first, second), snapshot.values())
        }
        val descriptors = mutableMapOf<String, Set<String>>()
        recordGameScanDescriptor(descriptors, "game.cue", emptySet())
        recordGameScanDescriptor(descriptors, "game.cue", emptySet())
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            recordGameScanDescriptor(descriptors, "game.cue", setOf("track.bin"))
        }
        assertEquals(mapOf("game.cue" to emptySet<String>()), descriptors)
    }

    @Test fun scanSystemSnapshotOnlyInvalidatesForChangedMappings() {
        val mappings = mutableMapOf("game.chd" to "psx")
        val snapshot = GameScanSystemSnapshot("initial", mappings)
        var reads = 0
        fun verify(revision: String, current: Map<String, String>): Boolean =
            snapshot.matches(revision) { reads++; current }
        assertTrue(verify("initial", emptyMap()))
        assertEquals(0, reads)
        assertTrue(verify("renamed", mappings))
        assertEquals(1, reads)
        assertTrue(verify("renamed", emptyMap()))
        assertEquals(1, reads)
        mappings["game.chd"] = "saturn"
        assertFalse(verify("reassigned", mappings))
        assertFalse(verify("reassigned", mappings))
        assertEquals(3, reads)
        assertFalse(verify("removed", emptyMap()))
        assertFalse(verify("new", mapOf("game.chd" to "psx", "other.chd" to "psx")))
        assertTrue(verify("restored", mapOf("game.chd" to "psx")))
        assertTrue(verify("restored", emptyMap()))
        assertEquals(6, reads)
    }

}

package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class GameDiscCompanionsTest {
    @Test fun nestedPlaylistsAndMixedDescriptorsRequireEveryTrack() {
        val root = Files.createTempDirectory("ambient-disc-graph").toFile()
        try {
            fun write(path: String, text: String): File = File(root, path).apply {
                parentFile?.mkdirs()
                writeText(text)
            }
            val main = write("game.m3u", "Disc/sub.m3u\nDisc/disc.gdi\n")
            write("Disc/sub.m3u", "disc.cue\n")
            write("Disc/disc.cue", "FILE \"tracks/data.bin\" BINARY")
            write("Disc/disc.gdi", "1\n1 0 4 2352 tracks/data.bin 0\n")
            assertFalse(validateDiscCompanions(main))
            write("Disc/tracks/data.bin", "data")
            assertTrue(validateDiscCompanions(main))
            write("Disc/sub.m3u", "sub.m3u\n")
            assertFalse(validateDiscCompanions(main))
            write("Disc/sub.m3u", "../game.m3u\n")
            assertFalse(validateDiscCompanions(main))
            write("Disc/sub.m3u", "disc.cue\n")
            assertTrue(validateDiscCompanions(main))
            write("Disc/disc.gdi", "2\n1 0 4 2352 tracks/data.bin 0\n")
            assertFalse(validateDiscCompanions(main))
            write("Disc/disc.gdi", "1\n1 0 4 2352 tracks/data.bin 0\n")
            assertTrue(validateDiscCompanions(main))
            write("game.m3u", "Disc/disc.cue\ndisc/other.bin\n")
            write("disc/other.bin", "data")
            assertFalse(validateDiscCompanions(main))
            write("game.m3u", "x".repeat(GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES + 1))
            assertFalse(validateDiscCompanions(main))
        } finally { root.deleteRecursively() }
    }

    @Test fun malformedCueReferencesCannotPublishAnIncompleteDiscGraph() {
        val root = Files.createTempDirectory("ambient-cue-graph").toFile()
        try {
            val cue = File(root, "game.cue")
            File(root, "track.bin").writeText("data")
            val valid = "FILE \"track.bin\" BINARY"
            cue.writeText(valid)
            assertTrue(validateDiscCompanions(cue))
            for (bad in listOf("FILE", "FILE \"missing.bin", "FILE \"missing.bin\"", "FILE missing.bin",
                "FILE \"\" BINARY", "FILE \"missing.bin\"BINARY", "FILE \"missing.bin\" BINARY extra")) {
                cue.writeText("$valid\n$bad")
                assertFalse(validateDiscCompanions(cue))
            }
            cue.writeBytes(valid.toByteArray() + byteArrayOf(0xc3.toByte(), 0x28))
            assertFalse(validateDiscCompanions(cue))
        } finally { root.deleteRecursively() }
    }

    @Test fun sharedTracksReuseTheirValidatedPathsWithoutBypassingLimits() {
        val traversal = GameDiscCompanionTraversal()
        val paths = (0 until GameDiscCompanionTraversal.MAX_FILES).map { "Disc/Tracks/track$it.bin" }
        for (path in paths) {
            assertTrue(traversal.begin(path, 0))
            traversal.finish(path)
        }
        repeat(8) {
            for (path in paths) assertFalse(traversal.begin(path, 1))
        }
        assertThrows(IOException::class.java) { traversal.begin(paths.first(), 9) }
        assertThrows(IOException::class.java) { traversal.begin("extra.bin", 0) }
        for (path in listOf("x".repeat(4097), List(33) { "x" }.joinToString("/"), "Disc\\track.bin")) {
            assertThrows(IOException::class.java) { GameDiscCompanionTraversal().begin(path, 0) }
        }
        try {
            Thread.currentThread().interrupt()
            assertThrows(java.io.InterruptedIOException::class.java) { traversal.begin(paths.first(), 0) }
        } finally { Thread.interrupted() }
    }

    @Test fun traversalRejectsCyclesCollisionsAndExcessiveFileCount() {
        val traversal = GameDiscCompanionTraversal()
        assertTrue(traversal.begin("game.m3u", 0))
        assertThrows(IOException::class.java) { traversal.begin("game.m3u", 1) }
        traversal.finish("game.m3u")
        assertFalse(traversal.begin("game.m3u", 0))
        assertThrows(IOException::class.java) { traversal.begin("GAME.m3u", 0) }
        assertThrows(IOException::class.java) { traversal.begin("game.m3u/track.bin", 1) }
        assertThrows(IOException::class.java) { traversal.begin("track.bin", 9) }
        val bounded = GameDiscCompanionTraversal()
        repeat(GameDiscCompanionTraversal.MAX_FILES) { index ->
            val path = "track-$index.bin"
            assertTrue(bounded.begin(path, 0))
            bounded.finish(path)
        }
        assertThrows(IOException::class.java) { bounded.begin("extra.bin", 0) }
        for (unsafe in listOf("../x", "/x", "C:/x", ".hidden", "a//b", "a/./b")) {
            assertThrows(IOException::class.java) { discCompanionPath("x.m3u", unsafe) }
        }
        assertEquals("disc/tracks/a.bin", discCompanionPath("disc/sub.m3u", "tracks\\a.bin"))
    }

    @Test fun customReferenceLookupCannotPublishCancelledOrOversizedGraph() {
        val root = Files.createTempDirectory("disc-graph-cancel").toFile()
        try {
            val main = File(root, "game.wad").apply { writeText("data") }
            val track = File(root, "track.bin").apply { writeText("track") }
            assertEquals(listOf(main), collectDiscCompanionFiles(main) { emptyList() })
            assertEquals(listOf(main, track), collectDiscCompanionFiles(main) {
                List(GameDiscCompanionTraversal.MAX_FILES) { track.name }
            })
            assertNull(collectDiscCompanionFiles(main) {
                List(GameDiscCompanionTraversal.MAX_FILES + 1) { track.name }
            })
            for (references in listOf(emptyList(), listOf(track.name))) {
                try {
                    assertThrows(java.io.InterruptedIOException::class.java) {
                        collectDiscCompanionFiles(main) {
                            Thread.currentThread().interrupt()
                            references
                        }
                    }
                    assertTrue(Thread.currentThread().isInterrupted)
                } finally { Thread.interrupted() }
            }
        } finally { root.deleteRecursively() }
    }

}

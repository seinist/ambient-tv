package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GameDiscRemoteCacheTest {
    private class Fixture(root: File) {
        val main = File(root, "playlist.m3u").apply { writeText("disc/game.cue\n") }
        val cue = File(root, "disc/game.cue").apply {
            parentFile!!.mkdirs()
            writeText("FILE \"track.bin\" BINARY\n  TRACK 01 MODE1/2352\n    INDEX 01 00:00:00\n")
        }
        val track = File(root, "disc/track.bin").apply { writeBytes(ByteArray(32)) }
        val marker = File(root, ".complete")
        val rootStamp = discCacheStamp("${main.length()}:1", false)
        val entries = listOf(main, cue, track).associate { file ->
            val relative = file.relativeTo(root).invariantSeparatorsPath
            relative to FileEntry("nas", "share/$relative", file.name, false, file.length(), 1)
        }.toMutableMap()
        val calls = mutableListOf<String>()
        fun publish() = writeRemoteDiscCacheManifest(marker, main, rootStamp, entries.toList())
        suspend fun matches(stamp: String = rootStamp): Boolean =
            remoteDiscCacheMatches(marker, main, stamp) { relative ->
                calls += relative
                entries[relative] ?: throw IOException("missing source")
            }
    }

    @Test fun nestedGraphReuseAndEveryObservedCompanionChange() = runBlocking {
        val root = Files.createTempDirectory("disc-source-cache").toFile()
        try {
            val f = Fixture(root)
            f.publish()
            assertTrue(f.matches())
            assertEquals(f.entries.keys, f.calls.toSet())
            assertEquals(f.entries.size, f.calls.size)
            val original = f.entries.getValue("disc/track.bin")
            for (changed in listOf(
                original.copy(modified = 2), original.copy(size = 33),
                original.copy(path = "other/track.bin"), original.copy(sourceId = "other"),
                original.copy(name = "other.bin"), original.copy(directory = true),
                original.copy(size = 0), original.copy(modified = 0),
            )) {
                f.entries["disc/track.bin"] = changed
                assertFalse(f.matches())
                f.entries["disc/track.bin"] = original
                assertTrue(f.matches())
            }
            f.entries["disc/game.cue"] = f.entries.getValue("disc/game.cue").copy(modified = 2)
            assertFalse(f.matches())
            f.publish()
            assertTrue(f.matches())
        } finally { root.deleteRecursively() }
    }

    @Test fun legacyRootChangeAndLocalDamageNeverProbeObsoleteSources() = runBlocking {
        val root = Files.createTempDirectory("disc-source-migration").toFile()
        try {
            val f = Fixture(root)
            writeDiscCacheManifest(f.marker, f.main, f.rootStamp)
            assertFalse(f.matches())
            assertTrue(f.calls.isEmpty())
            f.publish()
            assertFalse(f.matches(discCacheStamp("${f.main.length()}:2", false)))
            assertTrue(f.calls.isEmpty())
            f.track.delete()
            assertFalse(f.matches())
            assertTrue(f.calls.isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun fingerprintsAreOrderIndependentAndLengthFramed() {
        val a = FileEntry("a", "bc", "d", false, 1, 1)
        val b = a.copy(sourceId = "ab", path = "c")
        val c = a.copy(path = "\uD800")
        val d = a.copy(path = "\uD801")
        fun stamp(vararg entries: Pair<String, FileEntry>) = discSourceStamp("root", entries.toList())
        assertEquals(stamp("x" to a, "y" to b), stamp("y" to b, "x" to a))
        assertNotEquals(stamp("x" to a), stamp("x" to b))
        assertNotEquals(stamp("x" to c), stamp("x" to d))
        assertThrows(IllegalArgumentException::class.java) { stamp("x" to a, "x" to b) }
    }

    @Test fun publicationRejectsChangedLocalGraphAndPreservesPreviousMarker() {
        val root = Files.createTempDirectory("disc-source-publish").toFile()
        try {
            val f = Fixture(root)
            f.publish()
            val oldMarker = f.marker.readBytes()
            f.track.writeBytes(ByteArray(33))
            assertThrows(IOException::class.java) { f.publish() }
            assertArrayEquals(oldMarker, f.marker.readBytes())
            f.track.writeBytes(ByteArray(32))
            val oldCue = f.cue.readText()
            File(f.cue.parentFile, "other.bin").writeBytes(ByteArray(32))
            f.cue.writeText(oldCue.replace("track.bin", "other.bin"))
            assertThrows(IOException::class.java) { f.publish() }
            assertArrayEquals(oldMarker, f.marker.readBytes())
            f.cue.writeText(oldCue)
            f.publish()
            assertArrayEquals(oldMarker, f.marker.readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun gdiTrackTableAndAllTrackMetadataParticipateInReuse() = runBlocking {
        val root = Files.createTempDirectory("disc-source-gdi").toFile()
        try {
            val main = File(root, "game.gdi").apply {
                writeText("2\n1 0 4 2352 track01.bin 0\n2 45000 4 2352 track02.bin 0\n")
            }
            val first = File(root, "track01.bin").apply { writeBytes(ByteArray(16)) }
            val second = File(root, "track02.bin").apply { writeBytes(ByteArray(32)) }
            val marker = File(root, ".complete")
            val rootStamp = discCacheStamp("${main.length()}:1", false)
            val entries = listOf(main, first, second).associate {
                it.name to FileEntry("nas", "share/${it.name}", it.name, false, it.length(), 1)
            }.toMutableMap()
            writeRemoteDiscCacheManifest(marker, main, rootStamp, entries.toList())
            assertTrue(remoteDiscCacheMatches(marker, main, rootStamp) { entries.getValue(it) })
            entries[second.name] = entries.getValue(second.name).copy(modified = 2)
            assertFalse(remoteDiscCacheMatches(marker, main, rootStamp) { entries.getValue(it) })
            val oldMarker = marker.readBytes()
            main.writeText("3\n1 0 4 2352 track01.bin 0\n2 45000 4 2352 track02.bin 0\n")
            assertFalse(remoteDiscCacheMatches(marker, main, rootStamp) { error("Malformed GDI must not stat") })
            assertThrows(IOException::class.java) {
                writeRemoteDiscCacheManifest(marker, main, rootStamp, entries.toList())
            }
            assertArrayEquals(oldMarker, marker.readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun customRootReferencesAndSharedTracksAreCheckedExactlyOnce() = runBlocking {
        val root = Files.createTempDirectory("disc-source-custom").toFile()
        try {
            val main = File(root, "doom.m3u").apply { writeText("game.wad\n") }
            val wad = File(root, "game.wad").apply { writeBytes(ByteArray(32)) }
            val marker = File(root, ".complete")
            val rootStamp = discCacheStamp("${main.length()}:1", true)
            val entries = listOf(main, wad).associate {
                it.name to FileEntry("nas", "share/${it.name}", it.name, false, it.length(), 1)
            }
            val refs: (File) -> List<String> = { listOf(wad.name, wad.name) }
            writeRemoteDiscCacheManifest(marker, main, rootStamp, entries.toList(), refs)
            val calls = mutableListOf<String>()
            assertTrue(remoteDiscCacheMatches(marker, main, rootStamp, refs) { relative ->
                calls += relative
                entries.getValue(relative)
            })
            assertEquals(listOf(main.name, wad.name), calls)
            assertFalse(remoteDiscCacheMatches(marker, main, discCacheStamp("${main.length()}:1", false), refs) {
                error("Wrong system marker must not stat")
            })
        } finally { root.deleteRecursively() }
    }

    @Test fun sourceFailuresAndCancellationNeverRewriteExistingMarker() = runBlocking {
        val root = Files.createTempDirectory("disc-source-failure").toFile()
        try {
            val f = Fixture(root)
            f.publish()
            val original = f.marker.readBytes()
            for (failure in listOf(IOException("offline"), CancellationException("cancelled"))) {
                val result = runCatching {
                    remoteDiscCacheMatches(f.marker, f.main, f.rootStamp) { throw failure }
                }
                assertSame(failure, result.exceptionOrNull())
                assertArrayEquals(original, f.marker.readBytes())
            }
        } finally { root.deleteRecursively() }
    }
}

package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class GameDiscCacheManifestTest {
    @Test fun allReachableFilesMustBeRecordedWithTheirExactLengths() {
        val root = Files.createTempDirectory("disc-cache-manifest").toFile()
        try {
            fun write(name: String, text: String) = File(root, name).apply {
                parentFile!!.mkdirs()
                writeText(text)
            }
            val main = write("game.m3u", "disc/a.cue\ndisc/b.gdi\n")
            val cue = write("disc/a.cue", "FILE \"tracks/data.bin\" BINARY")
            val gdi = write("disc/b.gdi", "1\n1 0 4 2352 tracks/data.bin 0\n")
            val track = write("disc/tracks/data.bin", "12345")
            val marker = File(root, ".complete")
            val stamp = discCacheStamp("12:34", false)
            val files = listOf(main, cue, track, gdi)
            assertEquals(files, collectDiscCompanionFiles(main))
            marker.writeText("12:34")
            assertFalse(discCacheManifestMatches(marker, main, stamp))
            writeDiscCacheManifest(marker, main, stamp)
            val valid = marker.readText()
            assertTrue(discCacheManifestMatches(marker, main, stamp))
            assertFalse(discCacheManifestMatches(marker, main, discCacheStamp("12:34", true)))
            assertFalse(discCacheManifestMatches(marker, main, discCacheStamp("12:35", false)))
            for (file in files) {
                val original = file.readBytes()
                file.appendBytes(byteArrayOf(1))
                assertFalse(discCacheManifestMatches(marker, main, stamp))
                file.writeBytes(original)
                assertTrue(discCacheManifestMatches(marker, main, stamp))
                writeGameCacheManifest(marker, root, stamp, files - file, 512)
                assertFalse(discCacheManifestMatches(marker, main, stamp))
                marker.writeText(valid)
            }
            val extra = write("extra.bin", "12345")
            writeGameCacheManifest(marker, root, stamp, files + extra, 512)
            assertFalse(discCacheManifestMatches(marker, main, stamp))
            marker.writeText(valid)
            write("disc/tracks/xxxx.bin", "12345")
            val original = cue.readText()
            cue.writeText(original.replace("data.bin", "xxxx.bin"))
            assertEquals(original.toByteArray().size.toLong(), cue.length())
            assertFalse(discCacheManifestMatches(marker, main, stamp))
            cue.writeText(original)
            assertTrue(discCacheManifestMatches(marker, main, stamp))
            track.delete()
            assertFalse(discCacheManifestMatches(marker, main, stamp))
            assertThrows(IOException::class.java) { writeDiscCacheManifest(marker, main, stamp) }
            track.writeText("12345")
            assertTrue(discCacheManifestMatches(marker, main, stamp))
            var calls = 0
            val references: (File) -> List<String> = { calls++; listOf("disc/a.cue", "disc/b.gdi") }
            val doomStamp = discCacheStamp("12:34", true)
            writeDiscCacheManifest(marker, main, doomStamp, references)
            assertTrue(discCacheManifestMatches(marker, main, doomStamp, references))
            assertEquals(2, calls)
        } finally { root.deleteRecursively() }
    }
}

package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.InterruptedIOException
import java.nio.file.Files

class GameCacheManifestCancellationTest {
    @Test fun invalidRootOrMarkerCannotSwallowCancellation() {
        val base = Files.createTempDirectory("cache-cancellation").toFile()
        try {
            val root = File(base, "content").apply { mkdir() }
            val missing = File(base, "missing")
            val marker = File(base, ".complete")
            val invalidRoot = object : File(missing.path) {
                override fun getAbsoluteFile(): File {
                    Thread.currentThread().interrupt()
                    return super.getAbsoluteFile()
                }
            }
            // Production resolves the marker through absoluteFile, which returns a plain
            // File; inject the failure there so the overridden access is actually reached.
            val invalidMarker = object : File(marker.path) {
                override fun getAbsoluteFile(): File {
                    Thread.currentThread().interrupt()
                    throw SecurityException("Injected marker access failure")
                }
            }
            for (single in listOf(false, true)) {
                fun read(file: File, content: File): Any? =
                    if (single) readSingleStageCacheRecord(file, content, "stamp")
                    else readGameCacheManifest(file, content, "stamp", 1)
                assertNull(read(marker, missing))
                for ((file, content) in listOf(marker to missing, marker to invalidRoot, invalidMarker to root)) {
                    try {
                        if (content === missing) Thread.currentThread().interrupt()
                        assertThrows(InterruptedIOException::class.java) { read(file, content) }
                        assertTrue(Thread.currentThread().isInterrupted)
                    } finally { Thread.interrupted() }
                }
                val rom = File(root, "game.bin").apply { writeText("x") }
                marker.writeText("stamp\ngame.bin\t1")
                assertEquals(if (single) rom else listOf(rom), read(marker, root))
            }
        } finally { base.deleteRecursively() }
    }
}

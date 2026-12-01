package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class GameRomCopyPublishTest {
    @Test fun onlyCompleteCopiesReplaceTheDestination() {
        runBlocking {
            val root = Files.createTempDirectory("game-copy-publish").toFile()
            try {
                val target = File(root, "game.bin")
                val original = "original".toByteArray()
                for (size in listOf(0, 1, 4096, 262145, 1048576)) {
                    val bytes = ByteArray(size) { it.toByte() }
                    target.writeBytes(original)
                    assertEquals(size.toLong(), publishGameCopy(target, {}) { out ->
                        out.write(bytes)
                        assertArrayEquals(original, target.readBytes())
                        size.toLong()
                    })
                    assertArrayEquals(bytes, target.readBytes())
                    for (fault in 0..4) {
                        target.writeBytes(original)
                        var checks = 0
                        val result = runCatching {
                            publishGameCopy(target, {
                                if (++checks == 2 && fault == 3) throw CancellationException()
                            }) { out ->
                                out.write(bytes)
                                when (fault) {
                                    0 -> throw IOException("source read or close failed")
                                    1 -> size.toLong() + 1
                                    2 -> -1L
                                    3 -> size.toLong()
                                    else -> throw CancellationException()
                                }
                            }
                        }
                        assertTrue(result.isFailure)
                        assertArrayEquals(original, target.readBytes())
                        assertEquals(listOf(target), root.listFiles()!!.toList())
                    }
                }
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun refusesLinkedDestinationsAndPreservesExistingDirectoryOnMoveFailure() {
        runBlocking {
            val root = Files.createTempDirectory("game-copy-path").toFile()
            try {
                val outside = File(root, "outside").apply { writeText("keep") }
                val link = File(root, "link")
                Files.createSymbolicLink(link.toPath(), outside.toPath())
                assertTrue(runCatching { publishGameCopy(link, {}) { it.write(1); 1L } }.isFailure)
                assertEquals("keep", outside.readText())
                assertTrue(Files.isSymbolicLink(link.toPath()))
                val dir = File(root, "dir").apply { mkdir(); File(this, "keep").writeText("keep") }
                assertTrue(runCatching { publishGameCopy(dir, {}) { it.write(1); 1L } }.isFailure)
                assertEquals("keep", File(dir, "keep").readText())
                val alias = File(root, "alias")
                Files.createSymbolicLink(alias.toPath(), dir.toPath())
                assertTrue(runCatching { publishGameCopy(File(alias, "new"), {}) { it.write(1); 1L } }.isFailure)
                assertFalse(File(dir, "new").exists())
                assertTrue(root.listFiles()!!.none { it.name.endsWith(".partial") })
                link.delete()
                alias.delete()
            } finally { root.deleteRecursively() }
        }
    }
}

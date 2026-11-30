package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GameRomCopyStageIdentityTest {
    @Test fun replacedStageNeverPublishesOverExistingGame() = runBlocking {
        val root = Files.createTempDirectory("game-copy-stage-identity").toFile()
        try {
            val target = File(root, "game.bin")
            val outside = File(root, "outside.bin")
            val old = byteArrayOf(9, 8, 7)
            for (size in listOf(0, 1, 128, 262143, 262144, 262145)) {
                val bytes = ByteArray(size) { it.toByte() }
                outside.writeBytes(bytes)
                for (fault in 0..3) {
                    target.writeBytes(old)
                    var identityAvailable = false
                    val moved = File(root, "detached.bin")
                    val result = runCatching {
                        publishGameCopy(target, {}) { out ->
                            out.write(bytes)
                            val stage = root.listFiles()!!.single { it.name.endsWith(".partial") }.toPath()
                            identityAvailable = Files.readAttributes(stage, BasicFileAttributes::class.java,
                                LinkOption.NOFOLLOW_LINKS).fileKey() != null
                            if (fault != 0 && (fault != 2 || identityAvailable)) {
                                Files.move(stage, moved.toPath())
                                when (fault) {
                                    1 -> Files.createSymbolicLink(stage, outside.toPath())
                                    2 -> Files.write(stage, bytes)
                                    3 -> Files.createDirectory(stage)
                                }
                            }
                            size.toLong()
                        }
                    }
                    if (fault == 0 || (fault == 2 && !identityAvailable)) {
                        assertEquals(size.toLong(), result.getOrThrow())
                        assertArrayEquals(bytes, target.readBytes())
                    } else {
                        assertTrue(result.exceptionOrNull() is IOException)
                        assertArrayEquals(old, target.readBytes())
                    }
                    assertArrayEquals(bytes, outside.readBytes())
                    val stages = root.listFiles()!!.filter { it.name.endsWith(".partial") }
                    if (fault == 0 || (fault == 2 && !identityAvailable)) {
                        assertTrue(stages.isEmpty())
                    } else {
                        val foreign = stages.single()
                        when (fault) {
                            1 -> assertTrue(Files.isSymbolicLink(foreign.toPath()))
                            2 -> assertArrayEquals(bytes, foreign.readBytes())
                            3 -> assertTrue(foreign.isDirectory)
                        }
                        Files.delete(foreign.toPath())
                    }
                    if (moved.exists()) assertTrue(moved.delete())
                }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun stageChangedByFinalCallbackIsNotPublished() = runBlocking {
        val root = Files.createTempDirectory("game-copy-final-check").toFile()
        try {
            val target = File(root, "game.bin")
            val outside = File(root, "outside.bin")
            val old = byteArrayOf(9, 8, 7)
            for (size in listOf(0, 1, 128, 262144, 262145)) {
                val bytes = ByteArray(size) { it.toByte() }
                outside.writeBytes(bytes)
                target.writeBytes(old)
                var checks = 0
                val result = runCatching {
                    publishGameCopy(target, {
                        if (++checks == 2) {
                            val stage = root.listFiles()!!.single { it.name.endsWith(".partial") }.toPath()
                            Files.delete(stage)
                            Files.createSymbolicLink(stage, outside.toPath())
                        }
                    }) { out -> out.write(bytes); size.toLong() }
                }
                assertEquals(2, checks)
                assertTrue(result.exceptionOrNull() is IOException)
                assertArrayEquals(old, target.readBytes())
                assertArrayEquals(bytes, outside.readBytes())
                val foreign = root.listFiles()!!.single { it.name.endsWith(".partial") }
                assertTrue(Files.isSymbolicLink(foreign.toPath()))
                Files.delete(foreign.toPath())
            }
        } finally { root.deleteRecursively() }
    }
    @Test fun wrappedWriterFailureCannotPublishOrLoseCancellation() = runBlocking {
        val root = Files.createTempDirectory("rom-copy-wrapped").toFile()
        try {
            val target = File(root, "rom.bin").apply { writeText("old") }
            for (suppressed in listOf(false, true)) {
                val cancel = java.util.concurrent.CancellationException("stop")
                val wrapper = IOException("close")
                if (suppressed) wrapper.addSuppressed(cancel) else wrapper.initCause(cancel)
                val failure = runCatching {
                    publishGameCopy(target, {}) {
                        it.write(byteArrayOf(1, 2, 3))
                        throw wrapper
                    }
                }.exceptionOrNull()
                assertSame(cancel, failure)
                assertEquals("old", target.readText())
                assertEquals(listOf(target), root.listFiles()!!.toList())
            }
        } finally { root.deleteRecursively() }
    }
}

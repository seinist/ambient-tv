package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class GameSaveFileIOTest {
    @Test fun exactBoundedReadsAndWritesRespectOnlyTheTrustedRootAlias() {
        val temp = Files.createTempDirectory("game-save-io").toFile()
        try {
            val root = File(temp, "root").apply { mkdir() }
            val alias = File(temp, "alias")
            Files.createSymbolicLink(alias.toPath(), root.toPath())
            val io = GameSaveFileIO(alias)
            val dir = io.directory(File(alias, "games/states/key"))
            assertEquals(File(root, "games/states/key"), dir)
            val file = File(dir, "auto.state")
            for (size in listOf(1, 7, 65535, 65536, 65537, 131073)) {
                val data = ByteArray(size) { (it % 127).toByte() }
                io.write(File(alias, "games/states/key/auto.state"), data)
                assertArrayEquals(data, io.read(file))
                assertEquals(size.toLong(), io.stat(file)!!.size())
                if (size > 1) assertNull(io.read(file, size.toLong() - 1))
                io.write(file, byteArrayOf())
                assertArrayEquals(data, io.read(file))
            }
            val oversized = File(dir, "big.state")
            RandomAccessFile(oversized, "rw").use { it.setLength(GameSaveFileIO.MAX_BYTES + 1) }
            assertNull(io.read(oversized))
            assertNull(io.read(File(dir, "missing")))
            assertNull(io.read(File(dir, "empty").apply { createNewFile() }))
            assertFalse(dir.listFiles()!!.any { it.name.endsWith(".partial") })
        } finally { temp.deleteRecursively() }
    }

    @Test fun linkedFilesAndDirectoriesAndTraversalNeverReachForeignSaves() {
        val temp = Files.createTempDirectory("game-save-ownership").toFile()
        try {
            val root = File(temp, "root").apply { mkdir() }
            val outside = File(temp, "outside").apply { mkdir() }
            val foreign = File(outside, "save").apply { writeText("keep") }
            val io = GameSaveFileIO(root)
            val directory = io.directory(File(root, "games/states"))
            val parentLink = File(root, "link")
            Files.createSymbolicLink(parentLink.toPath(), outside.toPath())
            val linkedFile = File(directory, "link")
            Files.createSymbolicLink(linkedFile.toPath(), foreign.toPath())
            val dangling = File(directory, "dangling")
            Files.createSymbolicLink(dangling.toPath(), File(outside, "missing").toPath())
            for (bad in listOf(foreign, File(root, "../outside/save"),
                File(root, "games/../games/states/save"), File(parentLink, "save"), linkedFile, dangling, directory)) {
                assertNull(io.read(bad))
                assertNull(io.stat(bad))
                assertThrows(IOException::class.java) { io.write(bad, byteArrayOf(1)) }
                assertEquals("keep", foreign.readText())
            }
            val existing = File(directory, "existing").apply { writeText("old") }
            assertThrows(IOException::class.java) { io.preflightWrite(listOf(existing, linkedFile)) }
            assertEquals("old", existing.readText())
            assertThrows(IOException::class.java) { io.directory(File(parentLink, "created")) }
            assertFalse(File(outside, "created").exists())
            assertTrue(Files.isSymbolicLink(linkedFile.toPath()))
        } finally { temp.deleteRecursively() }
    }

    @Test fun cancelledAndConcurrentWritersNeverPublishPartialBuffers() {
        val root = Files.createTempDirectory("game-save-concurrent").toFile()
        val pool = Executors.newFixedThreadPool(3)
        try {
            val io = GameSaveFileIO(root)
            val target = File(root, "auto.state")
            val a = ByteArray(131073) { 3 }
            val b = ByteArray(131073) { 7 }
            io.write(target, a)
            Thread.currentThread().interrupt()
            try {
                assertThrows(InterruptedIOException::class.java) { io.write(target, b) }
                assertThrows(InterruptedIOException::class.java) { io.read(target) }
            } finally { Thread.interrupted() }
            assertArrayEquals(a, io.read(target))
            repeat(8) {
                val go = CountDownLatch(1)
                val done = AtomicBoolean(false)
                val reader = pool.submit {
                    go.await()
                    while (!done.get()) {
                        val bytes = io.read(target) ?: continue // Observed replacement fails closed.
                        assertTrue(bytes.contentEquals(a) || bytes.contentEquals(b))
                    }
                }
                val first = pool.submit { go.await(); repeat(4) { io.write(target, a) } }
                val second = pool.submit { go.await(); repeat(4) { io.write(target, b) } }
                go.countDown()
                try {
                    first.get(10, TimeUnit.SECONDS)
                    second.get(10, TimeUnit.SECONDS)
                } finally { done.set(true) }
                reader.get(10, TimeUnit.SECONDS)
                val final = io.read(target)!!
                assertTrue(final.contentEquals(a) || final.contentEquals(b))
                assertEquals(listOf("auto.state"), root.list()!!.toList())
            }
        } finally {
            pool.shutdownNow()
            root.deleteRecursively()
        }
    }
}

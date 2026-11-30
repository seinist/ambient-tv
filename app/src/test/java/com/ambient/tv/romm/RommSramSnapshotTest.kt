package com.ambient.tv.romm

import com.ambient.tv.games.GameSaveFileIO
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class RommSramSnapshotTest {
    @Test fun contentStampDetectsSameSizeAndTimestampChanges() {
        val root = Files.createTempDirectory("sram-snapshot").toFile()
        try {
            val io = GameSaveFileIO(root)
            val file = File(root, "game.srm")
            val old = byteArrayOf(1, 2, 3)
            val next = byteArrayOf(9, 8, 7)
            io.write(file, old)
            Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(1700000000000L))
            fun capture() = RommSramSnapshot.capture({ io.stat(file) }, { io.read(file) }, {})
            val first = capture()
            assertTrue(first.matchesMirror("3:1700000000000"))
            assertTrue(first.matchesMirror(first.stamp))
            assertTrue(first.matchesMirror(RommSramSnapshot.stampFor(old, 0L, {})))
            assertFalse(first.matchesMirror("3:not-a-time:" + first.digest))
            assertFalse(first.matchesMirror(first.stamp + ":extra"))
            file.writeBytes(next)
            Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(first.modified))
            assertFalse(io.matches(file, first.attributes, first.bytes, {}))
            val second = capture()
            assertFalse(second.matchesMirror(first.stamp))
            assertTrue(second.matchesMirror(second.stamp))
            assertFalse(io.writeIfUnchanged(file, old) { io.matches(file, first.attributes, first.bytes, {}) })
            assertArrayEquals(next, file.readBytes())
            assertTrue(io.writeIfUnchanged(file, old) { io.matches(file, second.attributes, second.bytes, {}) })
            assertArrayEquals(old, file.readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun missingOrChangedSnapshotsCannotOverwriteNewSave() {
        val root = Files.createTempDirectory("sram-absence").toFile()
        try {
            val io = GameSaveFileIO(root)
            val file = File(root, "game.srm")
            val missing = RommSramSnapshot.capture({ io.stat(file) }, { error("Missing read") }, {})
            assertFalse(missing.exists)
            assertFalse(missing.matchesMirror(missing.stamp))
            assertTrue(io.matches(file, null, missing.bytes, {}))
            io.write(file, byteArrayOf(5))
            assertFalse(io.writeIfUnchanged(file, byteArrayOf(7)) { io.matches(file, null, missing.bytes, {}) })
            assertArrayEquals(byteArrayOf(5), file.readBytes())
            assertThrows(IOException::class.java) {
                RommSramSnapshot.capture({ io.stat(file) }, {
                    val bytes = io.read(file)
                    io.write(file, byteArrayOf(8, 9))
                    bytes
                }, {})
            }
            assertArrayEquals(byteArrayOf(8, 9), file.readBytes())
            assertEquals(setOf(file.name), root.list()!!.toSet())
        } finally { root.deleteRecursively() }
    }

    @Test fun normalWriterCannotInterleaveWithConditionalCompareAndRename() {
        val root = Files.createTempDirectory("sram-publication").toFile()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val normalDone = CountDownLatch(1)
        val error = AtomicReference<Throwable?>()
        try {
            val io = GameSaveFileIO(root)
            val other = GameSaveFileIO(root)
            val file = File(root, "game.srm")
            io.write(file, byteArrayOf(1))
            val baseline = RommSramSnapshot.capture({ io.stat(file) }, { io.read(file) }, {})
            val conditional = Thread {
                try {
                    check(io.writeIfUnchanged(file, byteArrayOf(2)) {
                        val same = io.matches(file, baseline.attributes, baseline.bytes, {})
                        entered.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                        same
                    })
                } catch (failure: Throwable) { error.set(failure) }
            }
            val normal = Thread {
                try { other.write(file, byteArrayOf(3)) }
                catch (failure: Throwable) { error.set(failure) }
                finally { normalDone.countDown() }
            }
            conditional.start()
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS))
                normal.start()
                assertFalse(normalDone.await(100, TimeUnit.MILLISECONDS))
            } finally { release.countDown() }
            conditional.join(10000)
            normal.join(10000)
            assertFalse(conditional.isAlive)
            assertFalse(normal.isAlive)
            error.get()?.let { throw AssertionError(it) }
            assertArrayEquals(byteArrayOf(3), file.readBytes())
            assertEquals(setOf(file.name), root.list()!!.toSet())
        } finally {
            release.countDown()
            root.deleteRecursively()
        }
    }

    @Test fun strictStatusRejectsUnsafeTargetsAndMissingGuardChecksCancellation() {
        val root = Files.createTempDirectory("sram-strict").toFile()
        try {
            val io = GameSaveFileIO(root)
            val file = File(root, "game.srm")
            assertNull(io.statStrict(file))
            var checks = 0
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                io.matches(file, null, ByteArray(0)) {
                    if (++checks == 2) throw java.util.concurrent.CancellationException()
                }
            }
            val outside = File(root, "outside").apply { writeText("keep") }
            Files.createSymbolicLink(file.toPath(), outside.toPath())
            assertThrows(IOException::class.java) { io.statStrict(file) }
            assertThrows(IOException::class.java) { io.writeIfUnchanged(file, byteArrayOf(7)) { true } }
            assertEquals("keep", outside.readText())
            assertTrue(Files.isSymbolicLink(file.toPath()))
        } finally { root.deleteRecursively() }
    }

    @Test fun cancellationDuringGuardDoesNotPublish() {
        val root = Files.createTempDirectory("sram-cancel").toFile()
        try {
            val io = GameSaveFileIO(root)
            val file = File(root, "game.srm")
            val bytes = ByteArray(150000) { it.toByte() }
            io.write(file, bytes)
            val original = RommSramSnapshot.capture({ io.stat(file) }, { io.read(file) }, {})
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                io.writeIfUnchanged(file, byteArrayOf(9)) {
                    var checks = 0
                    io.matches(file, original.attributes, original.bytes) {
                        if (++checks == 4) throw java.util.concurrent.CancellationException()
                    }
                }
            }
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(setOf(file.name), root.list()!!.toSet())
        } finally { root.deleteRecursively() }
    }
}

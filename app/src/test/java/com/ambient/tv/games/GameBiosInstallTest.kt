package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class GameBiosInstallTest {
    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun inDirectory(block: (File, File) -> Unit) {
        val root = Files.createTempDirectory("bios-install").toFile()
        try { block(root, File(root, "firmware.bin")) } finally { root.deleteRecursively() }
    }

    private fun reader(bytes: ByteArray, chunk: Int): (Long, ByteArray, Int) -> Int = { pos, buffer, count ->
        if (pos == bytes.size.toLong()) -1 else minOf(chunk, count, bytes.size - pos.toInt()).also {
            bytes.copyInto(buffer, 0, pos.toInt(), pos.toInt() + it)
        }
    }

    @Test fun shortReadsAndUnknownSizesPublishOnlyTheCompleteVerifiedFile() = inDirectory { root, target ->
        val old = byteArrayOf(1, 2, 3)
        for (size in listOf(1, 7, 65535, 65536, 65537, 130001)) {
            val data = ByteArray(size).also(Random(size.toLong())::nextBytes)
            for (chunk in listOf(1, 17, 4096, 65536)) for (declared in listOf(size.toLong(), 0L, -1L)) {
                target.writeBytes(old)
                val read = reader(data, chunk)
                GameBiosInstall.install(target, declared, listOf(md5(data).uppercase())) { pos, buffer, count ->
                    if (pos % 4096L == 0L) assertArrayEquals(old, target.readBytes())
                    read(pos, buffer, count)
                }
                assertArrayEquals(data, target.readBytes())
                assertEquals(1, root.listFiles()!!.size)
            }
        }
    }

    @Test fun invalidReadsSizesChecksumsAndCancellationPreservePreviousFirmware() = inDirectory { root, target ->
        val old = byteArrayOf(1, 2, 3)
        target.writeBytes(old)
        val digest = md5(old)
        for (read in listOf<(Long, ByteArray, Int) -> Int>(
            { _, _, _ -> -2 }, { _, _, count -> count + 1 }, { _, _, _ -> 0 },
            { _, _, _ -> -1 }, reader(byteArrayOf(1), 1), reader(byteArrayOf(9, 8, 7), 3),
            reader(byteArrayOf(1, 2, 3, 4), 4),
        )) {
            assertThrows(IOException::class.java) { GameBiosInstall.install(target, 3, listOf(digest), read) }
            assertArrayEquals(old, target.readBytes())
            assertEquals(1, root.listFiles()!!.size)
        }
        assertThrows(IOException::class.java) {
            GameBiosInstall.install(target, 32L * 1024 * 1024 + 1, listOf(digest)) { _, _, _ ->
                throw AssertionError("Oversized input must not be read")
            }
        }
        assertThrows(IOException::class.java) {
            GameBiosInstall.install(target, 0, listOf(digest)) { _, buffer, count -> buffer.fill(0, 0, count); count }
        }
        Thread.currentThread().interrupt()
        try {
            assertThrows(java.io.InterruptedIOException::class.java) {
                GameBiosInstall.install(target, 3, listOf(digest), reader(old, 3))
            }
        } finally { Thread.interrupted() }
        assertArrayEquals(old, target.readBytes())
        assertEquals(1, root.listFiles()!!.size)
    }

    @Test fun simultaneousImportsHaveIndependentStagesAndNeverPublishMixedFirmware() = inDirectory { root, target ->
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(10) {
                val ready = CountDownLatch(2)
                val go = CountDownLatch(1)
                val inputs = listOf(ByteArray(8192) { 11 }, ByteArray(8192) { 22 })
                val old = byteArrayOf(1, 2, 3)
                target.writeBytes(old)
                val futures = inputs.map { data ->
                    pool.submit {
                        val read = reader(data, 1000)
                        GameBiosInstall.install(target, data.size.toLong(), listOf(md5(data))) { pos, buffer, count ->
                            if (pos == 0L) {
                                ready.countDown()
                                check(go.await(10, TimeUnit.SECONDS))
                            }
                            read(pos, buffer, count)
                        }
                    }
                }
                try {
                    assertTrue(ready.await(10, TimeUnit.SECONDS))
                    assertEquals(2, root.listFiles()!!.count { it.name.endsWith(".partial") })
                    assertArrayEquals(old, target.readBytes())
                } finally { go.countDown() }
                futures.forEach { it.get(10, TimeUnit.SECONDS) }
                assertTrue(inputs.any { it.contentEquals(target.readBytes()) })
                assertEquals(1, root.listFiles()!!.size)
            }
        } finally { pool.shutdownNow() }
    }
    @Test fun stalledReadAfterValidPrefixIsNotEof() = inDirectory { root, target ->
        val old = byteArrayOf(9, 8, 7)
        val data = byteArrayOf(1, 2, 3)
        for (size in listOf(-1L, 0L, 3L)) for (invalid in listOf(0, -2, Int.MAX_VALUE)) {
            target.writeBytes(old)
            val read = reader(data, 2)
            assertThrows(IOException::class.java) {
                GameBiosInstall.install(target, size, listOf(md5(data))) { pos, buffer, count ->
                    if (pos == data.size.toLong()) invalid else read(pos, buffer, count)
                }
            }
            assertArrayEquals(old, target.readBytes())
            assertEquals(1, root.listFiles()!!.size)
        }
    }

    @Test fun knownSizeBoundsReadsAndInterruptDuringReadPreservesOldFirmware() = inDirectory { root, target ->
        val old = byteArrayOf(9, 8, 7)
        for (size in listOf(1, 7, 65535, 65536, 65537)) {
            target.writeBytes(old)
            val data = ByteArray(size + 1)
            val read = reader(data, 257)
            var consumed = 0L
            assertThrows(IOException::class.java) {
                GameBiosInstall.install(target, size.toLong(), listOf(md5(data))) { pos, buffer, count ->
                    assertTrue(buffer.size <= minOf(size, 65536))
                    assertTrue(count > 0 && count <= size - pos + 1)
                    read(pos, buffer, count).also { consumed = pos + it }
                }
            }
            assertEquals(size + 1L, consumed)
            assertArrayEquals(old, target.readBytes())
            assertEquals(1, root.listFiles()!!.size)
        }
        try {
            assertThrows(java.io.InterruptedIOException::class.java) {
                GameBiosInstall.install(target, old.size.toLong(), listOf(md5(old))) { _, buffer, count ->
                    old.copyInto(buffer, 0, 0, count)
                    Thread.currentThread().interrupt()
                    count
                }
            }
        } finally { Thread.interrupted() }
        assertArrayEquals(old, target.readBytes())
        assertEquals(1, root.listFiles()!!.size)
    }


    @Test fun cancellationWinsOverSizeAndChecksumRejection() = inDirectory { root, target ->
        val old = byteArrayOf(9, 8, 7)
        val data = byteArrayOf(1, 2, 3)
        target.writeBytes(old)
        try {
            Thread.currentThread().interrupt()
            assertThrows(java.io.InterruptedIOException::class.java) {
                GameBiosInstall.install(target, 32L * 1024 * 1024 + 1, listOf(md5(data))) { _, _, _ ->
                    throw AssertionError("Cancelled input must not be read")
                }
            }
        } finally { Thread.interrupted() }
        for (candidate in listOf(md5(data), md5(old))) for (interruptAtEnd in listOf(false, true)) {
            val allowlist = object : AbstractCollection<String>() {
                override val size = 1
                override fun iterator() = object : Iterator<String> {
                    private var consumed = false
                    override fun hasNext(): Boolean {
                        if (consumed && interruptAtEnd) Thread.currentThread().interrupt()
                        return !consumed
                    }
                    override fun next(): String {
                        check(!consumed)
                        consumed = true
                        if (!interruptAtEnd) Thread.currentThread().interrupt()
                        return candidate
                    }
                }
            }
            // A successful match short-circuits iteration without calling hasNext again.
            if (interruptAtEnd && candidate == md5(data)) continue
            try {
                assertThrows(java.io.InterruptedIOException::class.java) {
                    GameBiosInstall.install(target, data.size.toLong(), allowlist, reader(data, 2))
                }
            } finally { Thread.interrupted() }
            assertArrayEquals(old, target.readBytes())
            assertEquals(1, root.listFiles()!!.size)
        }
    }

    @Test fun stageReplacementCannotPublishUnverifiedFirmware() = inDirectory { root, target ->
        val old = byteArrayOf(9, 8, 7)
        val data = ByteArray(8193) { (it % 127).toByte() }
        val foreign = File(root, "foreign").apply { writeBytes(ByteArray(data.size) { 99 }) }
        val displaced = File(root, "displaced")
        for (duringAllowlist in listOf(false, true)) for (kind in 0..3) {
            target.writeBytes(old)
            fun replaceStage() {
                val stage = root.listFiles()!!.single { it.name.endsWith(".partial") }.toPath()
                if (kind == 2) {
                    Files.newByteChannel(stage, java.nio.file.StandardOpenOption.WRITE).use { it.truncate(0) }
                } else {
                    Files.move(stage, displaced.toPath())
                    when (kind) {
                        0 -> Files.write(stage, foreign.readBytes())
                        1 -> Files.createSymbolicLink(stage, foreign.toPath())
                        else -> Files.createDirectory(stage)
                    }
                }
            }
            val allowlist = object : AbstractCollection<String>() {
                override val size = 1
                override fun iterator() = object : Iterator<String> {
                    private var consumed = false
                    override fun hasNext() = !consumed
                    override fun next(): String {
                        consumed = true
                        if (duringAllowlist) replaceStage()
                        return md5(data)
                    }
                }
            }
            val read = reader(data, 4096)
            assertThrows(IOException::class.java) {
                GameBiosInstall.install(target, data.size.toLong(), allowlist) { pos, buffer, count ->
                    if (!duringAllowlist && pos == data.size.toLong()) replaceStage()
                    read(pos, buffer, count)
                }
            }
            assertArrayEquals(old, target.readBytes())
            assertArrayEquals(ByteArray(data.size) { 99 }, foreign.readBytes())
            assertTrue(root.listFiles()!!.none { it.name.endsWith(".partial") })
            displaced.delete()
        }
    }

    @Test fun sourceCloseMustSucceedBeforeVerifiedFirmwareIsPublished() = inDirectory { root, target ->
        val old = byteArrayOf(9, 8, 7)
        val data = ByteArray(8193) { (it % 127).toByte() }
        val digest = md5(data)
        for (mode in 0..3) {
            target.writeBytes(old)
            var closes = 0
            val read = reader(data, 4096)
            val operation = {
                GameBiosInstall.installFromSource(target, listOf(digest),
                    open = { AutoCloseable {
                        closes++
                        assertArrayEquals(old, target.readBytes())
                        val stage = root.listFiles()!!.single { it.name.endsWith(".partial") }
                        when (mode) {
                            1 -> throw IOException("source close failed")
                            2 -> Thread.currentThread().interrupt()
                            3 -> stage.writeBytes(ByteArray(data.size) { 99 })
                        }
                    } },
                    size = { data.size.toLong() },
                    readAt = { _, offset, buffer, count -> read(offset, buffer, count) })
            }
            try {
                when (mode) {
                    0 -> { assertEquals(digest, operation()); assertArrayEquals(data, target.readBytes()) }
                    2 -> assertThrows(java.io.InterruptedIOException::class.java) { val _ = operation() }
                    else -> assertThrows(IOException::class.java) { val _ = operation() }
                }
            } finally { Thread.interrupted() }
            assertEquals(1, closes)
            if (mode != 0) assertArrayEquals(old, target.readBytes())
            assertEquals(1, root.listFiles()!!.size)
        }
    }

    @Test fun sameInodeAndLengthRewriteCannotPassFinalChecksum() = inDirectory { root, target ->
        val old = byteArrayOf(9, 8, 7)
        val data = ByteArray(8193) { (it % 127).toByte() }
        val digest = md5(data)
        for (duringAllowlist in listOf(false, true)) {
            target.writeBytes(old)
            fun rewrite() {
                val stage = root.listFiles()!!.single { it.name.endsWith(".partial") }
                val time = Files.getLastModifiedTime(stage.toPath())
                stage.writeBytes(ByteArray(data.size) { 99 })
                Files.setLastModifiedTime(stage.toPath(), time)
            }
            val allowlist = object : AbstractCollection<String>() {
                override val size = 1
                override fun iterator() = object : Iterator<String> {
                    private var consumed = false
                    override fun hasNext() = !consumed
                    override fun next(): String {
                        consumed = true
                        if (duringAllowlist) rewrite()
                        return digest
                    }
                }
            }
            val read = reader(data, 4096)
            assertThrows(IOException::class.java) {
                GameBiosInstall.install(target, data.size.toLong(), allowlist) { pos, buffer, count ->
                    if (!duringAllowlist && pos == data.size.toLong()) rewrite()
                    read(pos, buffer, count)
                }
            }
            assertArrayEquals(old, target.readBytes())
            assertEquals(1, root.listFiles()!!.size)
        }
    }

    @Test fun linkedDestinationOrDirectoryIsNeverUsedForFirmwarePublication() = inDirectory { root, _ ->
        val outside = File(root, "outside").apply { mkdir() }
        val foreign = File(outside, "firmware.bin").apply { writeText("keep") }
        val directory = File(root, "bios").apply { mkdir() }
        val linkedTarget = File(directory, "firmware.bin")
        Files.createSymbolicLink(linkedTarget.toPath(), foreign.toPath())
        val linkedParent = File(root, "linked")
        Files.createSymbolicLink(linkedParent.toPath(), outside.toPath())
        val data = ByteArray(32) { 7 }
        for (target in listOf(linkedTarget, File(linkedParent, "firmware.bin"))) {
            assertThrows(IOException::class.java) {
                GameBiosInstall.install(target, data.size.toLong(), listOf(md5(data))) { _, _, _ ->
                    throw AssertionError("Unsafe path must fail before reading source")
                }
            }
            assertEquals("keep", foreign.readText())
        }
        assertTrue(Files.isSymbolicLink(linkedTarget.toPath()))
        assertTrue(Files.isSymbolicLink(linkedParent.toPath()))
    }

    @Test fun replacedParentCannotPublishOrDeleteOtherDirectoryContents() = inDirectory { root, _ ->
        val directory = File(root, "bios").apply { mkdir() }
        val moved = File(root, "moved")
        val target = File(directory, "firmware.bin").apply { writeText("old") }
        val data = ByteArray(32) { 7 }
        val read = reader(data, 8)
        var replacement: File? = null
        assertThrows(IOException::class.java) {
            GameBiosInstall.installFromSource(target, listOf(md5(data)),
                open = { AutoCloseable {
                    val stageName = directory.listFiles()!!.single { it.name.endsWith(".partial") }.name
                    Files.move(directory.toPath(), moved.toPath())
                    assertTrue(directory.mkdir())
                    replacement = File(directory, stageName).apply { writeText("foreign") }
                } },
                size = { data.size.toLong() },
                readAt = { _, offset, buffer, count -> read(offset, buffer, count) })
        }
        assertEquals("foreign", replacement!!.readText())
        assertEquals("old", File(moved, "firmware.bin").readText())
        assertFalse(target.exists())
    }

}

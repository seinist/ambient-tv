package com.ambient.tv.romm

import com.ambient.tv.games.GameBiosManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class RommFirmwareInstallTest {
    private val old = byteArrayOf(1, 2, 3)

    @Test fun verifiedReplacementKeepsOldFileUntilPublication() = runBlocking {
        val root = Files.createTempDirectory("romm-firmware").toFile()
        val target = File(root, "firmware.bin")
        try {
            for (size in listOf(1, 7, 65536, 131073)) for (knownSize in listOf(true, false)) for (knownHash in listOf(true, false)) {
                target.writeBytes(old)
                val data = ByteArray(size) { it.toByte() }
                val reference = File(root, "reference").apply { writeBytes(data) }
                val expected = GameBiosManager.md5(reference)
                reference.delete()
                val digest = RommFirmwareInstall.replace(target, if (knownSize) size.toLong() else 0,
                    if (knownHash) expected.uppercase() else null) { stage ->
                    assertNotEquals(target, stage)
                    stage.writeBytes(data)
                    assertArrayEquals(old, target.readBytes())
                }
                assertEquals(expected, digest)
                assertArrayEquals(data, target.readBytes())
                assertEquals(1, root.listFiles()!!.size)
            }
        } finally { root.deleteRecursively() }
        Unit
    }

    @Test fun invalidMetadataAndUnsafeTargetsAreRejectedBeforeDownloading() = runBlocking {
        val root = Files.createTempDirectory("romm-firmware-preflight").toFile()
        try {
            val target = File(root, "firmware.bin").apply { writeBytes(old) }
            val limit = 64L * 1024 * 1024
            suspend fun rejects(file: File, size: Long, hash: String?) {
                var invoked = false
                try {
                    RommFirmwareInstall.replace(file, size, hash) {
                        invoked = true
                        throw IOException("unexpected download")
                    }
                    fail("Invalid firmware request accepted")
                } catch (_: IOException) { }
                assertFalse(invoked)
                assertArrayEquals(old, target.readBytes())
            }
            for (size in listOf(Long.MIN_VALUE, -1L, limit + 1, Long.MAX_VALUE))
                rejects(target, size, null)
            for (hash in listOf("", "a", "a".repeat(31), "a".repeat(33), "z".repeat(32)))
                rejects(target, 0, hash)
            val outside = File(root, "sentinel").apply { writeText("keep") }
            val link = File(root, "link")
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            rejects(link, 0, null)
            assertTrue(Files.isSymbolicLink(link.toPath()))
            assertEquals("keep", outside.readText())
            link.delete()
            Files.createSymbolicLink(link.toPath(), File(root, "missing").toPath())
            rejects(link, 0, null)
            link.delete()
            val directory = File(root, "directory").apply { mkdir() }
            rejects(directory, 0, null)
            Files.createSymbolicLink(link.toPath(), directory.toPath())
            rejects(File(link, "bios.bin"), 0, null)
            assertTrue(directory.list()!!.isEmpty())
            link.delete()
            directory.delete()
            assertEquals(setOf("firmware.bin", "sentinel"), root.list()!!.toSet())
        } finally { root.deleteRecursively() }
        Unit
    }

    @Test fun stagedFilesMustBeRegularAndWithinTheFirmwareBudget() = runBlocking {
        val root = Files.createTempDirectory("romm-firmware-stage").toFile()
        try {
            val target = File(root, "firmware.bin").apply { writeBytes(old) }
            val outside = File(root, "sentinel").apply { writeText("keep") }
            val bad = listOf<suspend (File) -> Unit>(
                { stage -> java.io.RandomAccessFile(stage, "rw").use { it.setLength(64L * 1024 * 1024 + 1) } },
                { stage -> stage.delete(); Files.createSymbolicLink(stage.toPath(), outside.toPath()); Unit },
            )
            for (download in bad) {
                try {
                    RommFirmwareInstall.replace(target, 0, null, download)
                    fail("Invalid staged firmware accepted")
                } catch (_: IOException) { }
                assertArrayEquals(old, target.readBytes())
                assertEquals("keep", outside.readText())
                assertEquals(setOf("firmware.bin", "sentinel"), root.list()!!.toSet())
            }
        } finally { root.deleteRecursively() }
        Unit
    }

    @Test fun failuresAndCancellationDoNotDiscardPreviousFirmware() = runBlocking {
        val root = Files.createTempDirectory("romm-firmware").toFile()
        val target = File(root, "firmware.bin").apply { writeBytes(old) }
        try {
            val expected = GameBiosManager.md5(target)
            val bad = listOf<suspend (File) -> Unit>(
                { it.writeBytes(byteArrayOf(1)) },
                { it.writeBytes(byteArrayOf(9, 8, 7)) },
                { it.delete(); Unit },
                { it.writeBytes(old); throw IOException("download failed") },
                { it.writeBytes(byteArrayOf()) },
            )
            for (download in bad) {
                try {
                    RommFirmwareInstall.replace(target, old.size.toLong(), expected, download)
                    fail("Invalid firmware was accepted")
                } catch (_: IOException) { }
                assertArrayEquals(old, target.readBytes())
                assertEquals(1, root.listFiles()!!.size)
            }
            val started = CompletableDeferred<Unit>()
            val job = launch {
                RommFirmwareInstall.replace(target, old.size.toLong(), expected) {
                    it.writeBytes(old)
                    started.complete(Unit)
                    awaitCancellation()
                }
            }
            started.await()
            job.cancelAndJoin()
            assertArrayEquals(old, target.readBytes())
            assertEquals(1, root.listFiles()!!.size)
            val directory = File(root, "directory").apply { mkdir() }
            val sentinel = File(directory, "sentinel").apply { writeText("keep") }
            try {
                RommFirmwareInstall.replace(directory, old.size.toLong(), expected) { it.writeBytes(old) }
                fail("Directory was replaced")
            } catch (_: IOException) { }
            assertEquals("keep", sentinel.readText())
            assertEquals(2, root.listFiles()!!.size)
        } finally { root.deleteRecursively() }
        Unit
    }
}

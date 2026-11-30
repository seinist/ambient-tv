package com.ambient.tv.romm

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class RommFirmwarePathsTest {
    private fun digest(file: File): String = java.security.MessageDigest.getInstance("MD5")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun record(file: File) = "${file.length()}:${file.lastModified()}:${digest(file)}"

    @Test fun ambiguousTargetsAndUnsafeManifestEntriesCannotAffectOtherFiles() {
        val root = Files.createTempDirectory("firmware-paths").toFile()
        try {
            val directory = File(root, "system").apply { mkdir() }
            val outside = File(root, "sentinel").apply { writeText("keep") }
            val support = File(directory, "support").apply { mkdir() }
            val child = File(support, "data").apply { writeText("keep") }
            Files.createSymbolicLink(File(directory, "linked.bin").toPath(), outside.toPath())
            Files.createSymbolicLink(File(directory, "dangling.bin").toPath(), File(root, "absent").toPath())
            Files.createSymbolicLink(File(directory, "dirlink").toPath(), support.toPath())
            val invalid = listOf("", ".", "..", "../sentinel", "x/y", "x\\y", "/absolute",
                " a", "a ", ".romm-firmware.json", "a:b", "a*b", "a?b", "a\"b", "a<b", "a>b",
                "a|b", "a\u0000b", "a\u007fb", "a".repeat(201), "界".repeat(86), "x\uD800y",
                "support", "linked.bin", "dangling.bin", "dirlink")
            for (name in invalid) {
                assertThrows(IOException::class.java) {
                    RommFirmwarePaths.validateTargets(directory, listOf("valid.bin", name))
                }
                assertFalse(File(directory, "valid.bin").exists())
            }
            repeat(100) {
                val name = "bios$it.bin"
                val upper = name.uppercase(Locale.ROOT)
                assertThrows(IOException::class.java) {
                    RommFirmwarePaths.validateTargets(directory, listOf(name, upper))
                }
                assertThrows(IOException::class.java) {
                    RommFirmwarePaths.validateTargets(directory, listOf(name, name))
                }
                RommFirmwarePaths.validateTargets(directory, listOf(name, "other$it.bin"))
                val stale = File(directory, name).apply { writeText("stale") }
                RommFirmwarePaths.removeStale(directory, mapOf(name to record(stale)), emptyList(), listOf(upper), ::digest)
                assertTrue(stale.isFile)
                RommFirmwarePaths.removeStale(directory, mapOf(name to record(stale)), listOf(upper), emptyList(), ::digest)
                assertTrue(stale.isFile)
                RommFirmwarePaths.removeStale(directory, mapOf(name to record(stale)), emptyList(), emptyList(), ::digest)
                assertFalse(stale.exists())
            }
            RommFirmwarePaths.removeStale(directory, invalid.associateWith { "invalid" }, emptyList(), emptyList(), ::digest)
            assertEquals("keep", outside.readText())
            assertEquals("keep", child.readText())
            for (name in listOf("linked.bin", "dangling.bin", "dirlink"))
                assertTrue(Files.isSymbolicLink(File(directory, name).toPath()))
            RommFirmwarePaths.validateTargets(directory, listOf("界".repeat(85), "firmware (v2).bin"))
            assertFalse(RommFirmwarePaths.isRegular(File(directory, "linked.bin")))
            assertThrows(IOException::class.java) {
                RommFirmwarePaths.validateTargets(File(directory, "dirlink"), listOf("data"))
            }
            assertThrows(IOException::class.java) {
                RommFirmwarePaths.removeStale(File(directory, "dirlink"), mapOf("data" to record(child)), emptyList(), emptyList(), ::digest)
            }
            assertEquals("keep", child.readText())
        } finally { root.deleteRecursively() }
    }
    @Test fun cleanupChecksCancellationImmediatelyBeforeUnlinkAndForEmptyPlans() {
        val root = Files.createTempDirectory("firmware-cleanup-cancel").toFile()
        try {
            for (count in 0..8) {
                for (cancelAt in 1..(2 * count + 2)) {
                    val files = List(count) { File(root, "bios$it.bin").apply { writeText("content $it") } }
                    val previous = files.associate { it.name to record(it) }
                    var calls = 0
                    assertThrows(java.util.concurrent.CancellationException::class.java) {
                        RommFirmwarePaths.removeStale(root, previous, emptyList(), emptyList(), ::digest) {
                            if (++calls == cancelAt) throw java.util.concurrent.CancellationException()
                        }
                    }
                    val deleted = ((cancelAt - 2) / 2).coerceIn(0, count)
                    assertEquals(cancelAt, calls)
                    for ((index, file) in files.withIndex()) assertEquals(index >= deleted, file.exists())
                    files.forEach { it.delete() }
                }
            }
            val file = File(root, "bios.bin").apply { writeText("old") }
            val previous = mapOf(file.name to record(file))
            var cancelled = false
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                RommFirmwarePaths.removeStale(root, previous, emptyList(), emptyList(), {
                    digest(it).also { cancelled = true }
                }) {
                    if (cancelled) throw java.util.concurrent.CancellationException()
                }
            }
            assertTrue(file.isFile)
            RommFirmwarePaths.removeStale(root, previous, emptyList(), emptyList(), ::digest)
            assertFalse(file.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun sameSizeAndTimestampDoesNotAuthorizeReuseOrDeletion() {
        val directory = Files.createTempDirectory("firmware-record").toFile()
        val file = File(directory, "shared.bin")
        try {
            repeat(100) {
                file.writeText("old%04d".format(it))
                val oldHash = digest(file)
                val oldRecord = record(file)
                val oldTime = file.lastModified()
                assertEquals(oldHash, RommFirmwareRecord.matchingDigest(file, oldRecord, file.length(), null, ::digest))
                assertEquals(oldHash, RommFirmwareRecord.matchingDigest(file, null, file.length(), oldHash.uppercase(), ::digest))
                assertNull(RommFirmwareRecord.matchingDigest(file, oldRecord, file.length() + 1, oldHash, ::digest))
                assertNull(RommFirmwareRecord.matchingDigest(file, "invalid", 0, null) { error("Invalid record read") })
                file.writeText("new%04d".format(it))
                assertTrue(file.setLastModified(oldTime))
                val newHash = digest(file)
                assertEquals(7L, file.length())
                assertEquals(oldTime, file.lastModified())
                assertNull(RommFirmwareRecord.matchingDigest(file, oldRecord, 0, null, ::digest))
                assertNull(RommFirmwareRecord.matchingDigest(file, oldRecord, 0, oldHash, ::digest))
                assertEquals(newHash, RommFirmwareRecord.matchingDigest(file, oldRecord, 0, newHash, ::digest))
                RommFirmwarePaths.removeStale(directory, mapOf(file.name to oldRecord), emptyList(), emptyList(), ::digest)
                assertEquals("new%04d".format(it), file.readText())
                RommFirmwarePaths.removeStale(directory, mapOf(file.name to record(file)), emptyList(), emptyList(), ::digest)
                assertFalse(file.exists())
            }
            java.io.RandomAccessFile(file, "rw").use { it.setLength(64L * 1024 * 1024 + 1) }
            assertNull(RommFirmwareRecord.matchingDigest(file, null, 0, "a".repeat(32)) { error("Oversized read") })
            file.delete()
            assertNull(RommFirmwareRecord.matchingDigest(file, null, 0, "a".repeat(32)) { error("Missing read") })
            file.writeText("old")
            val initial = digest(file)
            assertNull(RommFirmwareRecord.matchingDigest(file, null, 0, initial) {
                it.writeText("changed size")
                initial
            })
        } finally { directory.deleteRecursively() }
    }

}

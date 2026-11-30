package com.ambient.tv.romm

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class RommFirmwarePathsTest {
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
                RommFirmwarePaths.removeStale(directory, listOf(name), emptyList(), listOf(upper))
                assertTrue(stale.isFile)
                RommFirmwarePaths.removeStale(directory, listOf(name), listOf(upper), emptyList())
                assertTrue(stale.isFile)
                RommFirmwarePaths.removeStale(directory, listOf(name), emptyList(), emptyList())
                assertFalse(stale.exists())
            }
            RommFirmwarePaths.removeStale(directory, invalid, emptyList(), emptyList())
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
                RommFirmwarePaths.removeStale(File(directory, "dirlink"), listOf("data"), emptyList(), emptyList())
            }
            assertEquals("keep", child.readText())
        } finally { root.deleteRecursively() }
    }
}

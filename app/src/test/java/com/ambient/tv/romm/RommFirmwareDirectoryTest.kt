package com.ambient.tv.romm

import com.ambient.tv.games.GameFirmwareDigest
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.junit.Assert.*
import org.junit.Test

class RommFirmwareDirectoryTest {
    private fun record(file: File) = "${file.length()}:${file.lastModified()}:${GameFirmwareDigest.md5(file)}"

    @Test fun replacementDirectoryCannotReceiveManifestOrLoseForeignStage() {
        val root = Files.createTempDirectory("firmware-directory").toFile()
        try {
            val dir = File(root, "system").apply { mkdir() }
            val moved = File(root, "moved")
            val manifest = File(dir, ".romm-firmware.json").apply { writeText("old") }
            val guard = RommFirmwareDirectory(dir)
            val before = guard.snapshot(manifest)
            lateinit var foreignStage: File
            assertThrows(IOException::class.java) {
                guard.writeManifest(manifest, before, "new".toByteArray(), {}) {
                    val stageName = dir.list()!!.single { it.endsWith(".partial") }
                    Files.move(dir.toPath(), moved.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    dir.mkdir()
                    manifest.writeText("foreign")
                    foreignStage = File(dir, stageName).apply { writeText("foreign stage") }
                }
            }
            assertEquals("foreign", manifest.readText())
            assertEquals("foreign stage", foreignStage.readText())
            assertEquals("old", File(moved, manifest.name).readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun manifestRejectsChangedTargetOrStageAndSupportsAtomicReplacement() {
        val dir = Files.createTempDirectory("firmware-manifest").toFile()
        try {
            val manifest = File(dir, ".romm-firmware.json")
            val guard = RommFirmwareDirectory(dir)
            guard.writeManifest(manifest, null, "old".toByteArray(), {})
            assertEquals("old", manifest.readText())
            assertThrows(IOException::class.java) {
                guard.writeManifest(manifest, guard.snapshot(manifest), "new".toByteArray(), {}) {
                    manifest.writeText("external update")
                }
            }
            assertEquals("external update", manifest.readText())
            assertThrows(IOException::class.java) {
                guard.writeManifest(manifest, guard.snapshot(manifest), "new".toByteArray(), {}) {
                    dir.listFiles()!!.single { it.name.endsWith(".partial") }.writeText("bad")
                }
            }
            assertEquals("external update", manifest.readText())
            assertEquals(setOf(manifest.name), dir.list()!!.toSet())
            val before = guard.snapshot(manifest)
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                guard.writeManifest(manifest, before, "new".toByteArray(), {}) {
                    throw java.util.concurrent.CancellationException()
                }
            }
            assertEquals("external update", manifest.readText())
            guard.writeManifest(manifest, before, "new".toByteArray(), {})
            assertEquals("new", manifest.readText())
            assertEquals(setOf(manifest.name), dir.list()!!.toSet())
        } finally { dir.deleteRecursively() }
    }

    @Test fun downloadCannotOverwriteNewTargetOrPublishIntoReplacementDirectory() = runBlocking {
        val root = Files.createTempDirectory("firmware-download-identity").toFile()
        try {
            val dir = File(root, "system").apply { mkdir() }
            val target = File(dir, "bios.bin").apply { writeText("old") }
            try {
                RommFirmwareInstall.replace(target, 3, null) { stage ->
                    stage.writeText("new")
                    target.writeText("external update")
                }
                fail("Changed target was overwritten")
            } catch (_: IOException) { }
            assertEquals("external update", target.readText())
            val moved = File(root, "moved")
            lateinit var foreignStage: File
            try {
                RommFirmwareInstall.replace(target, 3, null) { stage ->
                    stage.writeText("new")
                    Files.move(dir.toPath(), moved.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    dir.mkdir()
                    target.writeText("foreign")
                    foreignStage = File(dir, stage.name).apply { writeText("foreign stage") }
                }
                fail("Replacement directory received firmware")
            } catch (_: IOException) { }
            assertEquals("foreign", target.readText())
            assertEquals("foreign stage", foreignStage.readText())
            assertEquals("external update", File(moved, target.name).readText())
        } finally { root.deleteRecursively() }
        Unit
    }

    @Test fun cleanupCannotUnlinkAFileReplacedAfterHashOrInAnotherDirectory() {
        val root = Files.createTempDirectory("firmware-cleanup-identity").toFile()
        try {
            val dir = File(root, "system").apply { mkdir() }
            val target = File(dir, "bios.bin").apply { writeText("old") }
            var hashed = false
            assertThrows(IOException::class.java) {
                RommFirmwarePaths.removeStale(dir, mapOf(target.name to record(target)), emptyList(), emptyList(),
                    { file -> GameFirmwareDigest.md5(file).also { hashed = true } }) {
                    if (hashed) {
                        hashed = false
                        val replacement = File(dir, "replacement").apply { writeText("new") }
                        Files.move(replacement.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
            assertEquals("new", target.readText())
            val previous = mapOf(target.name to record(target))
            val moved = File(root, "moved")
            assertThrows(IOException::class.java) {
                RommFirmwarePaths.removeStale(dir, previous, emptyList(), emptyList(), { file ->
                    GameFirmwareDigest.md5(file).also {
                        Files.move(dir.toPath(), moved.toPath(), StandardCopyOption.ATOMIC_MOVE)
                        dir.mkdir()
                        target.writeText("foreign")
                    }
                })
            }
            assertEquals("foreign", target.readText())
            assertEquals("new", File(moved, target.name).readText())
        } finally { root.deleteRecursively() }
    }


    @Test fun inPlaceStageMutationWithRestoredTimestampCannotPublish() = runBlocking {
        val root = Files.createTempDirectory("firmware-stage-digest").toFile()
        try {
            val target = File(root, "bios.bin").apply { writeText("old") }
            lateinit var staged: File
            try {
                RommFirmwareInstall.replace(target, 3, null, beforePublish = {
                    val time = Files.getLastModifiedTime(staged.toPath())
                    staged.writeText("bad")
                    Files.setLastModifiedTime(staged.toPath(), time)
                }) { stage ->
                    staged = stage
                    stage.writeText("new")
                }
                fail("Changed stage was published")
            } catch (_: IOException) { }
            assertEquals("old", target.readText())
            assertEquals(setOf(target.name), root.list()!!.toSet())
        } finally { root.deleteRecursively() }
        Unit
    }

    @Test fun sharedOwnershipIndexHandlesLargeInventoryWithoutAmbiguousPlans() {
        val hash = "a".repeat(32)
        val owners = List(200) { n -> (0 until 200).associate { i -> "bios-$n-$i" to "3:0:$hash" } +
            ("shared.bin" to "3:0:$hash") }
        assertEquals(mapOf("shared.bin" to hash),
            RommFirmwareOwnership.constraints(listOf("shared.bin" to null), owners))
        assertThrows(IOException::class.java) {
            RommFirmwareOwnership.constraints(listOf("shared.bin" to null, "SHARED.bin" to null), owners)
        }
        assertThrows(IOException::class.java) {
            RommFirmwareOwnership.constraints(listOf("shared.bin" to null),
                owners + listOf(mapOf("shared.bin" to "3:0:${"b".repeat(32)}")))
        }
    }
}

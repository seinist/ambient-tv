package com.ambient.tv.games

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GameRomStageDestinationTest {
    private val payload = byteArrayOf(1, 2, 3)
    private val previous = byteArrayOf(9, 8, 7)

    private suspend fun publish(target: File, archive: Boolean, beforeCommit: () -> Unit) {
        if (archive) {
            withGameRomStage(verifySource = beforeCommit) {
                it.prepare(ByteArrayInputStream(payload), { target }, 3, 3, null) {}
            }
        } else {
            var checks = 0
            publishGameCopy(target, { if (++checks == 2) beforeCommit() }) {
                it.write(payload)
                payload.size.toLong()
            }
        }
    }

    @Test fun bothPublishersRejectParentReplacementWithoutDeletingForeignStage() = runBlocking {
        for (archive in listOf(false, true)) for (link in listOf(false, true)) {
            val root = Files.createTempDirectory("rom-parent-swap").toFile()
            try {
                val parent = File(root, "parent").apply { mkdir() }
                val target = File(parent, "game.bin").apply { writeBytes(previous) }
                val detached = File(root, "detached")
                val replacement = File(root, "replacement").apply { mkdir() }
                val foreign = File(replacement, target.name).apply { writeBytes(previous) }
                val key = Files.readAttributes(parent.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()
                if (!link && key == null) continue
                var foreignStage: File? = null
                val result = runCatching {
                    publish(target, archive) {
                        val stageName = parent.listFiles()!!.single { it.name.endsWith(".partial") }.name
                        Files.move(parent.toPath(), detached.toPath())
                        foreignStage = File(replacement, stageName).apply { writeBytes(payload) }
                        if (link) Files.createSymbolicLink(parent.toPath(), replacement.toPath())
                        else Files.move(replacement.toPath(), parent.toPath())
                    }
                }
                assertTrue(result.exceptionOrNull() is IOException)
                assertArrayEquals(previous, File(detached, target.name).readBytes())
                assertArrayEquals(previous, if (link) foreign.readBytes() else target.readBytes())
                assertArrayEquals(payload, if (link) foreignStage!!.readBytes() else File(parent, foreignStage!!.name).readBytes())
                if (link) Files.delete(parent.toPath())
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun bothPublishersRejectNewDestinationSymlinkAndChangedSealedStage() = runBlocking {
        for (archive in listOf(false, true)) for (link in listOf(false, true)) {
            val root = Files.createTempDirectory("rom-stage-seal").toFile()
            try {
                val target = File(root, "game.bin").apply { writeBytes(previous) }
                val outside = File(root, "other.bin").apply { writeBytes(previous) }
                val result = runCatching {
                    publish(target, archive) {
                        if (link) {
                            Files.delete(target.toPath())
                            Files.createSymbolicLink(target.toPath(), outside.toPath())
                        } else {
                            val stage = root.listFiles()!!.single { it.name.endsWith(".partial") }
                            val modified = Files.getLastModifiedTime(stage.toPath())
                            stage.writeBytes(previous)
                            Files.setLastModifiedTime(stage.toPath(), FileTime.fromMillis(modified.toMillis() + 10000))
                        }
                    }
                }
                assertTrue(result.exceptionOrNull() is IOException)
                assertArrayEquals(previous, target.readBytes())
                assertArrayEquals(previous, outside.readBytes())
                assertFalse(root.listFiles()!!.any { it.name.endsWith(".partial") })
                if (link) Files.delete(target.toPath())
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun normalReplacementAndAppRootAliasRemainSupported() = runBlocking {
        for (archive in listOf(false, true)) {
            val root = Files.createTempDirectory("rom-stage-valid").toFile()
            try {
                val actual = File(root, "actual").apply { mkdir() }
                val parent = File(actual, "cache").apply { mkdir() }
                val alias = File(root, "alias")
                Files.createSymbolicLink(alias.toPath(), actual.toPath())
                val target = File(alias, "cache/game.bin")
                for (existing in listOf(false, true)) {
                    if (existing) target.writeBytes(previous)
                    publish(target, archive) {}
                    assertArrayEquals(payload, File(parent, target.name).readBytes())
                    assertFalse(parent.listFiles()!!.any { it.name.endsWith(".partial") })
                }
                Files.delete(alias.toPath())
            } finally { root.deleteRecursively() }
        }
    }
    @Test fun replacementStageSurvivesFailedOpenOrPublishAndCleanup() {
        for (beforeOpen in listOf(false, true)) for (link in listOf(false, true)) {
            val root = Files.createTempDirectory("rom-stage-foreign").toFile()
            try {
                val target = File(root, "game.bin").apply { writeBytes(previous) }
                val foreign = File(root, "foreign").apply { writeBytes(byteArrayOf(5, 6, 7)) }
                val detached = File(root, "detached")
                lateinit var partial: File
                GameRomStageDestination(target, ".test-").use { stage ->
                    if (!beforeOpen) {
                        stage.openOutput().use { it.write(payload) }
                        stage.seal(payload.size.toLong())
                    }
                    partial = root.listFiles()!!.single { it.name.endsWith(".partial") }
                    Files.move(partial.toPath(), detached.toPath())
                    if (link) Files.createSymbolicLink(partial.toPath(), foreign.toPath())
                    else Files.move(foreign.toPath(), partial.toPath())
                    assertThrows(IOException::class.java) {
                        if (beforeOpen) stage.openOutput() else stage.publish()
                    }
                }
                assertArrayEquals(previous, target.readBytes())
                assertArrayEquals(byteArrayOf(5, 6, 7), partial.readBytes())
                assertTrue(Files.isSymbolicLink(partial.toPath()) == link)
                assertTrue(detached.exists())
            } finally { root.deleteRecursively() }
        }
    }
}

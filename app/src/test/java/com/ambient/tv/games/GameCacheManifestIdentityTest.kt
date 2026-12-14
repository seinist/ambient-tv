package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import org.junit.Assert.*
import org.junit.Test

class GameCacheManifestIdentityTest {
    private fun rewrite(file: File, text: String) {
        val old = Files.getLastModifiedTime(file.toPath())
        file.writeText(text)
        Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(old.toMillis() + 10000))
    }

    @Test fun stampCallbackCannotAuthorizeReplacedMarkerOrRoot() {
        for (mode in 0..5) {
            val base = Files.createTempDirectory("manifest-read-identity").toFile()
            try {
                val root = File(base, "content").apply { mkdir() }
                val payload = File(root, "game.bin").apply { writeText("rom") }
                val marker = File(base, ".complete")
                writeGameCacheManifest(marker, root, "stamp", listOf(payload), 1)
                val original = marker.readText()
                val key = Files.readAttributes(marker.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()
                if (mode == 5 && key == null) continue
                val result = readGameCacheManifestRecord(marker, root, 1) {
                    assertEquals("stamp", it)
                    when (mode) {
                        1 -> rewrite(marker, original.replace("stamp", "other"))
                        2 -> {
                            val alternate = File(base, "alternate").apply { writeText(original) }
                            Files.delete(marker.toPath())
                            Files.createSymbolicLink(marker.toPath(), alternate.toPath())
                        }
                        3 -> {
                            val detached = File(base, "detached")
                            Files.move(root.toPath(), detached.toPath())
                            Files.createSymbolicLink(root.toPath(), detached.toPath())
                        }
                        4 -> Thread.currentThread().interrupt()
                        5 -> {
                            val alternate = File(base, "alternate").apply { writeText(original) }
                            Files.setLastModifiedTime(alternate.toPath(), Files.getLastModifiedTime(marker.toPath()))
                            Files.move(marker.toPath(), File(base, "old-marker").toPath())
                            Files.move(alternate.toPath(), marker.toPath())
                        }
                    }
                    if (mode == 4) false else true
                }
                assertTrue(mode != 4)
                assertEquals(if (mode == 0) listOf(payload) else null, result?.files)
            } catch (error: InterruptedIOException) {
                assertEquals(4, mode)
                assertTrue(Thread.currentThread().isInterrupted)
            } finally {
                Thread.interrupted()
                for (file in base.listFiles().orEmpty()) {
                    if (Files.isSymbolicLink(file.toPath())) Files.delete(file.toPath())
                }
                base.deleteRecursively()
            }
        }
    }

    @Test fun laterEntryCannotInvalidateEarlierEntryOrMarkerDuringWrite() {
        for (mode in 0..3) {
            val base = Files.createTempDirectory("manifest-write-identity").toFile()
            try {
                val root = File(base, "content").apply { mkdir() }
                val first = File(root, "first.bin").apply { writeText("abc") }
                val second = File(root, "second.bin").apply { writeText("xyz") }
                val marker = File(base, ".complete").apply { writeText("previous") }
                val files = object : AbstractList<File>() {
                    override val size = 2
                    override fun get(index: Int): File = when (index) {
                        0 -> first
                        1 -> {
                            when (mode) {
                                1 -> rewrite(first, "def")
                                2 -> rewrite(marker, "newer!!!")
                                3 -> Thread.currentThread().interrupt()
                            }
                            second
                        }
                        else -> throw IndexOutOfBoundsException()
                    }
                }
                try {
                    when (mode) {
                        0 -> {
                            writeGameCacheManifest(marker, root, "stamp", files, 2)
                            assertEquals(listOf(first, second), readGameCacheManifest(marker, root, "stamp", 2))
                        }
                        3 -> assertThrows(InterruptedIOException::class.java) {
                            writeGameCacheManifest(marker, root, "stamp", files, 2)
                        }
                        else -> assertThrows(IOException::class.java) {
                            writeGameCacheManifest(marker, root, "stamp", files, 2)
                        }
                    }
                } finally { Thread.interrupted() }
                if (mode != 0) assertEquals(if (mode == 2) "newer!!!" else "previous", marker.readText())
                assertFalse(base.listFiles()!!.any { it.name.startsWith(".game-manifest-") })
            } finally { base.deleteRecursively() }
        }
    }

    @Test fun stageAndDirectoryChangesCannotPublishOrDeleteForeignStage() {
        for (mode in 0..4) {
            val base = Files.createTempDirectory("manifest-stage-identity").toFile()
            try {
                val parent = File(base, "parent").apply { mkdir() }
                val marker = File(parent, ".complete").apply { writeText("previous") }
                val detached = File(base, "detached")
                val replacement = File(base, "replacement").apply { mkdir() }
                val key = Files.readAttributes(parent.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()
                if (mode == 2 && key == null) continue
                var foreignStage: File? = null
                val publication = GameCacheManifestMarker(marker, writable = true)
                val action = {
                    publication.publish("new".toByteArray()) {
                        val stage = parent.listFiles()!!.single { it.name.startsWith(".game-manifest-") }
                        when (mode) {
                            1 -> rewrite(stage, "bad")
                            2 -> {
                                File(replacement, marker.name).writeText("foreign")
                                foreignStage = File(parent, stage.name)
                                File(replacement, stage.name).writeText("foreign stage")
                                Files.move(parent.toPath(), detached.toPath())
                                Files.move(replacement.toPath(), parent.toPath())
                            }
                            3 -> Thread.currentThread().interrupt()
                            4 -> {
                                val stageKey = Files.readAttributes(stage.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()
                                if (stageKey == null) {
                                    rewrite(stage, "bad")
                                } else {
                                    val time = Files.getLastModifiedTime(stage.toPath())
                                    Files.move(stage.toPath(), File(parent, "old-stage").toPath())
                                    stage.writeText("bad")
                                    Files.setLastModifiedTime(stage.toPath(), time)
                                    foreignStage = stage
                                }
                            }
                        }
                    }
                }
                try {
                    when (mode) {
                        0 -> action()
                        3 -> assertThrows(InterruptedIOException::class.java) { action() }
                        else -> assertThrows(IOException::class.java) { action() }
                    }
                } finally { Thread.interrupted() }
                assertEquals(when (mode) { 0 -> "new"; 2 -> "foreign"; else -> "previous" }, marker.readText())
                if (mode == 2) {
                    assertEquals("previous", File(detached, marker.name).readText())
                    assertEquals("foreign stage", foreignStage!!.readText())
                } else if (foreignStage != null) {
                    assertEquals("bad", foreignStage.readText())
                } else assertFalse(parent.listFiles()!!.any { it.name.startsWith(".game-manifest-") })
            } finally { base.deleteRecursively() }
        }
    }

    @Test fun legacyAndCurrentMarkersAndStorageAliasesRemainCompatible() {
        val base = Files.createTempDirectory("manifest-legacy-identity").toFile()
        try {
            val actual = File(base, "actual").apply { mkdir() }
            val alias = File(base, "alias")
            Files.createSymbolicLink(alias.toPath(), actual.toPath())
            val parent = File(alias, "cache").apply { mkdir() }
            val root = File(parent, "content").apply { mkdir() }
            val main = File(root, "game.bin").apply { writeText("abc") }
            val marker = File(parent, ".complete")
            val engine = EngineCacheSnapshot(listOf(EngineCacheAsset("game.bin", 3L, 123L)))
            marker.writeText(engine.legacyStamp)
            assertTrue(engine.matches(marker, root))
            assertTrue(marker.readText().startsWith(engine.stamp + "\n"))
            assertTrue(engine.matches(marker, root))
            marker.writeText("source")
            assertTrue(copiedGameCacheMatches(marker, main, "source", 3))
            assertTrue(copiedGameCacheMatches(marker, main, "source", 3))
            marker.writeText("single\ncontent/game.bin\n3")
            assertEquals(main, readSingleStageCacheRecord(marker, root, "single"))
            writeGameCacheManifest(marker, root, "single", listOf(main), 1)
            assertEquals(main, readSingleStageCacheRecord(marker, root, "single"))
            val outside = File(base, "outside").apply { writeText("untouched") }
            Files.delete(marker.toPath())
            Files.createSymbolicLink(marker.toPath(), outside.toPath())
            assertNull(readGameCacheManifest(marker, root, "single", 1))
            writeGameCacheManifest(marker, root, "single", listOf(main), 1)
            assertFalse(Files.isSymbolicLink(marker.toPath()))
            assertEquals("untouched", outside.readText())
            assertEquals(listOf(main), readGameCacheManifest(marker, root, "single", 1))
            Files.delete(alias.toPath())
        } finally { base.deleteRecursively() }
    }

    @Test fun boundedMultiFileManifestRoundTripsAndRejectsLateSizeChanges() {
        val base = Files.createTempDirectory("manifest-many-identity").toFile()
        try {
            val root = File(base, "content").apply { mkdir() }
            val marker = File(base, ".complete")
            val files = List(512) { n -> File(root, "dir${n / 16}/game$n.bin").apply {
                parentFile!!.mkdirs()
                writeBytes(ByteArray(n % 13))
            } }
            for (count in listOf(1, 15, 16, 17, 128, 512)) {
                val selected = files.take(count)
                writeGameCacheManifest(marker, root, "stamp", selected, count)
                assertEquals(selected, readGameCacheManifest(marker, root, "stamp", count))
                assertNull(readGameCacheManifest(marker, root, "stamp", count - 1))
                val last = selected.last()
                val bytes = last.readBytes()
                last.appendBytes(byteArrayOf(1))
                assertNull(readGameCacheManifest(marker, root, "stamp", count))
                last.writeBytes(bytes)
                assertEquals(selected, readGameCacheManifest(marker, root, "stamp", count))
            }
        } finally { base.deleteRecursively() }
    }
}

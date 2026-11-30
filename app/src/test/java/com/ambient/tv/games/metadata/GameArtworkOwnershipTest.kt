package com.ambient.tv.games.metadata

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameArtworkOwnershipTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun permitsAppAliasButNotLinksAtOwnedBoundaries() {
        val app = temporary.newFolder("app")
        val root = File(app, "artwork").also(::ensureArtworkDirectory)
        val actual = File(root, "actual").also(::ensureArtworkDirectory)
        val cover = File(actual, "cover.png").apply { writeText("picture") }
        val appAlias = File(temporary.root, "app-alias")
        val directoryLink = File(root, "directory-link")
        val rootLink = File(app, "root-link")
        val fileLink = File(actual, "file-link.png")
        val dangling = File(root, "dangling")
        try {
            Files.createSymbolicLink(appAlias.toPath(), app.toPath())
            val rootAlias = File(appAlias, "artwork")
            assertTrue(artworkOwnedDirectory(rootAlias, actual))
            assertTrue(artworkOwnedDirectory(root, File(rootAlias, "actual")))
            assertTrue(artworkOwnedFile(actual, File(rootAlias, "actual/cover.png")))
            assertTrue(artworkOwnedFile(File(rootAlias, "actual"), cover))

            Files.createSymbolicLink(directoryLink.toPath(), actual.toPath())
            Files.createSymbolicLink(rootLink.toPath(), root.toPath())
            Files.createSymbolicLink(fileLink.toPath(), cover.toPath())
            Files.createSymbolicLink(dangling.toPath(), File(root, "missing").toPath())
            assertFalse(artworkOwnedDirectory(root, directoryLink))
            assertFalse(artworkOwnedFile(directoryLink, File(directoryLink, "cover.png")))
            assertFalse(artworkOwnedFile(actual, File(directoryLink, "cover.png")))
            assertFalse(artworkOwnedDirectory(rootLink, File(rootLink, "actual")))
            assertFalse(artworkOwnedDirectory(root, File(rootLink, "actual")))
            assertFalse(artworkOwnedFile(actual, fileLink))
            for (file in listOf(directoryLink, rootLink, dangling, cover)) {
                assertThrows(IOException::class.java) { ensureArtworkDirectory(file) }
            }
            assertEquals("picture", cover.readText())
        } finally {
            for (link in listOf(fileLink, directoryLink, rootLink, dangling, appAlias)) {
                Files.deleteIfExists(link.toPath())
            }
        }
    }

    @Test fun observesStageSizeTimestampAndIdentityChanges() {
        val staging = temporary.newFolder("stage")
        val file = File(staging, "cover.part").apply { writeText("picture") }
        val stamp = artworkStageStamp(staging, file)
        assertEquals(stamp, artworkStageStamp(staging, file))
        val replacement = File(staging, "replacement").apply { writeText("another") }
        Files.setLastModifiedTime(replacement.toPath(), stamp.modified)
        Files.move(replacement.toPath(), file.toPath(), REPLACE_EXISTING)
        val replaced = artworkStageStamp(staging, file)
        if (stamp.key != null && replaced.key != null) assertNotEquals(stamp, replaced)
        file.appendText("!")
        assertNotEquals(replaced, artworkStageStamp(staging, file))
        val link = File(staging, "link.part")
        Files.createSymbolicLink(link.toPath(), file.toPath())
        try {
            assertThrows(IOException::class.java) { artworkStageStamp(staging, link) }
        } finally { Files.deleteIfExists(link.toPath()) }
    }

    @Test fun stageDigestDetectsSameSizeMutationWithRestoredTimestamp() {
        val staging = temporary.newFolder("digest")
        val bytes = ByteArray(65537) { (it * 31).toByte() }
        val file = File(staging, "cover.part").apply { writeBytes(bytes) }
        val stamp = artworkStageStamp(staging, file)
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        assertArrayEquals(expected, artworkStageDigest(staging, file, stamp, bytes.size.toLong()))
        assertThrows(IOException::class.java) {
            artworkStageDigest(staging, file, stamp, bytes.size.toLong() - 1)
        }
        java.io.RandomAccessFile(file, "rw").use { it.seek(32768); it.write(77) }
        Files.setLastModifiedTime(file.toPath(), stamp.modified)
        assertEquals(stamp, artworkStageStamp(staging, file))
        assertFalse(expected.contentEquals(artworkStageDigest(staging, file, stamp, bytes.size.toLong())))
        file.appendBytes(byteArrayOf(1))
        assertThrows(IOException::class.java) {
            artworkStageDigest(staging, file, stamp, bytes.size.toLong() + 1)
        }
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedException::class.java) {
                artworkStageDigest(staging, file, stamp, bytes.size.toLong() + 1)
            }
        } finally { Thread.interrupted() }
    }
}

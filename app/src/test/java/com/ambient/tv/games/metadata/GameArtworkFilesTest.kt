package com.ambient.tv.games.metadata

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.file.Files
import java.util.Base64
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GameArtworkFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun storageContext(root: File): Context = object : ContextWrapper(
        ApplicationProvider.getApplicationContext<Context>(),
    ) {
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
    }

    private fun image(files: GameArtworkFiles, id: String): File {
        // The same native-decoder-verified 4x3 RGB PNG used by the catalog integration tests.
        val bytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAADCAIAAAA7ljmRAAAAFElEQVR4nGPUSljAAANMDEgAhQMAKzgBMKX6+B0AAAAASUVORK5CYII=")
        val staged = files.stage(bytes.inputStream())
        return File(files.commit(id, GameArtworkKind.COVER, staged))
    }

    @Test fun identicalArtworkRetainsIndependentOwnership() {
        val context = storageContext(temporary.newFolder("shared-art"))
        val files = GameArtworkFiles(context)
        val first = image(files, "first")
        val second = image(files, "second")
        assertNotEquals(first.absolutePath, second.absolutePath)
        assertArrayEquals(first.readBytes(), second.readBytes())
        files.reconcile(setOf(second.absolutePath))
        assertFalse(first.exists())
        assertTrue(second.isFile)
        assertEquals(4 to 3, files.dimensions(second.absolutePath))
    }

    @Test fun committedCoverSurvivesReconciliationByANewStorageInstance() {
        val context = storageContext(temporary.newFolder("app"))
        val cover = image(GameArtworkFiles(context), "game")
        val originalBytes = cover.readBytes()
        assertEquals(File(context.filesDir, "game_artwork").canonicalFile, requireNotNull(cover.parentFile?.parentFile).canonicalFile)

        val reopened = GameArtworkFiles(context)
        reopened.reconcile(setOf(cover.absolutePath))

        assertTrue("A committed cover remains available after reopening storage", cover.isFile)
        assertArrayEquals(originalBytes, cover.readBytes())
        assertEquals(4 to 3, reopened.dimensions(cover.absolutePath))
    }

    @Test fun equivalentAppDirectoryAliasesRetainTheStoredCoverInBothDirections() {
        for (storedViaAlias in listOf(true, false)) {
            val root = temporary.newFolder("app-$storedViaAlias")
            val alias = File(temporary.root, "app-alias-$storedViaAlias")
            Files.createSymbolicLink(alias.toPath(), root.toPath())
            val storedContext = storageContext(if (storedViaAlias) alias else root)
            val reopenedContext = storageContext(if (storedViaAlias) root else alias)
            val cover = image(GameArtworkFiles(storedContext), "game")
            val reopenedPath = File(File(reopenedContext.filesDir, "game_artwork"),
                "${cover.parentFile!!.name}/${cover.name}")
            assertNotEquals(cover.absolutePath, reopenedPath.absolutePath)
            assertEquals(cover.canonicalFile, reopenedPath.canonicalFile)

            val reopened = GameArtworkFiles(reopenedContext)
            reopened.reconcile(setOf(cover.absolutePath))

            assertTrue("A canonical alias must not make a referenced cover orphaned", cover.isFile)
            assertTrue(reopenedPath.isFile)
            assertEquals(4 to 3, reopened.dimensions(cover.absolutePath))
            Files.delete(alias.toPath())
        }
    }

    @Test fun reconciliationDeletesOnlyUnreferencedOwnedImages() {
        val context = storageContext(temporary.newFolder("app"))
        val files = GameArtworkFiles(context)
        val retained = image(files, "game")
        val replaced = image(files, "game")
        val orphan = image(files, "orphan")
        val original = temporary.newFile("original-cover.png").apply { writeBytes(retained.readBytes()) }

        GameArtworkFiles(context).reconcile(setOf(retained.absolutePath))

        assertTrue(retained.isFile)
        assertFalse(replaced.exists())
        assertFalse(orphan.exists())
        assertFalse("An empty orphan directory is removed", orphan.parentFile!!.exists())
        assertTrue("The original outside app-owned storage is never touched", original.isFile)
    }

    @Test fun invalidArtworkStreamsFailWithoutLeavingStageFiles() {
        val context = storageContext(temporary.newFolder("invalid-streams"))
        val files = GameArtworkFiles(context)
        val stage = File(context.cacheDir, "game_artwork_staging")
        for (invalid in listOf(0, -2, 32769)) {
            var calls = 0
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("Unexpected single-byte read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    calls++
                    check(calls <= 2)
                    return if (calls == 1) 1 else invalid
                }
            }
            assertThrows(java.io.IOException::class.java) { files.stage(stream) }
            assertEquals(2, calls)
            assertTrue(stage.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun artworkCopyHandlesShortReadsAndExactSizeLimit() {
        val bytes = ByteArray(123456) { (it * 31).toByte() }
        var offset = 0
        val stream = object : java.io.InputStream() {
            override fun read(): Int = error("Unexpected single-byte read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (offset == bytes.size) return -1
                val count = minOf(len, 107, bytes.size - offset)
                bytes.copyInto(b, off, offset, offset + count)
                offset += count
                return count
            }
        }
        val output = java.io.ByteArrayOutputStream()
        assertEquals(bytes.size.toLong(), copyGameArtwork(stream, output))
        assertArrayEquals(bytes, output.toByteArray())
        val limit = GameArtworkFiles.MAX_IMAGE_BYTES
        val sink = object : java.io.OutputStream() {
            var written = 0L
            override fun write(b: Int) { written++ }
            override fun write(b: ByteArray, off: Int, len: Int) { written += len }
        }
        fun zeros(size: Long) = object : java.io.InputStream() {
            var remaining = size
            override fun read(): Int = error("Unexpected single-byte read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining == 0L) return -1
                val count = minOf(len.toLong(), remaining).toInt()
                remaining -= count
                return count
            }
        }
        assertEquals(limit, copyGameArtwork(zeros(limit), sink))
        assertEquals(limit, sink.written)
        sink.written = 0
        assertEquals(GameArtworkFailure.BYTES, assertThrows(GameArtworkValidationException::class.java) {
            copyGameArtwork(zeros(limit + 1), sink)
        }.kind)
        assertEquals(limit, sink.written)
    }

    @Test fun artworkCopyConsumesAtMostOneByteOverBudgetAndValidatesFinalProbe() {
        val limit = GameArtworkFiles.MAX_IMAGE_BYTES
        for (invalid in listOf(null, 0, -2, 2, Int.MAX_VALUE)) {
            var consumed = 0L
            var written = 0L
            var probes = 0
            val stream = object : java.io.InputStream() {
                override fun read(): Int = error("Unexpected single-byte read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    assertTrue(len.toLong() <= limit - consumed + 1)
                    if (consumed == limit) {
                        assertEquals(1, len)
                        assertEquals(1, ++probes)
                        if (invalid != null) return invalid
                    }
                    consumed += len
                    return len
                }
            }
            val sink = object : java.io.OutputStream() {
                override fun write(b: Int) { written++ }
                override fun write(b: ByteArray, off: Int, len: Int) { written += len }
            }
            val failure = assertThrows(java.io.IOException::class.java) {
                copyGameArtwork(stream, sink)
            }
            assertEquals(1, probes)
            assertEquals(limit, written)
            assertEquals(limit + if (invalid == null) 1L else 0L, consumed)
            if (invalid == null) {
                assertEquals(GameArtworkFailure.BYTES, (failure as GameArtworkValidationException).kind)
            } else {
                assertFalse(failure is GameArtworkValidationException)
            }
        }
    }

    @Test fun interruptionDuringArtworkReadPreventsPublicationAndCleansStage() {
        val context = storageContext(temporary.newFolder("interrupted-stream"))
        val files = GameArtworkFiles(context)
        val stage = File(context.cacheDir, "game_artwork_staging")
        val stream = object : java.io.InputStream() {
            override fun read(): Int = error("Unexpected single-byte read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                Thread.currentThread().interrupt()
                return 1
            }
        }
        try {
            assertThrows(InterruptedException::class.java) { files.stage(stream) }
        } finally {
            Thread.interrupted()
        }
        assertTrue(stage.listFiles().orEmpty().isEmpty())
    }

    @Test fun internalRomDirectoryAliasCannotDeleteOrReceiveAnotherRomArtwork() {
        val context = storageContext(temporary.newFolder("rom-alias"))
        val files = GameArtworkFiles(context)
        val actual = image(files, "actual")
        val root = actual.parentFile!!.parentFile!!
        val alias = File(root, GameArtworkFiles.directoryKey("alias"))
        Files.createSymbolicLink(alias.toPath(), actual.parentFile!!.toPath())
        try {
            val aliasedCover = File(alias, actual.name)
            assertNull(files.dimensions(aliasedCover.absolutePath))
            files.removePath(aliasedCover.absolutePath)
            files.remove("alias")
            files.reconcile(setOf(actual.absolutePath))
            assertTrue(actual.isFile)
            val staged = files.stage(actual.inputStream().use { it.readBytes() }.inputStream())
            try {
                assertThrows(java.io.IOException::class.java) {
                    files.commit("alias", GameArtworkKind.COVER, staged)
                }
                assertTrue(staged.file.isFile)
                assertEquals(1, actual.parentFile!!.listFiles()!!.size)
            } finally { files.discard(staged) }
        } finally { Files.deleteIfExists(alias.toPath()) }
    }

    @Test fun artworkRootAndStagingRootLinksAreRejected() {
        val context = storageContext(temporary.newFolder("root-alias"))
        val outside = temporary.newFolder("outside")
        val marker = File(outside, "marker").apply { writeText("keep") }
        val root = File(context.filesDir, "game_artwork")
        val staging = File(context.cacheDir, "game_artwork_staging")
        Files.createSymbolicLink(staging.toPath(), outside.toPath())
        try {
            assertThrows(java.io.IOException::class.java) {
                GameArtworkFiles(context).stage(byteArrayOf(1).inputStream())
            }
            GameArtworkFiles(context).reconcile(emptySet())
            assertEquals(listOf("marker"), outside.list()!!.toList())
        } finally { Files.deleteIfExists(staging.toPath()) }
        val files = GameArtworkFiles(context)
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAADCAIAAAA7ljmRAAAAFElEQVR4nGPUSljAAANMDEgAhQMAKzgBMKX6+B0AAAAASUVORK5CYII=")
        val staged = files.stage(png.inputStream())
        Files.createSymbolicLink(root.toPath(), outside.toPath())
        try {
            assertThrows(java.io.IOException::class.java) {
                files.commit("game", GameArtworkKind.COVER, staged)
            }
            files.reconcile(emptySet())
            assertEquals("keep", marker.readText())
            assertEquals(listOf("marker"), outside.list()!!.toList())
        } finally {
            files.discard(staged)
            Files.deleteIfExists(root.toPath())
        }
    }

    @Test fun changedOrLinkedStageCannotBePublished() {
        val context = storageContext(temporary.newFolder("stage-identity"))
        val files = GameArtworkFiles(context)
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAADCAIAAAA7ljmRAAAAFElEQVR4nGPUSljAAANMDEgAhQMAKzgBMKX6+B0AAAAASUVORK5CYII=")
        val changed = files.stage(png.inputStream())
        changed.file.appendBytes(byteArrayOf(1))
        assertThrows(java.io.IOException::class.java) {
            files.commit("game", GameArtworkKind.COVER, changed)
        }
        files.discard(changed)
        assertFalse(changed.file.exists())

        val modified = files.stage(png.inputStream())
        Files.setLastModifiedTime(modified.file.toPath(),
            java.nio.file.attribute.FileTime.fromMillis(modified.stamp.modified.toMillis() - 10_000))
        assertThrows(java.io.IOException::class.java) {
            files.commit("game", GameArtworkKind.COVER, modified)
        }
        files.discard(modified)

        val interrupted = files.stage(png.inputStream())
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedException::class.java) {
                files.commit("game", GameArtworkKind.COVER, interrupted)
            }
        } finally { Thread.interrupted() }
        assertTrue(interrupted.file.isFile)
        files.discard(interrupted)

        val linked = files.stage(png.inputStream())
        val original = temporary.newFile("outside.png").apply { writeBytes(png) }
        assertTrue(linked.file.delete())
        Files.createSymbolicLink(linked.file.toPath(), original.toPath())
        try {
            assertThrows(java.io.IOException::class.java) {
                files.commit("game", GameArtworkKind.COVER, linked)
            }
            files.discard(linked)
            assertArrayEquals(png, original.readBytes())
            assertTrue(Files.isSymbolicLink(linked.file.toPath()))
        } finally { Files.deleteIfExists(linked.file.toPath()) }
    }


    @Test fun equalLengthMutationWithRestoredMtimeCannotCommitDecodedArtwork() {
        val context = storageContext(temporary.newFolder("stage-content"))
        val files = GameArtworkFiles(context)
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAADCAIAAAA7ljmRAAAAFElEQVR4nGPUSljAAANMDEgAhQMAKzgBMKX6+B0AAAAASUVORK5CYII=")
        val staged = files.stage(png.inputStream())
        try {
            java.io.RandomAccessFile(staged.file, "rw").use { it.seek(0); it.write(0) }
            Files.setLastModifiedTime(staged.file.toPath(), staged.stamp.modified)
            assertEquals(staged.stamp, artworkStageStamp(staged.file.parentFile!!, staged.file))
            assertThrows(java.io.IOException::class.java) {
                files.commit("game", GameArtworkKind.COVER, staged)
            }
            val directory = File(File(context.filesDir, "game_artwork"), GameArtworkFiles.directoryKey("game"))
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally { files.discard(staged) }
        val clean = files.stage(png.inputStream())
        val result = File(files.commit("game", GameArtworkKind.COVER, clean))
        assertArrayEquals(png, result.readBytes())
        assertEquals(4 to 3, files.dimensions(result.absolutePath))
    }

    @Test fun staleDiscardDoesNotUnlinkReplacementStage() {
        val context = storageContext(temporary.newFolder("stale-discard"))
        val files = GameArtworkFiles(context)
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAQAAAADCAIAAAA7ljmRAAAAFElEQVR4nGPUSljAAANMDEgAhQMAKzgBMKX6+B0AAAAASUVORK5CYII=")
        val staged = files.stage(png.inputStream())
        val replacement = File(staged.file.parentFile!!, "replacement.part").apply { writeText("different") }
        Files.move(replacement.toPath(), staged.file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        files.discard(staged)
        assertEquals("different", staged.file.readText())
        assertThrows(java.io.IOException::class.java) {
            files.commit("game", GameArtworkKind.COVER, staged)
        }
    }
}

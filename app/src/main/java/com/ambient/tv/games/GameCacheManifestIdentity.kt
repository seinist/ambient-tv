package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

private fun manifestAttributes(path: Path): BasicFileAttributes? = try {
    Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
} catch (_: NoSuchFileException) { null }

private fun checkManifestIdentityInterrupt() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
}

/** Observed directory identity; aliases above the directory itself remain supported. */
internal class GameCacheManifestDirectory(directory: File) {
    private val path = directory.absoluteFile.toPath()
    private val original = manifestAttributes(path)?.takeIf { it.isDirectory }
        ?: throw IOException("Unsafe game cache directory")
    val real = path.toRealPath()

    private fun matches(): Boolean {
        val current = manifestAttributes(path)
        return current != null && current.isDirectory && path.toRealPath() == real &&
            (original.fileKey() == null || original.fileKey() == current.fileKey())
    }

    fun verify() {
        checkManifestIdentityInterrupt()
        if (!matches()) throw IOException("Game cache directory changed")
        checkManifestIdentityInterrupt()
    }

    fun canCleanUp(): Boolean = matches()
}

/** Detect observable changes, not same-inode same-timestamp edits or an atomic filesystem snapshot. */
internal class GameCacheManifestFile(
    private val path: Path,
    private val allowReplacementOfLink: Boolean = false,
    private val requireCanonical: Boolean = false,
) {
    private val original = manifestAttributes(path)
    val length: Long = original?.size() ?: -1L

    init {
        if (original == null && !allowReplacementOfLink || original != null &&
            !original.isRegularFile && !(allowReplacementOfLink && original.isSymbolicLink))
            throw IOException("Invalid game cache file")
        verify()
    }

    fun verify() {
        checkManifestIdentityInterrupt()
        val current = manifestAttributes(path)
        if (if (original == null) current != null else current == null ||
                original.isRegularFile != current.isRegularFile || original.isSymbolicLink != current.isSymbolicLink ||
                original.size() != current.size() || original.lastModifiedTime() != current.lastModifiedTime() ||
                (original.fileKey() != null && original.fileKey() != current.fileKey()))
            throw IOException("Game cache file changed")
        if (requireCanonical && path.toRealPath() != path)
            throw IOException("Unsafe cached game file")
        checkManifestIdentityInterrupt()
    }
}

/** Capture the marker and its directory before processing a manifest. */
internal class GameCacheManifestMarker(marker: File, private val writable: Boolean = false) {
    val path: Path = marker.absoluteFile.toPath()
    private val parent = GameCacheManifestDirectory(path.parent?.toFile() ?: throw IOException("Missing marker directory"))
    private val previous = GameCacheManifestFile(path, allowReplacementOfLink = writable)
    val length: Long get() = previous.length

    fun verify() {
        parent.verify()
        previous.verify()
    }

    /** Replace the marker, never the target of an old marker symlink. No partial-copy fallback. */
    fun publish(bytes: ByteArray, verifyContent: () -> Unit) {
        check(writable)
        verify()
        val stage = Files.createTempFile(parent.real, ".game-manifest-", ".tmp")
        val original = manifestAttributes(stage) ?: throw IOException("Missing game cache marker stage")
        var moved = false
        try {
            parent.verify()
            Files.newOutputStream(stage, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS).use { it.write(bytes) }
            val sealed = GameCacheManifestFile(stage, requireCanonical = true)
            val written = manifestAttributes(stage) ?: throw IOException("Missing game cache marker stage")
            if (sealed.length != bytes.size.toLong() ||
                (original.fileKey() != null && original.fileKey() != written.fileKey()))
                throw IOException("Game cache marker stage changed")
            verifyContent()
            verify()
            sealed.verify()
            checkManifestIdentityInterrupt()
            Files.move(stage, path, ATOMIC_MOVE, REPLACE_EXISTING)
            moved = true
        } finally {
            // Cleanup is intentionally not interruptible. The real path might have been
            // replaced: don't delete an unrelated file at the old stage name.
            try {
                if (!moved && parent.canCleanUp()) {
                    val current = manifestAttributes(stage)
                    if (current != null && current.isRegularFile &&
                        (original.fileKey() == null || original.fileKey() == current.fileKey()))
                        Files.deleteIfExists(stage)
                }
            } catch (_: IOException) { } catch (_: SecurityException) { }
        }
    }
}

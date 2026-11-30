package com.ambient.tv.games

import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

/** Own a same-directory stage and bind publication and cleanup to the observed destination.
 * App storage aliases above the parent are permitted. This detects observable replacements,
 * not arbitrary concurrent filesystem races or same-inode, same-timestamp content edits. */
internal class GameRomStageDestination(target: File, prefix: String) : Closeable {
    private val destination = target.absoluteFile.toPath()
    private val parent = destination.parent ?: throw GameArchiveException("Missing ROM destination directory")
    private val realParent = parent.toRealPath()
    private val parentIdentity = attributes(parent).also {
        if (!it.isDirectory) throw GameArchiveException("Unsafe ROM destination directory")
    }
    private val partial: Path
    private val original: BasicFileAttributes
    private var sealed: BasicFileAttributes? = null
    private var published = false

    init {
        checkArchiveReadInterrupted()
        verifyDestination()
        partial = Files.createTempFile(parent, prefix, ".partial")
        try {
            original = attributes(partial)
            if (!original.isRegularFile) throw GameArchiveException("Unsafe ROM stage")
            verifyDestination()
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun attributes(path: Path): BasicFileAttributes =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    private fun verifyParent() {
        val current = attributes(parent)
        if (!current.isDirectory || parent.toRealPath() != realParent ||
            (parentIdentity.fileKey() != null && parentIdentity.fileKey() != current.fileKey()))
            throw GameArchiveException("ROM destination directory changed")
    }

    private fun verifyDestination() {
        verifyParent()
        val current = try { attributes(destination) } catch (_: NoSuchFileException) { null }
        if (current != null && !current.isRegularFile)
            throw GameArchiveException("Unsafe ROM destination")
    }

    private fun verifiedStage(): BasicFileAttributes {
        verifyDestination()
        val current = attributes(partial)
        if (!current.isRegularFile || (original.fileKey() != null && original.fileKey() != current.fileKey()))
            throw GameArchiveException("ROM stage identity changed")
        checkArchiveReadInterrupted()
        return current
    }

    fun openOutput(): OutputStream {
        check(!published && sealed == null)
        verifiedStage()
        return Files.newOutputStream(partial, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS).buffered(256 * 1024)
    }

    fun seal(copied: Long) {
        check(!published && sealed == null)
        val current = verifiedStage()
        if (copied < 0L || current.size() != copied) throw GameArchiveException("ROM stage size changed")
        sealed = current
    }

    fun publish() {
        check(!published)
        val expected = checkNotNull(sealed)
        val current = verifiedStage()
        if (expected.size() != current.size() || expected.lastModifiedTime() != current.lastModifiedTime() ||
            (expected.fileKey() != null && expected.fileKey() != current.fileKey()))
            throw GameArchiveException("ROM stage changed before publication")
        checkArchiveReadInterrupted()
        Files.move(partial, destination, ATOMIC_MOVE, REPLACE_EXISTING)
        published = true
    }

    override fun close() {
        if (published) return
        // A replaced parent may contain a different file with the same stage name.
        // Never clean up through that path. The detached original can be reclaimed later.
        try {
            verifyParent()
            Files.deleteIfExists(partial)
        } catch (_: java.io.IOException) { } catch (_: SecurityException) { }
    }
}

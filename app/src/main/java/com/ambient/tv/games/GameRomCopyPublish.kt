package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/** Publish a complete copy only after both source and output streams have closed successfully. */
internal suspend fun publishGameCopy(
    target: File, checkActive: () -> Unit,
    write: suspend (OutputStream) -> Long,
): Long {
    fun check() {
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }
    check()
    val path = target.absoluteFile.toPath()
    val parent = path.parent ?: throw IOException("Missing game copy directory")
    if (Files.isSymbolicLink(path) || Files.isSymbolicLink(parent))
        throw IOException("Unsafe game copy destination")
    val partial = Files.createTempFile(parent, ".rom-copy-", ".partial")
    try {
        val original = Files.readAttributes(partial, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!original.isRegularFile) throw IOException("Unsafe game copy stage")
        val copied = Files.newOutputStream(partial, StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS).buffered(256 * 1024).use { write(it) }
        // Run the caller's final cancellation callback before validating the staged path.
        check()
        val staged = Files.readAttributes(partial, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (!staged.isRegularFile || (original.fileKey() != null && original.fileKey() != staged.fileKey()) ||
            copied < 0L || staged.size() != copied)
            throw IOException("Game copy stage changed before publication")
        // Both paths are on the same filesystem; never fall back to a partial destination copy.
        Files.move(partial, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return copied
    } finally {
        Files.deleteIfExists(partial)
    }
}

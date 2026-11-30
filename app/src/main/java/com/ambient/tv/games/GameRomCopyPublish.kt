package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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
        val copied = Files.newOutputStream(partial).buffered(256 * 1024).use { write(it) }
        if (copied < 0L || Files.size(partial) != copied)
            throw IOException("Game copy length changed before publication")
        check()
        // Both paths are on the same filesystem; never fall back to a partial destination copy.
        Files.move(partial, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return copied
    } finally {
        Files.deleteIfExists(partial)
    }
}

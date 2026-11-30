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
    private enum class State { NEW, OPEN, OUTPUT_CLOSED, SEALED, PUBLISHED, FAILED, CLOSED }
    private val destination = target.absoluteFile.toPath()
    private val parent = destination.parent ?: throw GameArchiveException("Missing ROM destination directory")
    private val realParent = parent.toRealPath()
    private val parentIdentity = attributes(parent).also {
        if (!it.isDirectory) throw GameArchiveException("Unsafe ROM destination directory")
    }
    private val previous = destinationAttributes()
    private val partial: Path
    private val original: BasicFileAttributes
    private var sealed: BasicFileAttributes? = null
    private var state = State.NEW
    private var output: OutputStream? = null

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

    private fun destinationAttributes(): BasicFileAttributes? {
        verifyParent()
        val current = try { attributes(destination) } catch (_: NoSuchFileException) { null }
        if (current != null && !current.isRegularFile)
            throw GameArchiveException("Unsafe ROM destination")
        return current
    }

    private fun sameFile(expected: BasicFileAttributes, current: BasicFileAttributes): Boolean =
        expected.size() == current.size() && expected.lastModifiedTime() == current.lastModifiedTime() &&
            (expected.fileKey() == null || expected.fileKey() == current.fileKey())

    private fun verifyDestination() {
        val current = destinationAttributes()
        if (if (previous == null) current != null else current == null || !sameFile(previous, current))
            throw GameArchiveException("ROM destination changed during copy")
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
        check(state == State.NEW)
        state = State.FAILED // failures may not be retried on the same stage
        verifiedStage()
        val stream = Files.newOutputStream(partial, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS).buffered(256 * 1024)
        state = State.OPEN
        return object : OutputStream() {
            private var closed = false
            private fun requireOpen() = check(!closed && state == State.OPEN)
            private inline fun perform(action: () -> Unit) {
                requireOpen()
                try { action() } catch (error: Throwable) {
                    state = State.FAILED
                    throw error
                }
            }
            override fun write(b: Int) = perform { stream.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) = perform { stream.write(b, off, len) }
            override fun flush() = perform { stream.flush() }
            override fun close() {
                if (closed) return
                closed = true
                val valid = state == State.OPEN
                state = State.FAILED
                output = null
                stream.close()
                if (valid) state = State.OUTPUT_CLOSED
            }
        }.also { output = it }
    }

    fun seal(copied: Long) {
        check(state == State.OUTPUT_CLOSED)
        state = State.FAILED
        val current = verifiedStage()
        if (copied < 0L || current.size() != copied) throw GameArchiveException("ROM stage size changed")
        sealed = current
        state = State.SEALED
    }

    fun publish() {
        check(state == State.SEALED)
        state = State.FAILED
        val expected = checkNotNull(sealed)
        val current = verifiedStage()
        if (!sameFile(expected, current)) throw GameArchiveException("ROM stage changed before publication")
        checkArchiveReadInterrupted()
        Files.move(partial, destination, ATOMIC_MOVE, REPLACE_EXISTING)
        state = State.PUBLISHED
    }

    override fun close() {
        if (state == State.PUBLISHED || state == State.CLOSED) return
        try {
            output?.close()
        } finally {
            state = State.CLOSED
            // A replaced parent may contain a different file with the same stage name.
            // Never clean up through that path. The detached original can be reclaimed later.
            try {
                verifyParent()
                Files.deleteIfExists(partial)
            } catch (_: java.io.IOException) { } catch (_: SecurityException) { }
        }
    }
}

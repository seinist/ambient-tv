package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

/** App-owned save files. Resolve only the trusted Android filesDir alias, never child symlinks. */
internal class GameSaveFileIO(root: File) {
    private val alias = root.absoluteFile.toPath().normalize()
    private val base = root.canonicalFile.toPath()

    private fun attributes(path: Path): BasicFileAttributes =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    private fun optionalAttributes(path: Path): BasicFileAttributes? =
        try { attributes(path) } catch (_: NoSuchFileException) { null }

    private fun ownedPath(file: File): Path {
        val path = file.absoluteFile.toPath()
        // Path.relativize may normalize dot segments; reject them before deriving the relative path.
        if (path.any { it.toString() == "." || it.toString() == ".." }) throw IOException("Unsafe save path")
        val relative = when {
            path.startsWith(alias) -> alias.relativize(path)
            path.startsWith(base) -> base.relativize(path)
            else -> throw IOException("Save file is outside the app directory")
        }
        if (relative.any { it.toString() == "." || it.toString() == ".." }) throw IOException("Unsafe save path")
        return base.resolve(relative)
    }

    private fun ensureDirectories(path: Path, create: Boolean) {
        if (!path.startsWith(base) || !attributes(base).isDirectory) throw IOException("Unsafe save root")
        var parent = base
        for (part in base.relativize(path)) {
            if (part.toString().isEmpty()) continue
            checkActive()
            parent = parent.resolve(part)
            if (create && optionalAttributes(parent) == null) {
                try { Files.createDirectory(parent) } catch (_: FileAlreadyExistsException) { }
            }
            if (!attributes(parent).isDirectory) throw IOException("Unsafe save directory")
        }
    }

    fun directory(file: File): File {
        checkActive()
        val path = ownedPath(file)
        ensureDirectories(path, create = true)
        checkActive()
        return path.toFile()
    }

    private fun target(file: File, createParent: Boolean = false): Path {
        val path = ownedPath(file)
        if (path == base) throw IOException("Missing save filename")
        ensureDirectories(path.parent, createParent)
        val attrs = optionalAttributes(path)
        if (attrs != null && !attrs.isRegularFile) throw IOException("Unsafe save file")
        return path
    }

    private fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Save file I/O interrupted")
    }

    private fun sameIdentity(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
        before.fileKey() == null || before.fileKey() == after.fileKey()

    /** Exact, bounded read; an observed replacement or growth cannot publish a mixed buffer. */
    fun read(file: File, maxBytes: Long = MAX_BYTES): ByteArray? {
        require(maxBytes in 1..MAX_BYTES)
        checkActive()
        return try {
            val path = target(file)
            val before = attributes(path)
            val length = before.size()
            if (!before.isRegularFile || length !in 1..maxBytes) return null
            val bytes = ByteArray(length.toInt())
            FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
                if (channel.size() != length) return null
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.position() < bytes.size) {
                    checkActive()
                    buffer.limit(minOf(bytes.size, buffer.position() + IO_CHUNK))
                    val count = channel.read(buffer)
                    checkActive()
                    if (count <= 0) return null
                }
                checkActive()
                val eof = channel.read(ByteBuffer.allocate(1))
                checkActive()
                if (eof != -1 || channel.size() != length) return null
            }
            val after = attributes(target(file))
            checkActive()
            if (!sameFirmwareFileSnapshot(before, after)) null else bytes
        } catch (error: ClosedByInterruptException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Save file I/O interrupted").apply { initCause(error) }
        } catch (error: InterruptedIOException) {
            throw error
        } catch (_: IOException) {
            checkActive()
            null
        }
    }

    /** Size/date preserve the old mirror stamp format. Unsafe or missing files are absent. */
    fun stat(file: File): BasicFileAttributes? {
        checkActive()
        return try {
            optionalAttributes(target(file))?.takeIf { it.isRegularFile }
        } catch (error: InterruptedIOException) {
            throw error
        } catch (_: IOException) {
            checkActive()
            null
        }
    }

    /** Missing and unreadable are not interchangeable for remote synchronization. */
    fun statStrict(file: File): BasicFileAttributes? {
        checkActive()
        val result = optionalAttributes(target(file))
        checkActive()
        if (result != null && !result.isRegularFile) throw IOException("Unsafe save file")
        return result
    }

    /** Compare a previously captured version without allocating another full payload. */
    fun matches(file: File, expected: BasicFileAttributes?, bytes: ByteArray,
                check: () -> Unit): Boolean {
        checkActive()
        check()
        val path = target(file)
        val before = optionalAttributes(path)
        if (expected == null) {
            checkActive()
            check()
            return before == null
        }
        if (before == null || !sameFirmwareFileSnapshot(expected, before) || before.size() != bytes.size.toLong())
            return false
        FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            if (channel.size() != before.size()) return false
            val scratch = ByteArray(minOf(IO_CHUNK, maxOf(1, bytes.size)))
            val buffer = ByteBuffer.wrap(scratch)
            var offset = 0
            while (offset < bytes.size) {
                checkActive()
                check()
                buffer.clear()
                buffer.limit(minOf(scratch.size, bytes.size - offset))
                val count = channel.read(buffer)
                checkActive()
                check()
                if (count <= 0) return false
                for (i in 0 until count) if (scratch[i] != bytes[offset + i]) return false
                offset += count
            }
            buffer.clear()
            buffer.limit(1)
            if (channel.read(buffer) != -1 || channel.size() != before.size()) return false
        }
        checkActive()
        check()
        val after = optionalAttributes(target(file)) ?: return false
        return sameFirmwareFileSnapshot(before, after)
    }

    /** Reject known invalid destinations before a caller changes any files in a save slot. */
    fun preflightWrite(files: Collection<File>) {
        for (file in files) {
            checkActive()
            target(file, createParent = true)
        }
        checkActive()
    }

    /** Unique private stage; failed writes or moves cannot replace a complete previous save.
     * An empty payload is never published: it must not replace a complete previous save. */
    fun write(file: File, bytes: ByteArray) {
        publish(file, bytes) { true }
    }

    /** Serialize the final compare/rename with other app-owned publications to this path.
     * The condition must not publish another file or suspend. */
    fun writeIfUnchanged(file: File, bytes: ByteArray, condition: () -> Boolean): Boolean =
        publish(file, bytes, condition)

    private fun publish(file: File, bytes: ByteArray, condition: () -> Boolean): Boolean {
        checkActive()
        if (bytes.isEmpty()) return false
        if (bytes.size.toLong() > MAX_BYTES) throw IOException("Save file exceeds limit")
        val path = target(file, createParent = true)
        val parent = attributes(path.parent)
        val stage = Files.createTempFile(path.parent, ".save-", ".partial")
        var published = false
        val result = try {
            val original = attributes(stage)
            if (!original.isRegularFile) throw IOException("Unsafe save stage")
            FileChannel.open(stage, WRITE, NOFOLLOW_LINKS).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.position() < bytes.size) {
                    checkActive()
                    buffer.limit(minOf(bytes.size, buffer.position() + IO_CHUNK))
                    // A regular file channel should make progress or fail.
                    val count = channel.write(buffer)
                    checkActive()
                    if (count <= 0) throw IOException("Incomplete save write")
                }
                checkActive()
                channel.force(true)
            }
            checkActive()
            synchronized(PUBLICATION_LOCKS[(path.hashCode() and Int.MAX_VALUE) % PUBLICATION_LOCKS.size]) {
                target(file)
                val after = attributes(stage)
                if (!sameIdentity(parent, attributes(path.parent)) ||
                    !after.isRegularFile || !sameIdentity(original, after) || after.size() != bytes.size.toLong())
                    throw IOException("Save stage changed before publication")
                checkActive()
                if (!condition()) return@synchronized false
                checkActive()
                target(file)
                if (!sameIdentity(parent, attributes(path.parent)) ||
                    !sameFirmwareFileSnapshot(after, attributes(stage)))
                    throw IOException("Save stage changed during publication guard")
                Files.move(stage, path, ATOMIC_MOVE, REPLACE_EXISTING)
                published = true
                true
            }
        } catch (error: ClosedByInterruptException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Save file I/O interrupted").apply { initCause(error) }
        } finally {
            // Do not inspect or unlink a reused stage pathname after publication.
            if (!published) {
                val current = optionalAttributes(path.parent)
                if (current?.isDirectory == true && sameIdentity(parent, current)) Files.deleteIfExists(stage)
            }
        }
        // Persist the rename itself (power loss on TV boxes). Best effort: the new save is
        // already published, and some filesystems/runtimes cannot open or sync a directory.
        if (published) syncDirectory(path.parent)
        return result
    }

    private fun syncDirectory(directory: Path) {
        try {
            FileChannel.open(directory, READ).use { it.force(true) }
        } catch (error: ClosedByInterruptException) {
            Thread.currentThread().interrupt()
        } catch (_: IOException) {
        } catch (_: UnsupportedOperationException) {
        }
    }

    companion object {
        const val MAX_BYTES = 64L * 1024 * 1024
        private const val IO_CHUNK = 64 * 1024
        private val PUBLICATION_LOCKS = Array(64) { Any() }
    }
}

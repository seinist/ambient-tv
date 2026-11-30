package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.channels.Channels
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.NoSuchFileException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Stage a verified firmware beside its destination; concurrent imports never share a stage. */
internal object GameBiosInstall {
    private const val MAX_BYTES = 32L * 1024 * 1024

    fun install(target: File, size: Long, expectedMd5: Collection<String>,
                readAt: (Long, ByteArray, Int) -> Int): String =
        stage(target, size, expectedMd5, readAt).use { it.publish() }

    /** Source close is part of the transfer: never publish on a failed or cancelled close. */
    fun <S : AutoCloseable> installFromSource(
        target: File, expectedMd5: Collection<String>, open: () -> S,
        size: (S) -> Long, readAt: (S, Long, ByteArray, Int) -> Int,
    ): String {
        var pending: Pending? = null
        try {
            checkInterrupted()
            open().use { source ->
                pending = stage(target, size(source), expectedMd5) { offset, buffer, count ->
                    readAt(source, offset, buffer, count)
                }
            }
            checkInterrupted()
            return checkNotNull(pending).publish()
        } finally {
            pending?.close()
        }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
    }

    private fun checkedParent(target: File): Path {
        val parent = target.absoluteFile.parentFile?.toPath() ?: throw IOException("Missing BIOS directory")
        if (!Files.isDirectory(parent, NOFOLLOW_LINKS)) throw IOException("Unsafe BIOS directory")
        val attrs = try {
            Files.readAttributes(target.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) { null }
        if (attrs != null && !attrs.isRegularFile) throw IOException("Unsafe BIOS destination")
        return parent
    }

    // Directory timestamps can change merely by creating/removing a stage. Some providers
    // also synthesize creationTime from mtime; only compare an available stable file key.
    private fun sameParent(parent: Path, expected: BasicFileAttributes): Boolean {
        val actual = Files.readAttributes(parent, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        return actual.isDirectory && (expected.fileKey() == null || expected.fileKey() == actual.fileKey())
    }

    private fun cleanupStage(stage: Path, parentIdentity: BasicFileAttributes) {
        // A replaced parent may contain a different file under the old temporary name.
        val same = try { sameParent(stage.parent, parentIdentity) } catch (_: NoSuchFileException) { false }
        if (same) Files.deleteIfExists(stage)
    }

    private class Pending(
        private val stage: Path, private val target: File,
        private val original: BasicFileAttributes, private val parentIdentity: BasicFileAttributes,
        private val bytes: Long, private val digest: String,
    ) : AutoCloseable {
        fun publish(): String {
            checkInterrupted()
            val parent = checkedParent(target)
            if (!sameParent(parent, parentIdentity))
                throw IOException("BIOS directory changed before publication")
            val before = Files.readAttributes(stage, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!before.isRegularFile || before.size() != bytes ||
                (original.fileKey() != null && original.fileKey() != before.fileKey()))
                throw IOException("BIOS stage changed before publication")
            // Re-read after all external callbacks (including source close). A same-inode,
            // same-length write would otherwise pass the identity/size check.
            if (GameFirmwareDigest.md5(stage.toFile()) != digest)
                throw IOException("BIOS stage checksum changed before publication")
            val after = Files.readAttributes(stage, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!sameFirmwareFileSnapshot(before, after)) throw IOException("BIOS stage changed during verification")
            if (!sameParent(checkedParent(target), parentIdentity))
                throw IOException("BIOS directory changed before publication")
            checkInterrupted()
            Files.move(stage, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return digest
        }

        override fun close() { cleanupStage(stage, parentIdentity) }
    }

    private fun stage(target: File, size: Long, expectedMd5: Collection<String>,
                      readAt: (Long, ByteArray, Int) -> Int): Pending {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
        if (size > MAX_BYTES) throw IOException("BIOS file exceeds limit")
        val limit = if (size > 0) size else MAX_BYTES
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
        val parent = checkedParent(target)
        val parentIdentity = Files.readAttributes(parent, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        val stage = Files.createTempFile(parent, ".bios-", ".partial")
        var ready = false
        try {
            val original = Files.readAttributes(stage, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!original.isRegularFile) throw IOException("Unsafe BIOS stage")
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(minOf(64L * 1024, limit).toInt())
            var position = 0L
            FileChannel.open(stage, WRITE, NOFOLLOW_LINKS).use { channel ->
                val out = Channels.newOutputStream(channel)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
                    val request = minOf(buffer.size.toLong(), limit - position + 1).toInt()
                    val count = readAt(position, buffer, request)
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
                    if (count == -1) break
                    if (count !in 1..request) throw IOException("Invalid or stalled BIOS read")
                    if (count.toLong() > limit - position)
                        throw IOException(if (size > 0) "BIOS size changed" else "BIOS file exceeds limit")
                    out.write(buffer, 0, count)
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
                    digest.update(buffer, 0, count)
                    position += count
                }
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
                if (position == 0L || size > 0 && position != size) throw IOException("Incomplete BIOS file")
                channel.force(true)
            }
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
            val matches = expectedMd5.any {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
                it.equals(actual, ignoreCase = true)
            }
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
            if (!matches) throw IOException("BIOS checksum does not match any known firmware version")
            return Pending(stage, target, original, parentIdentity, position, actual).also { ready = true }
        } catch (error: ClosedByInterruptException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("BIOS import interrupted").apply { initCause(error) }
        } finally {
            if (!ready) cleanupStage(stage, parentIdentity)
        }
    }
}

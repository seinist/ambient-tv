package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.channels.Channels
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Stage a verified firmware beside its destination; concurrent imports never share a stage. */
internal object GameBiosInstall {
    private const val MAX_BYTES = 32L * 1024 * 1024

    fun install(target: File, size: Long, expectedMd5: Collection<String>,
                readAt: (Long, ByteArray, Int) -> Int) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
        if (size > MAX_BYTES) throw IOException("BIOS file exceeds limit")
        val limit = if (size > 0) size else MAX_BYTES
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
        val parent = target.absoluteFile.parentFile ?: throw IOException("Missing BIOS directory")
        val stage = Files.createTempFile(parent.toPath(), ".bios-", ".partial")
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
            val staged = Files.readAttributes(stage, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("BIOS import interrupted")
            if (!staged.isRegularFile || staged.size() != position ||
                (original.fileKey() != null && original.fileKey() != staged.fileKey()))
                throw IOException("BIOS stage changed before publication")
            // Same-directory atomic rename leaves the previous verified file visible until commit.
            // If atomic replacement is unsupported, fail without deleting the old firmware.
            Files.move(stage, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (error: ClosedByInterruptException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("BIOS import interrupted").apply { initCause(error) }
        } finally {
            Files.deleteIfExists(stage)
        }
    }
}

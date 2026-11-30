package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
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
        val stage = Files.createTempFile(parent.toPath(), ".bios-", ".partial").toFile()
        try {
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(minOf(64L * 1024, limit).toInt())
            var position = 0L
            stage.outputStream().use { out ->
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
                out.fd.sync()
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
            // Same-directory atomic rename leaves the previous verified file visible until commit.
            // If atomic replacement is unsupported, fail without deleting the old firmware.
            Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(stage.toPath())
        }
    }
}

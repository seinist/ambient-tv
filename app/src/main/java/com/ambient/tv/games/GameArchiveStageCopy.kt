package com.ambient.tv.games

import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.zip.CRC32
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/** Copy one decoded stream without allowing a stalled decoder or oversized output to publish a ROM. */
internal fun copyStagedGameRom(
    input: InputStream,
    output: OutputStream,
    expectedSize: Long,
    maxOutputBytes: Long,
    expectedCrc: Long?,
    onProgress: (Float?) -> Unit,
): Long {
    validateStagedGameRomMetadata(expectedSize, maxOutputBytes, expectedCrc)
    val limit = if (expectedSize >= 0L) expectedSize else maxOutputBytes
    val buffer = ByteArray(minOf(128L * 1024, maxOf(1L, limit)).toInt())
    val digest = expectedCrc?.let { CRC32() }
    var total = 0L
    while (true) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val remaining = limit - total
        val wanted = if (remaining < buffer.size) (remaining + 1).toInt() else buffer.size
        val n = input.read(buffer, 0, wanted)
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (n == -1) break
        if (n !in 1..wanted) throw GameArchiveException("Archive read made no progress or returned an invalid length")
        if (n.toLong() > remaining) throw GameArchiveException("Unpacked ROM exceeds declared size or cache budget")
        output.write(buffer, 0, n)
        digest?.update(buffer, 0, n)
        total += n
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        onProgress(if (expectedSize > 0L) (total.toDouble() / expectedSize).toFloat().coerceIn(0f, 1f) else null)
    }
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    if (total == 0L || (expectedSize >= 0L && total != expectedSize))
        throw GameArchiveException("Truncated or empty ROM in archive")
    if (expectedCrc != null && expectedCrc != digest?.value)
        throw GameArchiveException("ROM archive checksum mismatch")
    return total
}

private fun validateStagedGameRomMetadata(expectedSize: Long, maxOutputBytes: Long, expectedCrc: Long?) {
    require(maxOutputBytes > 0)
    if (expectedCrc != null && expectedCrc !in 0L..0xffffffffL)
        throw GameArchiveException("Invalid ROM archive checksum")
    if (expectedSize < -1L || expectedSize == 0L)
        throw GameArchiveException("Invalid or empty ROM archive size")
    if (expectedSize > maxOutputBytes)
        throw GameArchiveException("Unpacked ROM exceeds cache budget")
}

/** Do not expose a staged file until both decoder and buffered output have closed successfully. */
internal fun publishStagedGameRom(
    input: InputStream,
    targetFile: () -> File,
    expectedSize: Long,
    maxOutputBytes: Long,
    expectedCrc: Long?,
    onProgress: (Float?) -> Unit,
): File {
    var partial: File? = null
    try {
        val (target, copied, original) = input.use { source ->
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            validateStagedGameRomMetadata(expectedSize, maxOutputBytes, expectedCrc)
            val target = targetFile()
            val staged = File.createTempFile(".rom-stage-", ".partial", target.parentFile).also { partial = it }
            val original = Files.readAttributes(staged.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!original.isRegularFile) throw GameArchiveException("Unsafe staged ROM")
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val copied = Files.newOutputStream(staged.toPath(), StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS).buffered(256 * 1024).use { output ->
                copyStagedGameRom(source, output, expectedSize, maxOutputBytes, expectedCrc, onProgress)
            }
            Triple(target, copied, original)
        }
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val staged = checkNotNull(partial)
        val attributes = Files.readAttributes(staged.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (!attributes.isRegularFile || (original.fileKey() != null && original.fileKey() != attributes.fileKey()) ||
            attributes.size() != copied)
            throw GameArchiveException("Staged ROM changed before publication")
        if (!staged.renameTo(target))
            throw GameArchiveException("Cannot complete extracted ROM")
        return target
    } finally {
        partial?.delete()
    }
}

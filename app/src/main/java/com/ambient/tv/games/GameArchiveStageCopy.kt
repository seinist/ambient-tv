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

/**
 * Own a single staged ROM across nested decoder and archive-container lifetimes.
 * Publication is a separate step, only after the caller has closed those owners.
 */
internal class GameRomStageTransaction : java.io.Closeable {
    private var pending: Pending? = null
    private var closed = false

    private class Pending(val target: File, val staged: File, val copied: Long,
                          val original: BasicFileAttributes, val sealed: BasicFileAttributes)

    fun prepare(
        input: InputStream,
        targetFile: () -> File,
        expectedSize: Long,
        maxOutputBytes: Long,
        expectedCrc: Long?,
        onProgress: (Float?) -> Unit,
    ) {
        var partial: File? = null
        try {
            val prepared = input.use { source ->
                check(!closed && pending == null)
                checkArchiveReadInterrupted()
                validateStagedGameRomMetadata(expectedSize, maxOutputBytes, expectedCrc)
                val target = targetFile()
                val staged = File.createTempFile(".rom-stage-", ".partial", target.parentFile).also { partial = it }
                val original = Files.readAttributes(staged.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                if (!original.isRegularFile) throw GameArchiveException("Unsafe staged ROM")
                checkArchiveReadInterrupted()
                val copied = Files.newOutputStream(staged.toPath(), StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS).buffered(256 * 1024).use { output ->
                    copyStagedGameRom(source, output, expectedSize, maxOutputBytes, expectedCrc, onProgress)
                }
                val sealed = Files.readAttributes(staged.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                if (!sealed.isRegularFile || (original.fileKey() != null && original.fileKey() != sealed.fileKey()) ||
                    sealed.size() != copied)
                    throw GameArchiveException("Staged ROM changed during decoding")
                checkArchiveReadInterrupted()
                Pending(target, staged, copied, original, sealed)
            }
            checkArchiveReadInterrupted()
            pending = prepared
            partial = null // ownership transferred to the transaction
        } finally {
            partial?.delete()
        }
    }

    fun publish(verifySource: () -> Unit): File? {
        check(!closed)
        val stage = pending ?: return null
        checkArchiveReadInterrupted()
        verifySource()
        checkArchiveReadInterrupted()
        val attributes = Files.readAttributes(stage.staged.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        checkArchiveReadInterrupted()
        if (!attributes.isRegularFile ||
            (stage.original.fileKey() != null && stage.original.fileKey() != attributes.fileKey()) ||
            (stage.sealed.fileKey() != null && stage.sealed.fileKey() != attributes.fileKey()) ||
            attributes.size() != stage.copied || attributes.lastModifiedTime() != stage.sealed.lastModifiedTime())
            throw GameArchiveException("Staged ROM changed before publication")
        if (!stage.staged.renameTo(stage.target))
            throw GameArchiveException("Cannot complete extracted ROM")
        pending = null
        return stage.target
    }

    override fun close() {
        closed = true
        pending?.staged?.delete()
        pending = null
    }
}

/** Finish all nested owners before committing the one staged file. */
internal fun withGameRomStage(
    verifySource: () -> Unit = {},
    block: (GameRomStageTransaction) -> Unit,
): File? = GameRomStageTransaction().use { transaction ->
    block(transaction)
    transaction.publish(verifySource)
}

/** The standalone decoder path uses the same transaction and close-before-commit contract. */
internal fun publishStagedGameRom(
    input: InputStream,
    targetFile: () -> File,
    expectedSize: Long,
    maxOutputBytes: Long,
    expectedCrc: Long?,
    onProgress: (Float?) -> Unit,
): File = checkNotNull(withGameRomStage { transaction ->
    transaction.prepare(input, targetFile, expectedSize, maxOutputBytes, expectedCrc, onProgress)
})

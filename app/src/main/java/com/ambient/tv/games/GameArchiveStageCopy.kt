package com.ambient.tv.games

import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.zip.CRC32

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
        val n = gameMediaIo { input.read(buffer, 0, wanted) }
        if (n == -1) break
        if (n !in 1..wanted) throw GameArchiveException("Archive read made no progress or returned an invalid length")
        if (n.toLong() > remaining) throw GameArchiveException("Unpacked ROM exceeds declared size or cache budget")
        gameMediaIo { output.write(buffer, 0, n) }
        digest?.update(buffer, 0, n)
        total += n
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        gameMediaIo {
            onProgress(if (expectedSize > 0L) (total.toDouble() / expectedSize).toFloat().coerceIn(0f, 1f) else null)
        }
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

    private class Pending(val target: File, val stage: GameRomStageDestination)

    fun prepare(
        input: InputStream,
        targetFile: () -> File,
        expectedSize: Long,
        maxOutputBytes: Long,
        expectedCrc: Long?,
        onProgress: (Float?) -> Unit,
    ) {
        var partial: GameRomStageDestination? = null
        try {
            val prepared = input.use { source ->
                check(!closed && pending == null)
                checkArchiveReadInterrupted()
                validateStagedGameRomMetadata(expectedSize, maxOutputBytes, expectedCrc)
                val target = targetFile()
                val stage = GameRomStageDestination(target, ".rom-stage-").also { partial = it }
                val copied = stage.openOutput().use { output ->
                    copyStagedGameRom(source, output, expectedSize, maxOutputBytes, expectedCrc, onProgress)
                }
                stage.seal(copied)
                Pending(target, stage)
            }
            checkArchiveReadInterrupted()
            pending = prepared
            partial = null // ownership transferred to the transaction
        } finally {
            partial?.close()
        }
    }

    fun publish(verifySource: () -> Unit): File? {
        check(!closed)
        val entry = pending ?: return null
        checkArchiveReadInterrupted()
        verifySource()
        checkArchiveReadInterrupted()
        entry.stage.publish()
        pending = null
        return entry.target
    }

    override fun close() {
        closed = true
        pending?.stage?.close()
        pending = null
    }
}

/** Finish all nested owners before committing the one staged file. */
internal fun withGameRomStage(
    verifySource: () -> Unit = {},
    block: (GameRomStageTransaction) -> Unit,
): File? = try {
    GameRomStageTransaction().use { transaction ->
        block(transaction)
        transaction.publish(verifySource)
    }
} catch (failure: Exception) {
    rethrowDirectGameCancellation(failure)
    throw failure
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

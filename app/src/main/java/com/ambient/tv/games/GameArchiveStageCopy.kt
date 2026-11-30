package com.ambient.tv.games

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
    require(maxOutputBytes > 0)
    if (expectedSize > maxOutputBytes) throw GameArchiveException("Unpacked ROM exceeds cache budget")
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

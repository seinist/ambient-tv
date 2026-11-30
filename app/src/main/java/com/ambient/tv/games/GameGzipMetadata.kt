package com.ambient.tv.games

import java.io.InputStream
import java.io.InterruptedIOException
import java.util.zip.CRC32

internal data class GzipMetadataPrefix(val prefix: ByteArray, val size: Long, val crc: Long?)

/** Never report a member's footer as the checksum of the entire decoded stream. */
internal fun readGzipMetadata(input: InputStream, prefixBytes: Int, hashLimit: Long): GzipMetadataPrefix {
    require(prefixBytes in 0..72 * 1024 && hashLimit in 0L..128L * 1024 * 1024)
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    val prefix = ByteArray(prefixBytes)
    val limit = maxOf(prefixBytes.toLong(), hashLimit)
    val buffer = ByteArray(minOf(64L * 1024, maxOf(1L, limit)).toInt())
    val crc = if (hashLimit > 0) CRC32() else null
    var size = 0L
    var complete = false
    while (size < limit) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val wanted = minOf(buffer.size.toLong(), limit - size).toInt()
        val count = input.read(buffer, 0, wanted)
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (count == -1) { complete = true; break }
        if (count !in 1..wanted) throw GameArchiveException("Invalid or stalled GZIP read")
        if (size < prefixBytes) buffer.copyInto(prefix, size.toInt(), 0, minOf(count, prefixBytes - size.toInt()))
        crc?.update(buffer, 0, count)
        size += count
    }
    if (!complete && crc != null && size <= hashLimit) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val next = input.read()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (next !in -1..255) throw GameArchiveException("Invalid GZIP EOF probe")
        complete = next == -1
    }
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    return GzipMetadataPrefix(prefix.copyOf(minOf(size, prefixBytes.toLong()).toInt()), size,
        crc?.value?.takeIf { complete && size in 1..hashLimit })
}

package com.ambient.tv.games

import java.io.InputStream
import java.util.zip.CRC32

internal data class GzipMetadataPrefix(val prefix: ByteArray, val size: Long, val crc: Long?)

/** Never report a member's footer as the checksum of the entire decoded stream. */
internal fun readGzipMetadata(input: InputStream, prefixBytes: Int, hashLimit: Long): GzipMetadataPrefix {
    require(prefixBytes in 0..72 * 1024 && hashLimit in 0L..128L * 1024 * 1024)
    checkGameMediaActive()
    val prefix = ByteArray(prefixBytes)
    val limit = maxOf(prefixBytes.toLong(), hashLimit)
    val buffer = ByteArray(minOf(64L * 1024, maxOf(1L, limit)).toInt())
    var crc = if (hashLimit > 0) CRC32() else null
    var size = 0L
    var complete = false
    while (size < limit) {
        val wanted = minOf(buffer.size.toLong(), limit - size).toInt()
        val count = gameMediaIo { input.read(buffer, 0, wanted) }
        if (count == -1) { complete = true; break }
        if (count !in 1..wanted) throw GameArchiveException("Invalid or stalled GZIP read")
        if (size < prefixBytes) buffer.copyInto(prefix, size.toInt(), 0, minOf(count, prefixBytes - size.toInt()))
        // Once beyond the hash budget no checksum can be published; stop hashing.
        if (count.toLong() > hashLimit - size) crc = null
        crc?.update(buffer, 0, count)
        size += count
    }
    if (!complete && crc != null && size <= hashLimit) {
        val next = gameMediaIo { input.read() }
        if (next !in -1..255) throw GameArchiveException("Invalid GZIP EOF probe")
        complete = next == -1
    }
    val actualPrefix = if (size >= prefixBytes) prefix else prefix.copyOf(size.toInt())
    val result = GzipMetadataPrefix(actualPrefix, size, crc?.value?.takeIf { complete && size in 1..hashLimit })
    checkGameMediaActive()
    return result
}

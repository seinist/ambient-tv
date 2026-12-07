package com.ambient.tv.romm

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Validate both HTTP and catalog lengths before allocating any download buffer. */
internal fun rommTransferLength(declared: Long, expected: Long?, maxBytes: Long): Long? {
    require(maxBytes >= 0L && (expected == null || expected > 0L))
    val known = declared.takeIf { it >= 0L }
    if (known != null && expected != null && known != expected)
        throw IOException("Download size differs from server metadata")
    val total = known ?: expected
    if (total != null && total !in 1L..maxBytes)
        throw IOException("Empty download or file exceeds available space")
    return total
}

/** Copy one complete transfer without publishing oversized, stalled or truncated input. */
internal fun copyRommDownload(
    input: InputStream, output: OutputStream, total: Long?, maxBytes: Long,
    checkActive: () -> Unit, onProgress: (Float?) -> Unit,
): Long {
    require(maxBytes >= 0L && (total == null || total in 1L..maxBytes))
    val buffer = ByteArray(minOf(256L * 1024, maxOf(1L, total ?: maxBytes)).toInt())
    var written = 0L
    var reported = -1
    while (true) {
        checkActive()
        val remaining = minOf(maxBytes - written, total?.minus(written) ?: Long.MAX_VALUE)
        // Probe one byte at the boundary, but never write beyond the verified budget.
        val requested = minOf(buffer.size.toLong(), maxOf(1L, remaining)).toInt()
        val count = input.read(buffer, 0, requested)
        checkActive()
        if (count == -1) break
        if (count !in 1..requested) throw IOException("Invalid or stalled download read")
        if (count.toLong() > remaining) throw IOException("File exceeds declared size or available space")
        output.write(buffer, 0, count)
        written += count
        if (total != null) {
            val percent = (written.toDouble() / total * 100).toInt()
            if (percent != reported) {
                reported = percent
                onProgress((written.toDouble() / total).toFloat().coerceIn(0f, 1f))
            }
        } else if (reported == -1) {
            reported = 0
            onProgress(null)
        }
    }
    checkActive()
    if (written == 0L) throw IOException("Empty download")
    if (total != null && written != total) throw IOException("Incomplete download")
    return written
}

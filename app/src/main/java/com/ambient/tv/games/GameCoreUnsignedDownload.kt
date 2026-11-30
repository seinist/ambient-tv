package com.ambient.tv.games

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Bound unsigned Buildbot transfers even without Content-Length; never spin on a stalled stream. */
internal fun copyUnsignedCoreArchive(
    input: InputStream,
    output: OutputStream,
    maxBytes: Long,
    length: Long?,
    onProgress: (Float?) -> Unit,
    checkActive: () -> Unit = {},
) {
    checkActive()
    if (maxBytes <= 0 || (length != null && length !in 1..maxBytes))
        throw IOException("Core archive exceeds download limit or is empty")
    val limit = length ?: maxBytes
    val buffer = ByteArray(minOf(256L * 1024, limit).toInt())
    var count = 0L
    while (true) {
        checkActive()
        // Probe one byte at the boundary, but never write data past the budget.
        val requested = if (count == limit) 1 else minOf(buffer.size.toLong(), limit - count).toInt()
        val n = input.read(buffer, 0, requested)
        checkActive()
        if (n == -1) break
        if (n <= 0 || n > requested) throw IOException("Invalid core archive stream read")
        if (count == limit) throw IOException("Core archive exceeds download limit or advertised size")
        output.write(buffer, 0, n)
        count += n
        checkActive()
        onProgress(length?.let { (count.toDouble() / it).toFloat() })
        checkActive()
    }
    if (count == 0L || (length != null && count != length))
        throw IOException("Incomplete core archive")
    checkActive()
}

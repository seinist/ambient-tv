package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream

/** Copy a snapshot of a seekable ROM without reading past a known end or storage budget. */
internal fun copyGameMedia(
    media: SeekableMedia, expectedSize: Long, maxBytes: Long, exactSize: Boolean,
    output: OutputStream, checkActive: () -> Unit, onProgress: (Float?) -> Unit,
): Long {
    require(maxBytes >= 0L)
    fun ensureActive() {
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }
    ensureActive()
    val sourceSize = media.size
    ensureActive()
    if (exactSize && (expectedSize < 0 || (sourceSize >= 0 && sourceSize != expectedSize)))
        throw IOException("Engine content changed while copying; rescan the source")
    if (!exactSize && expectedSize > 0 && sourceSize > 0 && expectedSize != sourceSize)
        throw IOException("ROM size changed while copying; rescan the source")
    val total = if (exactSize) expectedSize else sourceSize.takeIf { it > 0 } ?: expectedSize.takeIf { it > 0 }
    if (total != null && total > maxBytes) throw IOException("ROM copy exceeds available storage or cache budget")
    val buffer = ByteArray(minOf(1024L * 1024, maxOf(1L, minOf(maxBytes, total ?: maxBytes))).toInt())
    var position = 0L
    while (total == null || position < total) {
        ensureActive()
        val remaining = minOf(maxBytes - position, total?.minus(position) ?: Long.MAX_VALUE)
        // For an unknown size, distinguish an exact-budget EOF from an oversized file.
        val requested = minOf(buffer.size.toLong(), maxOf(1L, remaining)).toInt()
        val count = media.read(position, buffer, requested)
        ensureActive()
        if (count == -1) {
            if (total != null) throw IOException("Incomplete ROM copy")
            break
        }
        if (count !in 1..requested) throw IOException("Invalid or stalled ROM read")
        if (count.toLong() > remaining) throw IOException("ROM copy exceeds available storage or cache budget")
        output.write(buffer, 0, count)
        position += count
        ensureActive()
        onProgress(total?.takeIf { it > 0 }?.let { (position.toDouble() / it).toFloat().coerceIn(0f, 1f) })
    }
    ensureActive()
    // Exact engine copies also probe EOF when the opened handle reports a known size:
    // the length may be a snapshot and the underlying file may have grown.
    if (total != null && (exactSize || sourceSize <= 0L)) {
        val eof = media.read(position, buffer, 1)
        ensureActive()
        if (eof != -1)
            throw IOException("ROM size changed while copying; rescan the source")
    }
    // Some backends only learn the size at EOF. Retain the unknown-size contract,
    // but never accept a contradictory observed length or a lost known length.
    // This is a second size observation, not an extra payload/network EOF read.
    val finalSize = media.size
    ensureActive()
    if ((sourceSize > 0L || (exactSize && sourceSize == 0L)) && finalSize != sourceSize ||
        finalSize > 0L && finalSize != position)
        throw IOException("ROM size changed while copying; rescan the source")
    if (!exactSize && position == 0L) throw IOException("Empty ROM copy")
    return position
}

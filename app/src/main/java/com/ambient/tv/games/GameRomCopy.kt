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
    val sourceSize = media.size
    if (exactSize && (expectedSize < 0 || (sourceSize >= 0 && sourceSize != expectedSize)))
        throw IOException("Engine content changed while copying; rescan the source")
    if (!exactSize && expectedSize > 0 && sourceSize > 0 && expectedSize != sourceSize)
        throw IOException("ROM size changed while copying; rescan the source")
    val total = if (exactSize) expectedSize else sourceSize.takeIf { it > 0 } ?: expectedSize.takeIf { it > 0 }
    if (total != null && total > maxBytes) throw IOException("ROM copy exceeds available storage or cache budget")
    val buffer = ByteArray(minOf(1024L * 1024, maxOf(1L, minOf(maxBytes, total ?: maxBytes))).toInt())
    var position = 0L
    while (total == null || position < total) {
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val remaining = minOf(maxBytes - position, total?.minus(position) ?: Long.MAX_VALUE)
        // For an unknown size, distinguish an exact-budget EOF from an oversized file.
        val requested = minOf(buffer.size.toLong(), maxOf(1L, remaining)).toInt()
        val count = media.read(position, buffer, requested)
        if (count == -1) {
            if (total != null) throw IOException("Incomplete ROM copy")
            break
        }
        if (count !in 1..requested) throw IOException("Invalid or stalled ROM read")
        if (count.toLong() > remaining) throw IOException("ROM copy exceeds available storage or cache budget")
        output.write(buffer, 0, count)
        position += count
        onProgress(total?.takeIf { it > 0 }?.let { (position.toDouble() / it).toFloat().coerceIn(0f, 1f) })
    }
    checkActive()
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    // A listing may supply a stale length when the opened source cannot report its own.
    // Verify EOF when the copy stopped at that unverified length, without writing excess bytes.
    if (total != null && (sourceSize < 0L || (!exactSize && sourceSize == 0L))) {
        if (media.read(position, buffer, 1) != -1)
            throw IOException("ROM size changed while copying; rescan the source")
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }
    if (!exactSize && position == 0L) throw IOException("Empty ROM copy")
    return position
}

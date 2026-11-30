package com.ambient.tv.data.files

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException

/** Read a small descriptor/config in full, never silently accepting a truncated or oversized file. */
internal fun readBoundedFile(media: SeekableMedia, maxBytes: Int): ByteArray {
    require(maxBytes >= 0)
    val size = media.size
    if (size > maxBytes.toLong()) throw IOException("File too large")
    val known = size.takeIf { it > 0L }
    val limit = known ?: maxBytes.toLong()
    val buffer = ByteArray(minOf(8192L, maxOf(1L, limit)).toInt())
    val output = ByteArrayOutputStream(minOf(8192L, limit).toInt())
    var position = 0L
    while (known == null || position < known) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val remaining = limit - position
        // At the budget boundary, an unknown-size source must prove EOF.
        val requested = minOf(buffer.size.toLong(), maxOf(1L, remaining)).toInt()
        val count = media.read(position, buffer, requested)
        if (count == -1) {
            if (known != null) throw IOException("Incomplete text file")
            break
        }
        if (count !in 1..requested) throw IOException("Invalid or stalled file read")
        if (count.toLong() > remaining) throw IOException("File too large")
        output.write(buffer, 0, count)
        position += count
    }
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    return output.toByteArray()
}

package com.ambient.tv.data.files

import java.io.IOException
import java.io.InterruptedIOException

private const val READ_BLOCK_BYTES = 8192

private fun checkBoundedFileInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Bounded file read interrupted")
}

/** Read a small descriptor/config in full, never silently accepting a truncated or oversized file. */
internal fun readBoundedFile(media: SeekableMedia, maxBytes: Int): ByteArray {
    require(maxBytes >= 0)
    checkBoundedFileInterrupted()
    val size = media.size
    checkBoundedFileInterrupted()
    if (size > maxBytes.toLong()) throw IOException("File too large")
    val known = size.takeIf { it > 0L }
    val limit = known?.toInt() ?: maxBytes
    val scratch = ByteArray(minOf(READ_BLOCK_BYTES, maxOf(1, limit)))
    // Allocate retained blocks only after positive reads. Short reads fill the same
    // block rather than creating one object per backend call or doubling a buffer.
    val blocks = ArrayList<ByteArray>()
    var used = 0
    var position = 0
    while (known == null || position < limit) {
        checkBoundedFileInterrupted()
        val remaining = limit - position
        val requested = minOf(scratch.size, maxOf(1, remaining))
        val count = media.read(position.toLong(), scratch, requested)
        checkBoundedFileInterrupted()
        if (count == -1) {
            if (known != null) throw IOException("Incomplete text file")
            break
        }
        if (count !in 1..requested) throw IOException("Invalid or stalled file read")
        if (count > remaining) throw IOException("File too large")
        var consumed = 0
        while (consumed < count) {
            checkBoundedFileInterrupted()
            if (blocks.isEmpty() || used == blocks.last().size) {
                blocks.add(ByteArray(minOf(READ_BLOCK_BYTES, limit - position - consumed)))
                used = 0
            }
            val block = blocks.last()
            val n = minOf(block.size - used, count - consumed)
            scratch.copyInto(block, used, consumed, consumed + n)
            used += n
            consumed += n
        }
        position += count
    }
    checkBoundedFileInterrupted()
    val finalSize = media.size
    checkBoundedFileInterrupted()
    if ((known != null && finalSize != known) ||
        (known == null && finalSize > 0 && finalSize != position.toLong()))
        throw IOException("Text file changed while reading")

    if (blocks.isEmpty()) return ByteArray(0)
    if (blocks.size == 1 && used == blocks[0].size) return blocks[0]
    val result = ByteArray(position)
    var offset = 0
    for (index in blocks.indices) {
        checkBoundedFileInterrupted()
        val block = blocks[index]
        val n = if (index == blocks.lastIndex) used else block.size
        block.copyInto(result, offset, 0, n)
        offset += n
    }
    checkBoundedFileInterrupted()
    return result
}

/** Decode only after the backend has closed successfully and cancellation was rechecked. */
internal fun readBoundedText(maxBytes: Int, open: () -> SeekableMedia, decode: (ByteArray) -> String): String {
    require(maxBytes >= 0)
    checkBoundedFileInterrupted()
    val bytes = open().use { media ->
        readBoundedFile(media, maxBytes)
    }
    checkBoundedFileInterrupted()
    val text = decode(bytes)
    checkBoundedFileInterrupted()
    return text
}

package com.ambient.tv.data.files

import java.io.IOException
import java.io.InterruptedIOException
import java.nio.channels.ClosedByInterruptException

private const val READ_BLOCK_BYTES = 8192

private fun checkBoundedFileInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Bounded file read interrupted")
}

/** Some backends throw ordinary IO errors when cancellation interrupts their transport. */
private inline fun <T> boundedFileIo(block: () -> T): T {
    checkBoundedFileInterrupted()
    val result = try { block() } catch (failure: IOException) {
        if (Thread.currentThread().isInterrupted &&
            failure !is InterruptedIOException && failure !is ClosedByInterruptException)
            throw InterruptedIOException("Bounded file read interrupted").apply { initCause(failure) }
        throw failure
    }
    checkBoundedFileInterrupted()
    return result
}

/** Read a small descriptor/config in full, never silently accepting a truncated or oversized file. */
internal fun readBoundedFile(media: SeekableMedia, maxBytes: Int): ByteArray {
    require(maxBytes >= 0)
    val size = boundedFileIo { media.size }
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
        val count = boundedFileIo { media.read(position.toLong(), scratch, requested) }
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
    val finalSize = boundedFileIo { media.size }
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
    val bytes = readBoundedBytes(maxBytes, open)
    return boundedFileIo { decode(bytes) }
}

internal fun readBoundedBytes(maxBytes: Int, open: () -> SeekableMedia): ByteArray {
    require(maxBytes >= 0)
    checkBoundedFileInterrupted()
    // Keep ownership inside the checked block: if open returns a handle while setting
    // the interrupt flag, use still closes it before cancellation is propagated.
    return boundedFileIo {
        open().use { media -> readBoundedFile(media, maxBytes) }
    }
}

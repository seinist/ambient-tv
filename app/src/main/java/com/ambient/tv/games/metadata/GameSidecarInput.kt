package com.ambient.tv.games.metadata

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** Sequential view of a bounded seekable sidecar. The enclosing source lease owns the media. */
internal class GameSidecarInput(
    private val size: Long,
    private val checkActive: () -> Unit,
    private val readAt: (Long, ByteArray, Int) -> Int,
) : InputStream() {
    private var position = 0L
    private val one = ByteArray(1)
    private var scratch: ByteArray? = null

    init { if (size < 0) throw IOException("Unknown metadata file size") }

    private fun ensureActive() {
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Metadata read interrupted")
    }

    override fun read(): Int = if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 255

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        ensureActive()
        if (length == 0) return 0
        if (position == size) return -1
        var count = minOf(length.toLong(), size - position).toInt()
        val target = if (offset == 0) buffer else {
            // SeekableMedia reads into index zero. Bound and reuse the copy buffer,
            // rather than allocating a new array on each nonzero-offset read.
            count = minOf(count, 32 * 1024)
            val existing = scratch
            if (existing != null && existing.size >= count) existing
            else ByteArray(count).also { scratch = it }
        }
        val read = readAt(position, target, count)
        ensureActive()
        if (read !in 1..count) throw IOException("Incomplete or invalid metadata file read")
        if (offset != 0) target.copyInto(buffer, offset, 0, read)
        position += read
        return read
    }
}

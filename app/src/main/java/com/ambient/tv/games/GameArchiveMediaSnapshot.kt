package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.InterruptedIOException

internal fun checkArchiveReadInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
}

/**
 * Bind all reads of one archive reader to its initially observed length.
 * A remote size change is not EOF, and a read that sets the interrupt flag
 * must not publish bytes or advance the caller's cursor.
 *
 * This is an observed length contract, not an atomic content snapshot:
 * a same-length replacement or a backend returning cached size is not detectable here.
 */
internal class GameArchiveMediaSnapshot(private val media: SeekableMedia) {
    private val initialSize = observeSize()

    private fun observeSize(): Long {
        checkArchiveReadInterrupted()
        val size = media.size
        checkArchiveReadInterrupted()
        if (size < 0L) throw GameArchiveException("Invalid archive source length")
        return size
    }

    fun checkedSize(): Long {
        val size = observeSize()
        if (size != initialSize) throw GameArchiveException("Archive source length changed")
        return size
    }

    fun read(position: Long, buffer: ByteArray, count: Int, allowShortFailure: Boolean = false): Int {
        require(position >= 0L && count in 1..buffer.size)
        val size = checkedSize()
        if (position > size || count.toLong() > size - position)
            throw GameArchiveException("Archive read exceeds source length")
        val got = media.read(position, buffer, count)
        checkedSize() // includes cancellation, even for EOF, zero or malformed counts
        if (!allowShortFailure && got !in 1..count)
            throw GameArchiveException("Archive source ended early or returned an invalid read length")
        return got
    }
}

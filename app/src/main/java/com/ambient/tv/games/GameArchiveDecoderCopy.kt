package com.ambient.tv.games

import java.io.InterruptedIOException

/** Check cancellation even when the decoder reports EOF or a malformed count. */
internal inline fun copyGameArchiveDecodedEntry(
    archiveName: String,
    buffer: ByteArray,
    read: (ByteArray) -> Int,
    write: (ByteArray, Int) -> Unit,
) {
    require(buffer.isNotEmpty())
    while (true) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val count = read(buffer)
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (count == -1) return
        if (count !in 1..buffer.size)
            throw GameArchiveException("$archiveName: invalid or stalled archive read")
        write(buffer, count)
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }
}

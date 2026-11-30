package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CancellationException

/** Do not mistake an ordinary network timeout for a user cancellation, even through IO wrappers. */
internal fun rethrowDirectGameCancellation(error: Exception) {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var cause: Throwable? = error
    while (cause != null && seen.add(cause)) {
        when (cause) {
            is CancellationException -> throw cause
            is InterruptedException -> {
                Thread.currentThread().interrupt()
                throw cause
            }
            is ClosedByInterruptException -> {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Direct game launch interrupted").apply { initCause(cause) }
            }
            is InterruptedIOException -> if (cause !is SocketTimeoutException) throw cause
        }
        cause = cause.cause
    }
    if (Thread.currentThread().isInterrupted)
        throw InterruptedIOException("Direct game launch interrupted").apply { initCause(error) }
}

/** Read the complete authoritative signature; never classify a truncated network read. */
internal fun readGameLaunchHeader(media: SeekableMedia, name: String, checkActive: () -> Unit = {}): ByteArray {
    fun ensureActive() {
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }
    ensureActive()
    val minimum = if (GameSystems.extension(name) == "iso") 32 else 4
    val size = media.size
    ensureActive()
    if (size < minimum) throw IOException("Game classification header is truncated")
    val expected = minOf(size, 32L).toInt()
    val header = ByteArray(expected)
    val scratch = ByteArray(expected)
    var offset = 0
    while (offset < expected) {
        ensureActive()
        val wanted = expected - offset
        val count = media.read(offset.toLong(), scratch, wanted)
        ensureActive()
        if (count !in 1..wanted) throw IOException("Cannot read complete game classification header")
        scratch.copyInto(header, offset, 0, count)
        offset += count
    }
    ensureActive()
    val finalSize = media.size
    ensureActive()
    if (finalSize != size) throw IOException("Game classification source size changed")
    return header
}

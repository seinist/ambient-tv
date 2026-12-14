package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CancellationException

/** Do not mistake ordinary timeouts for cancellation, including wrapped/suppressed IO failures. */
internal fun rethrowDirectGameCancellation(error: Exception) {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val pending = ArrayDeque<Throwable>().apply { add(error) }
    while (pending.isNotEmpty()) {
        val cause = pending.removeFirst()
        if (!seen.add(cause)) continue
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
        // A use/close failure may be suppressed by an ordinary primary IO exception.
        // Prefer the causal chain, but do not lose a real cancellation in cleanup.
        cause.suppressed.forEach(pending::addLast)
        cause.cause?.let(pending::addFirst)
    }
    if (Thread.currentThread().isInterrupted)
        throw InterruptedIOException("Direct game launch interrupted").apply { initCause(error) }
}

/** Common checked media IO; inline on successful hot paths, inspect wrapped errors only on failure. */
internal inline fun checkGameMediaActive(checkActive: () -> Unit = {}) {
    checkActive()
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Game media read interrupted")
}

internal inline fun <T> gameMediaIo(checkActive: () -> Unit = {}, block: () -> T): T {
    checkGameMediaActive(checkActive)
    val result = try { block() } catch (failure: Exception) {
        rethrowDirectGameCancellation(failure)
        checkGameMediaActive(checkActive)
        throw failure
    }
    checkGameMediaActive(checkActive)
    return result
}

/** Read the complete authoritative signature; never classify a truncated network read. */
internal fun readGameLaunchHeader(media: SeekableMedia, name: String, checkActive: () -> Unit = {}): ByteArray {
    val minimum = if (GameSystems.extension(name) == "iso") 32 else 4
    val size = gameMediaIo(checkActive) { media.size }
    if (size < minimum) throw IOException("Game classification header is truncated")
    val expected = minOf(size, 32L).toInt()
    val header = ByteArray(expected)
    val scratch = ByteArray(expected)
    var offset = 0
    while (offset < expected) {
        val wanted = expected - offset
        val count = gameMediaIo(checkActive) { media.read(offset.toLong(), scratch, wanted) }
        if (count !in 1..wanted) throw IOException("Cannot read complete game classification header")
        scratch.copyInto(header, offset, 0, count)
        offset += count
    }
    if (gameMediaIo(checkActive) { media.size } != size) throw IOException("Game classification source size changed")
    return header
}

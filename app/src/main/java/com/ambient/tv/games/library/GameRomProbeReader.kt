package com.ambient.tv.games.library

import com.ambient.tv.data.files.SeekableMedia
import com.ambient.tv.games.gameMediaIo
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/** Catalog workers must see cancellation, not cache it as an unsuccessful ROM probe. */
internal inline fun <T> gameCatalogIo(block: () -> T): T = try {
    gameMediaIo(block = block)
} catch (failure: InterruptedIOException) {
    if (failure is SocketTimeoutException && !Thread.currentThread().isInterrupted) throw failure
    Thread.currentThread().interrupt()
    throw InterruptedException("ROM catalog IO interrupted").apply { initCause(failure) }
}

internal fun requireRomProbeSize(media: SeekableMedia, expectedSize: Long) {
    require(expectedSize > 0)
    if (gameCatalogIo { media.size } != expectedSize) throw IOException("ROM size changed during identification")
}

/** A window outside the known image is an absent header, not a transport failure.
 * Positive short reads within the image must complete before the parser sees any bytes. */
internal fun readRomProbeWindow(media: SeekableMedia, size: Long, offset: Long, count: Int): ByteArray? {
    gameCatalogIo { Unit }
    if (offset < 0 || count !in 1..64 * 1024 || size < count || offset > size - count) return null
    val result = ByteArray(count)
    val first = gameCatalogIo { media.read(offset, result, count) }
    if (first !in 1..count) throw IOException("ROM header read truncated")
    if (first == count) return result
    // Normal reads allocate no second array. A short-read backend gets one bounded scratch.
    val scratch = ByteArray(minOf(8192, count - first))
    var copied = first
    while (copied < count) {
        val wanted = minOf(scratch.size, count - copied)
        val n = gameCatalogIo { media.read(offset + copied, scratch, wanted) }
        if (n !in 1..wanted) throw IOException("ROM header read truncated")
        scratch.copyInto(result, copied, 0, n)
        copied += n
    }
    gameCatalogIo { Unit }
    return result
}

/** Preserve the parser's format fallback, but do not turn an actual backend failure into a
 * successful negative identification. The caller chooses whether ordinary IO may fall back. */
internal fun readRomProbeTitle(
    media: SeekableMedia, expectedSize: Long, systemId: String, filename: String,
): String? {
    requireRomProbeSize(media, expectedSize)
    var readFailure: Exception? = null
    val title = GameRomTitles.extract(systemId, filename) { offset, count ->
        readFailure?.let { throw it }
        try {
            readRomProbeWindow(media, expectedSize, offset, count)
        } catch (failure: Exception) {
            readFailure = failure
            throw failure
        }
    }
    readFailure?.let { throw it }
    requireRomProbeSize(media, expectedSize)
    return title
}

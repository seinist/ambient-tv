package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.InterruptedIOException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.CancellationException

internal fun checkArchiveReadInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
}

/**
 * Bind all reads of one archive reader to its initially observed length.
 * A remote size change or invalid strict read is not EOF, and a read that sets
 * the interrupt flag must not publish bytes or advance the caller's cursor.
 * Remember observed contract failures even if a decoder catches them.
 *
 * This is an observed length contract, not an atomic content snapshot:
 * a same-length replacement or a backend returning cached size is not detectable here.
 */
internal class GameArchiveMediaSnapshot(private val media: SeekableMedia) {
    private var invalidation: String? = null
    private var interrupted = false
    private var cancelled = false
    private val initialSize = observe { media.size }.also {
        if (it < 0L) throw GameArchiveException("Invalid archive source length")
    }

    fun checkActive() {
        if (Thread.currentThread().isInterrupted) interrupted = true
        if (interrupted) throw InterruptedIOException("Archive read interrupted")
        if (cancelled) throw CancellationException("Archive read cancelled")
    }

    private fun invalidate(message: String): Nothing {
        invalidation = message
        throw GameArchiveException(message)
    }

    private inline fun <T> observe(block: () -> T): T {
        checkActive()
        val result = try {
            block()
        } catch (error: CancellationException) {
            cancelled = true
            throw error
        } catch (error: InterruptedException) {
            interrupted = true
            Thread.currentThread().interrupt()
            throw error
        } catch (error: ClosedByInterruptException) {
            interrupted = true
            throw InterruptedIOException("Archive read interrupted").apply { initCause(error) }
        } catch (error: Exception) {
            // Ordinary timeouts remain recoverable, but wrapped/suppressed cancellation
            // must survive decoder fallback and clearing of the thread interrupt flag.
            try {
                rethrowDirectGameCancellation(error)
            } catch (cancel: CancellationException) {
                cancelled = true
                throw cancel
            } catch (interrupt: InterruptedException) {
                interrupted = true
                throw interrupt
            } catch (interrupt: InterruptedIOException) {
                interrupted = true
                throw interrupt
            }
            throw error
        }
        checkActive()
        return result
    }

    fun checkedSize(): Long {
        checkActive()
        invalidation?.let { throw GameArchiveException(it) }
        return verifyObservedSize()
    }

    private fun verifyObservedSize(): Long {
        val size = observe { media.size }
        if (size != initialSize) invalidate("Archive source length changed")
        return size
    }

    fun read(position: Long, buffer: ByteArray, count: Int, allowShortFailure: Boolean = false): Int {
        require(position >= 0L && count in 1..buffer.size)
        val size = checkedSize()
        if (position > size || count.toLong() > size - position)
            throw GameArchiveException("Archive read exceeds source length")
        val got = observe { media.read(position, buffer, count) }
        // Record the violation before the second backend size call, which may itself
        // fail with a recoverable timeout. Cancellation and changed size still win.
        if (!allowShortFailure && got !in 1..count)
            invalidation = "Archive source ended early or returned an invalid read length"
        verifyObservedSize()
        invalidation?.let { throw GameArchiveException(it) }
        return got
    }
}

/** A decoder may catch a read failure or buffer its final bytes. Check the same
 * source after closing the container before accepting its probe result. */
internal fun <T> withArchiveMediaSnapshot(media: SeekableMedia, block: (GameArchiveMediaSnapshot) -> T): T {
    val source = GameArchiveMediaSnapshot(media)
    val result = try {
        block(source)
    } catch (failure: Exception) {
        rethrowDirectGameCancellation(failure)
        // The decoder may replace a previously observed cancellation with a generic error.
        source.checkActive()
        throw failure
    }
    source.checkedSize()
    return result
}

/** Optional metadata may fail, but never convert cancellation into an absent result. */
internal inline fun <T> gameArchiveProbeOrNull(block: () -> T): T? {
    checkArchiveReadInterrupted()
    return try {
        block().also { checkArchiveReadInterrupted() }
    } catch (failure: Exception) {
        rethrowDirectGameCancellation(failure)
        null
    }
}

package com.ambient.tv.games

import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** A builder owns the mount until every proxy has been registered. Native FD release owns each lease. */
internal class GameDirectMountLifetime(private val shutdown: () -> Unit) : Closeable {
    private var references = 1
    private var builderClosed = false

    @Synchronized
    fun retain(): Closeable {
        check(!builderClosed && references < Int.MAX_VALUE)
        references++
        return GameDirectCloseOnce { release() }
    }

    override fun close() {
        synchronized(this) {
            if (builderClosed) return
            builderClosed = true
        }
        release()
    }

    private fun release() {
        val last = synchronized(this) {
            check(references > 0)
            --references == 0
        }
        if (last) shutdown()
    }
}

/** Android may report release after a failed open; the media and mount lease must close once. */
internal class GameDirectCloseOnce(private val action: () -> Unit) : Closeable {
    private val closed = AtomicBoolean()
    override fun close() { if (closed.compareAndSet(false, true)) action() }
}

/** Check both cancellation channels at each acquisition boundary. */
internal fun checkGameDirectOpenActive(checkActive: () -> Unit) {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    checkActive()
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
}

/** Preserve cancellation rather than misclassifying it as a non-seekable source. */
internal fun throwGameDirectOpenFailure(message: String, error: Throwable): Nothing {
    when (error) {
        is CancellationException -> throw error
        is SocketTimeoutException -> if (!Thread.currentThread().isInterrupted) throw error
        is InterruptedIOException -> throw error
        is ClosedByInterruptException -> throw InterruptedIOException().apply { initCause(error) }
        !is Exception -> throw error
    }
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException().apply { initCause(error) }
    throw IOException(message, error)
}

/** Cleanup may itself consume an interrupt; keep the already observed cancellation visible. */
internal inline fun cleanupGameDirectPreservingInterrupt(cleanup: () -> Unit) {
    val interrupted = Thread.currentThread().isInterrupted
    try { cleanup() } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
}

package com.ambient.tv.games.metadata

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** Enforce the XML byte budget and cancellation even while the parser refills its buffer. */
internal class GameGamelistInput(
    private val source: InputStream,
    private val maxBytes: Long,
    private val checkActive: () -> Unit,
) : InputStream() {
    private var bytes = 0L
    private var exceeded = false

    init { require(maxBytes > 0) }

    fun ensureActive() {
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Game metadata XML import interrupted")
        if (exceeded) throw IOException("Game metadata XML exceeds 8 MiB")
    }

    private fun account(count: Int) {
        if (count.toLong() > maxBytes - bytes) {
            exceeded = true
            throw IOException("Game metadata XML exceeds 8 MiB")
        }
        bytes += count
    }

    override fun read(): Int {
        ensureActive()
        val value = source.read()
        ensureActive()
        if (value !in -1..255) throw IOException("Invalid game metadata XML input byte")
        if (value != -1) account(1)
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        require(offset >= 0 && length >= 0 && offset <= buffer.size - length)
        ensureActive()
        if (length == 0) return 0
        // Read at most one byte past the budget to distinguish exact EOF from overflow.
        // Compare first, so even a Long.MAX_VALUE budget cannot overflow on +1.
        val remaining = maxBytes - bytes
        val requested = if (remaining < length.toLong()) (remaining + 1).toInt() else length
        val count = source.read(buffer, offset, requested)
        ensureActive()
        if (count == -1) return -1
        if (count !in 1..requested) throw IOException("Invalid game metadata XML input read length")
        account(count)
        return count
    }

    override fun close() = source.close()
}

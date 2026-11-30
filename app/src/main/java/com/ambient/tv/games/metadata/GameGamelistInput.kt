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

    init { require(maxBytes > 0) }

    fun ensureActive() {
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Game metadata XML import interrupted")
    }

    private fun account(count: Int) {
        if (count.toLong() > maxBytes - bytes) throw IOException("Game metadata XML exceeds 8 MiB")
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
        val count = source.read(buffer, offset, length)
        ensureActive()
        if (count == -1) return -1
        if (count !in 1..length) throw IOException("Invalid game metadata XML input read length")
        account(count)
        return count
    }

    override fun close() = source.close()
}

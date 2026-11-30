package com.ambient.tv.games

import java.io.InterruptedIOException

/** Check the entire archive's declared layout and size before any payload is written. */
internal class GameArchivePreflight(private val maxEntries: Int, private val maxBytes: Long) {
    private val paths = GameArchivePathIndex()
    private var entries = 0
    private var declaredBytes = 0L

    init { require(maxEntries > 0 && maxBytes > 0L) }

    fun entry(name: String, size: Long, regular: Boolean) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (entries >= maxEntries) throw GameArchiveException("Too many archive entries")
        if (regular) {
            if (size < -1L || size > maxBytes - declaredBytes)
                throw GameArchiveException("Archive declared size exceeds budget: $name")
            paths.add(name)
            if (size >= 0L) declaredBytes += size
        }
        entries++
    }
}

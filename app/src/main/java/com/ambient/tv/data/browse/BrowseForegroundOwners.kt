package com.ambient.tv.data.browse

import java.io.Closeable

/**
 * Each STARTED browse Activity owns a distinct lease. No Activity instance is retained,
 * and closing an old lease twice cannot release a replacement Activity's lease.
 */
internal class BrowseForegroundOwners(private val onActive: (Boolean) -> Unit) {
    private val lock = Any()
    private val tokens = HashSet<Any>()

    fun acquire(): Closeable {
        val token = Any()
        synchronized(lock) {
            tokens.add(token)
            if (tokens.size == 1) onActive(true)
        }
        return Closeable {
            synchronized(lock) {
                if (tokens.remove(token) && tokens.isEmpty()) onActive(false)
            }
        }
    }
}

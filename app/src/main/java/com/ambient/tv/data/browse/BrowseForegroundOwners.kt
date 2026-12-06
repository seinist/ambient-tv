package com.ambient.tv.data.browse

import java.io.Closeable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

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

/** A process's first-frame hold follows the owning launcher leases, not redirects. */
internal class BrowseStartupUiAdmission {
    private val firstUiFrame = MutableStateFlow(false)
    @Volatile private var owned = false
    val pending: Boolean get() = owned && !firstUiFrame.value

    fun onActive(active: Boolean) { owned = active }

    fun onFirstUiFrame(): Boolean = firstUiFrame.compareAndSet(false, true)

    suspend fun awaitFirstUiFrame() { firstUiFrame.first { it } }
}

package com.ambient.tv.data.repository

import com.ambient.tv.ui.performance.MemoryReclaimRegistry
import com.ambient.tv.ui.performance.ProcessMemoryReclaim
import com.ambient.tv.ui.performance.ReclaimPressure

/**
 * Freshness hints only, never media items or linked versions. Dropping a marker
 * causes normal canonical discovery on the next explicit detail request.
 * Keep a bounded LRU for long-running processes and detach hints on severe pressure.
 */
internal class CanonicalResolutionFreshness(
    private val maxEntries: Int = 8192,
    private val nowMs: () -> Long = System::currentTimeMillis,
    memory: MemoryReclaimRegistry = ProcessMemoryReclaim.registry,
) {
    init { require(maxEntries > 0) }

    @Volatile private var markers = LinkedHashMap<String, Long>(16, .75f, true)

    init {
        memory.register(this) { owner, pressure ->
            if (pressure == ReclaimPressure.CRITICAL) owner.clear()
        }
    }

    fun clear() { markers = LinkedHashMap(16, .75f, true) }

    fun isFresh(key: String, maxAgeMs: Long): Boolean {
        val current = markers
        return synchronized(current) {
            val timestamp = current[key] ?: return@synchronized false
            val age = nowMs() - timestamp
            if (age in 0..maxAgeMs) true
            else {
                current.remove(key)
                false
            }
        }
    }

    fun mark(key: String) {
        val current = markers
        synchronized(current) {
            current[key] = nowMs()
            if (current.size > maxEntries) {
                val iterator = current.entries.iterator()
                val _ = iterator.next()
                iterator.remove()
            }
        }
    }

    fun remove(key: String) {
        val current = markers
        synchronized(current) { current.remove(key) }
    }
}

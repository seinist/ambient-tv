package com.ambient.tv.ui.player.backend

import java.io.File
import com.ambient.tv.ui.performance.MemoryReclaimRegistry
import com.ambient.tv.ui.performance.ProcessMemoryReclaim
import com.ambient.tv.ui.performance.ReclaimPressure

/** Per-player CPU-only LRU of validated immutable bundled shader variants. */
internal class MpvPreparedShaderCache<K>(
    private val maxChars: Int = 2 * 1024 * 1024,
    private val maxEntries: Int = 16,
    memory: MemoryReclaimRegistry = ProcessMemoryReclaim.registry,
) {
    init { require(maxChars >= 0 && maxEntries >= 0) }

    private class State<K> {
        val sources = LinkedHashMap<K, String>(16, 0.75f, true)
        var retainedChars = 0
    }

    @Volatile private var state = State<K>()

    init {
        memory.register(this) { owner, pressure ->
            if (pressure == ReclaimPressure.CRITICAL) owner.state = State()
        }
    }

    @Synchronized
    fun materialize(key: K, file: File, prepare: () -> String, valid: (String) -> Boolean): File {
        // Detach cached CPU strings without waiting for disk IO. The synchronized
        // materializer remains serialized and only publishes into its captured state.
        val current = state
        val sources = current.sources
        val cached = sources[key]
        if (cached != null) return installValidatedMpvShaderSource(file, cached)
        val source = prepare()
        // Neither failed validation nor failed disk publication admits a cache entry.
        val published = installMpvShaderSource(file, source, valid)
        if (maxEntries == 0 || source.length > maxChars) return published
        while (sources.isNotEmpty() && (sources.size >= maxEntries || source.length > maxChars - current.retainedChars)) {
            val iterator = sources.entries.iterator()
            current.retainedChars -= iterator.next().value.length
            iterator.remove()
        }
        sources[key] = source
        current.retainedChars += source.length
        return published
    }
}

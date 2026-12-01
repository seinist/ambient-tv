package com.ambient.tv.ui.player.backend

import java.io.File

/** Per-player CPU-only LRU of validated immutable bundled shader variants. */
internal class MpvPreparedShaderCache<K>(
    private val maxChars: Int = 2 * 1024 * 1024,
    private val maxEntries: Int = 16,
) {
    init { require(maxChars >= 0 && maxEntries >= 0) }

    private val sources = LinkedHashMap<K, String>(16, 0.75f, true)
    private var retainedChars = 0

    @Synchronized
    fun materialize(key: K, file: File, prepare: () -> String, valid: (String) -> Boolean): File {
        val cached = sources[key]
        if (cached != null) return installValidatedMpvShaderSource(file, cached)
        val source = prepare()
        // Neither failed validation nor failed disk publication admits a cache entry.
        val published = installMpvShaderSource(file, source, valid)
        if (maxEntries == 0 || source.length > maxChars) return published
        while (sources.isNotEmpty() && (sources.size >= maxEntries || source.length > maxChars - retainedChars)) {
            val iterator = sources.entries.iterator()
            retainedChars -= iterator.next().value.length
            iterator.remove()
        }
        sources[key] = source
        retainedChars += source.length
        return published
    }
}

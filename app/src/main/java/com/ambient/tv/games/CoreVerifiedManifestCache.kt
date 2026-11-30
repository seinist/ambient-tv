package com.ambient.tv.games

/** Access-ordered cache bounded by both entry count and original manifest byte size. */
internal class CoreVerifiedManifestCache<T>(
    private val maxEntries: Int = 16,
    private val maxBytes: Long = 8L * 1024 * 1024,
) {
    private data class Entry<T>(val value: T, val bytes: Int)
    private val entries = LinkedHashMap<String, Entry<T>>(16, 0.75f, true)
    private var retainedBytes = 0L

    init {
        require(maxEntries > 0 && maxBytes > 0)
    }

    operator fun get(tag: String): T? = entries[tag]?.value

    fun put(tag: String, value: T, bytes: Int) {
        require(bytes > 0)
        entries.remove(tag)?.let { retainedBytes -= it.bytes }
        if (bytes.toLong() > maxBytes) return
        while (entries.size >= maxEntries || bytes.toLong() > maxBytes - retainedBytes) {
            val oldest = entries.entries.iterator()
            retainedBytes -= oldest.next().value.bytes
            oldest.remove()
        }
        entries[tag] = Entry(value, bytes)
        retainedBytes += bytes
    }

    fun clear() {
        entries.clear()
        retainedBytes = 0L
    }
}

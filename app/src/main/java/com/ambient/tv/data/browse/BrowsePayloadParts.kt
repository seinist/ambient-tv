package com.ambient.tv.data.browse

/**
 * Largest snapshot payload (in chars) kept on disk. Reading one back briefly holds its parts,
 * the joined copy and the final string, about six bytes per char. On a 192 MB heap (32-bit
 * Google TV) that stays near 25 MB; large heaps keep the previous 16 M char ceiling.
 */
internal fun browsePayloadCharLimit(maxHeapBytes: Long = Runtime.getRuntime().maxMemory()): Int =
    (maxHeapBytes / 48).coerceIn(1L shl 20, 16L * 1024 * 1024).toInt()

/**
 * Collects the stored parts of each key and joins them with exact capacity. A key above
 * [limit] chars is dropped (a cache miss) instead of being assembled. Parts are released while
 * joining, so at most one key's parts, joined copy and result are alive at the same time.
 */
internal class BrowsePayloadParts(private val limit: Int, private val totalLimit: Long = limit.toLong() * 2) {
    private var retainedChars = 0L
    private class Entry { val parts = ArrayList<String?>(1); var length = 0L; var dropped = false }
    private val entries = LinkedHashMap<String, Entry>()

    val keys: Set<String> get() = entries.keys

    fun add(key: String, part: String) {
        val entry = entries.getOrPut(key) { Entry() }
        if (entry.dropped) return
        val previous = entry.length
        entry.length += part.length
        if (entry.length > limit || retainedChars + part.length > totalLimit) {
            retainedChars -= previous
            entry.dropped = true
            entry.parts.clear()
            entry.parts.trimToSize()
        } else {
            retainedChars += part.length
            entry.parts += part
        }
    }

    fun assemble(): Map<String, String> {
        val result = LinkedHashMap<String, String>(entries.size)
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            iterator.remove()
            if (entry.dropped) continue
            result[key] = when (entry.parts.size) {
                0 -> ""
                1 -> entry.parts[0]!!
                else -> {
                    val joined = StringBuilder(entry.length.toInt())
                    for (index in entry.parts.indices) {
                        joined.append(entry.parts[index])
                        entry.parts[index] = null
                    }
                    joined.toString()
                }
            }
        }
        retainedChars = 0L
        return result
    }

    fun clear() { entries.clear(); retainedChars = 0L }
}

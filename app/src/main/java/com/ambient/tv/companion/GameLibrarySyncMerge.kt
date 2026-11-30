package com.ambient.tv.companion

/** Stable, bounded merge: replace in place and append only while capacity remains. */
internal object GameLibrarySyncMerge {
    fun <T, K> merge(
        existing: List<T>, incoming: Iterable<T>, limit: Int,
        key: (T) -> K, overwrite: Boolean,
        replace: (T, T) -> T = { _, next -> next },
        append: (T) -> T = { it },
    ): List<T> {
        require(limit >= 0)
        val rows = existing.take(limit).toMutableList()
        val positions = HashMap<K, Int>()
        rows.forEachIndexed { index, row -> positions.putIfAbsent(key(row), index) }
        for (row in incoming) {
            val rowKey = key(row)
            val index = positions[rowKey]
            if (index != null) {
                if (overwrite) rows[index] = replace(rows[index], row)
            } else if (rows.size < limit) {
                positions[rowKey] = rows.size
                rows += append(row)
            }
        }
        return rows
    }

    /** Reserve IDs immediately, including generated IDs already used by another folder. */
    fun reserveId(preferred: String, fallback: String, used: MutableSet<String>): String {
        if (used.add(preferred)) return preferred
        if (used.add(fallback)) return fallback
        var suffix = 1
        while (true) {
            val candidate = "$fallback-${suffix++}"
            if (used.add(candidate)) return candidate
        }
    }

    /** Every occurrence of an ambiguous source ID is unsafe, not just the later one. */
    fun <T> uniqueIds(rows: Iterable<T>, id: (T) -> String): Set<String> {
        val unique = HashSet<String>()
        val duplicate = HashSet<String>()
        for (row in rows) {
            val value = id(row)
            if (!unique.add(value)) duplicate.add(value)
        }
        unique.removeAll(duplicate)
        unique.remove("")
        return unique
    }
}

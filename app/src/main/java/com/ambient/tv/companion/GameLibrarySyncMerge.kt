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

    /** Keep only rows with a valid ID and a unique ID and endpoint in the original snapshot. */
    fun <T> unambiguousRows(rows: List<T>, id: (T) -> String, endpoint: (T) -> String): List<T> {
        val ids = uniqueIds(rows, id)
        val endpoints = uniqueIds(rows, endpoint)
        return rows.filter {
            val value = id(it)
            value.isNotBlank() && value.length <= 256 && value in ids && endpoint(it) in endpoints
        }
    }

    /**
     * -1: endpoint absent; null: ambiguous/unsafe target; otherwise its unique row index.
     * Receiver rows are not deleted or rewritten when their identities are ambiguous.
     */
    fun <T> uniqueTargetIndex(rows: List<T>, endpoint: String, id: (T) -> String?,
        identity: (T) -> String?): Int? {
        var match = -1
        for (index in rows.indices) {
            if (identity(rows[index]) != endpoint) continue
            if (match >= 0) return null
            match = index
        }
        if (match < 0) return -1
        val targetId = id(rows[match]) ?: return null
        if (targetId.isBlank() || targetId.length > 256) return null
        for (index in rows.indices) {
            if (index != match && id(rows[index]) == targetId) return null
        }
        return match
    }
}

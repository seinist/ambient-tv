package com.ambient.tv.ui.games

/** Stable item identity wins over an index, which is only a fallback after removal. */
internal fun gameBrowseFocusIndex(size: Int, exactIndex: Int?, rememberedIndex: Int?): Int {
    if (size <= 0) return -1
    return exactIndex?.takeIf { it in 0 until size }
        ?: (rememberedIndex ?: 0).coerceIn(0, size - 1)
}

/** Last occurrence matches the existing focus-restoration index; avoid a temporary Pair list. */
internal inline fun <T> gameBrowsePositionIndex(items: List<T>, id: (T) -> String): Map<String, Int> =
    HashMap<String, Int>(items.size).apply {
        items.forEachIndexed { index, item -> put(id(item), index) }
    }

/** The first physical occurrence and encounter order match distinct + indexOfFirst. */
internal inline fun <T> gameBrowseAlphabetIndex(items: List<T>, letter: (T) -> Char): Map<Char, Int> =
    buildMap {
        items.forEachIndexed { index, item -> putIfAbsent(letter(item), index) }
    }

/** A screen's existing index avoids an O(n) scan per focus move. Duplicate IDs keep first match. */
internal inline fun <T> gameBrowseFocusedItem(
    items: List<T>, positions: Map<String, Int>?, focusedId: String?, id: (T) -> String,
): T? {
    if (focusedId == null) return null
    if (positions != null && positions.size == items.size) {
        val index = positions[focusedId] ?: return null
        return items.getOrNull(index)
    }
    return items.firstOrNull { id(it) == focusedId }
}

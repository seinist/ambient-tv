package com.ambient.tv.ui.games

/** Stable item identity wins over an index, which is only a fallback after removal. */
internal fun gameBrowseFocusIndex(size: Int, exactIndex: Int?, rememberedIndex: Int?): Int {
    if (size <= 0) return -1
    return exactIndex?.takeIf { it in 0 until size }
        ?: (rememberedIndex ?: 0).coerceIn(0, size - 1)
}

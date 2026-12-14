package com.ambient.tv.games

private fun forbiddenCacheNameChar(c: Char): Boolean =
    c < ' ' || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|'

/** Preserve the historical cache filename mapping without compiling a regex for each segment. */
internal fun safeGameCacheName(name: String): String {
    val start = maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1
    val basename = if (start == 0) name else name.substring(start)
    var sanitized: CharArray? = null
    var nonBlank = false
    for (i in basename.indices) {
        val c = basename[i]
        if (forbiddenCacheNameChar(c)) {
            val chars = sanitized ?: basename.toCharArray().also { sanitized = it }
            chars[i] = '_'
            nonBlank = true
        } else if (!nonBlank && !c.isWhitespace()) nonBlank = true
    }
    if (!nonBlank) return "game"
    return sanitized?.concatToString() ?: basename
}

/** Validate every segment without creating a split list, per-segment strings or joined output. */
internal fun safeGameCacheRelativePath(name: String): String? {
    val normalized = name.replace('\\', '/')
    var segmentStart = true
    var nonBlank = false
    for (i in normalized.indices) {
        val c = normalized[i]
        // A filesystem UTF-8 encoder may replace isolated surrogates, aliasing distinct paths.
        if (c.isHighSurrogate() && (i == normalized.lastIndex || !normalized[i + 1].isLowSurrogate()) ||
            c.isLowSurrogate() && (i == 0 || !normalized[i - 1].isHighSurrogate())) return null
        if (c == '/') {
            if (!nonBlank) return null
            segmentStart = true
            nonBlank = false
            continue
        }
        if ((segmentStart && c == '.') || forbiddenCacheNameChar(c)) return null
        segmentStart = false
        if (!nonBlank && !c.isWhitespace()) nonBlank = true
    }
    return normalized.takeIf { nonBlank }
}

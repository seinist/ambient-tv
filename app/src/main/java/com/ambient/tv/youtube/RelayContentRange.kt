package com.ambient.tv.youtube

/** A validated inclusive HTTP byte interval. Long.MAX_VALUE is not a valid byte
 * index here because the following position and the interval length must fit. */
internal data class RelayContentRange(val start: Long, val end: Long, val total: Long?) {
    val length: Long get() = end - start + 1

    companion object {
        fun parse(header: String?): RelayContentRange? {
            val spec = header?.trim()?.takeIf { it.startsWith("bytes ", ignoreCase = true) }
                ?.substring(6) ?: return null
            val parts = spec.split('/')
            if (parts.size != 2) return null
            val bounds = parts[0].split('-')
            if (bounds.size != 2) return null
            val start = bounds[0].trim().toLongOrNull() ?: return null
            val end = bounds[1].trim().toLongOrNull() ?: return null
            if (start < 0 || end < start || end == Long.MAX_VALUE) return null
            val totalText = parts[1].trim()
            val total = if (totalText == "*") null else totalText.toLongOrNull() ?: return null
            if (total != null && total <= end) return null
            return RelayContentRange(start, end, total)
        }
    }
}

/** Saturating inclusive end; do not overflow when parsing extreme Range headers. */
internal fun boundedRangeEnd(start: Long, size: Long, last: Long?): Long {
    val maximum = minOf(last ?: Long.MAX_VALUE - 1, Long.MAX_VALUE - 1)
    return start + minOf(size - 1, maximum - start)
}

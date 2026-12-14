package com.ambient.tv.games.metadata

/** Group each provider entry once, preserving order within a region and the legacy fallback. */
internal fun <T> orderedGameArtworkEntries(
    entries: List<T>, preferred: String, region: (T) -> String,
): Sequence<T> {
    val order = listOf(preferred, "wor", "us", "jp", "").distinct()
    val buckets = List(order.size + 1) { ArrayList<T>() }
    for (entry in entries) {
        val index = order.indexOf(region(entry))
        buckets[if (index < 0) order.size else index].add(entry)
    }
    return buckets.asSequence().flatMap { it.asSequence() }.distinct()
}

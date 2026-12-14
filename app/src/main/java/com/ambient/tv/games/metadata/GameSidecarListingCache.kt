package com.ambient.tv.games.metadata

/** Bound retained directory listings by both directory count and total indexed entries. */
internal class GameSidecarListingCache<T>(
    private val maxDirectories: Int = 24,
    private val maxEntries: Int = 60_000,
) {
    private val directories = LinkedHashMap<String, Map<String, T>>(16, .75f, true)
    private var entries = 0

    init { require(maxDirectories > 0 && maxEntries > 0) }

    operator fun get(path: String): Map<String, T>? = directories[path]

    fun put(path: String, listing: Map<String, T>) {
        directories.remove(path)?.let { entries -= it.size }
        if (listing.size > maxEntries) return
        while (directories.isNotEmpty() &&
            (directories.size >= maxDirectories || listing.size > maxEntries - entries)) {
            val iterator = directories.entries.iterator()
            entries -= iterator.next().value.size
            iterator.remove()
        }
        directories[path] = listing
        entries += listing.size
    }
}

package com.ambient.tv.ui.section

import com.ambient.tv.domain.model.MediaItem
import java.util.PriorityQueue

/** Preserve server resume/next-up ordering, using IDs rather than ambiguous titles. */
internal fun sectionContinueWatching(
    onDeck: List<MediaItem>,
    library: List<MediaItem>,
    limit: Int = Int.MAX_VALUE,
): List<MediaItem> {
    require(limit >= 0)
    if (limit == 0 || onDeck.isEmpty() || library.isEmpty()) return emptyList()
    val members = HashSet<String>()
    for (item in library) {
        members.add(item.ratingKey)
        members.addAll(item.linkedRatingKeys)
    }
    val seen = HashSet<String>()
    val result = ArrayList<MediaItem>(minOf(onDeck.size, limit))
    for (item in onDeck) {
        if ((item.ratingKey in members || item.linkedRatingKeys.any { it in members } ||
                (item.type == "episode" && item.grandparentRatingKey in members)) &&
            seen.add(item.ratingKey)
        ) {
            result.add(item)
            if (result.size == limit) break
        }
    }
    return result
}

private class RankedSectionItem<T, K>(var item: T, var key: K, var index: Int)

/**
 * The first [limit] entries of a stable descending sort, excluding null keys.
 * The heap retains only the best entries, and evaluates each ranking key once.
 * Earlier input positions win equal-key ties, including at the cutoff.
 */
internal fun <T, K : Comparable<K>> sectionTopRanked(
    items: List<T>,
    limit: Int,
    key: (T) -> K?,
): List<T> {
    require(limit >= 0)
    if (limit == 0 || items.isEmpty()) return emptyList()
    val worstFirst = Comparator<RankedSectionItem<T, K>> { a, b ->
        val comparison = a.key.compareTo(b.key)
        if (comparison != 0) comparison else b.index.compareTo(a.index)
    }
    val heap = PriorityQueue(minOf(items.size, limit), worstFirst)
    items.forEachIndexed { index, item ->
        val rank = key(item) ?: return@forEachIndexed
        if (heap.size < limit) {
            heap.add(RankedSectionItem(item, rank, index))
        } else if (rank.compareTo(heap.element().key) > 0) {
            // Equal keys arrive later and must never displace an earlier item.
            // Recycle the evicted node only after removal, so no heap key changes in place.
            val entry = heap.remove()
            entry.item = item
            entry.key = rank
            entry.index = index
            heap.add(entry)
        }
    }
    return heap.sortedWith(worstFirst.reversed()).map { it.item }
}

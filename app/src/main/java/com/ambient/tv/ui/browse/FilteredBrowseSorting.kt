package com.ambient.tv.ui.browse

import com.ambient.tv.domain.model.MediaItem

private data class BrowseSortKey(val item: MediaItem, val title: String, val year: Int)

/** Stable ordering with one lowercase conversion per item, not per comparator invocation. */
internal fun sortFilteredBrowseItems(
    items: List<MediaItem>,
    sort: BrowseSort,
    descending: Boolean,
    checkActive: () -> Unit = {},
): List<MediaItem> {
    checkActive()
    if (items.size < 2) return items
    val keys = ArrayList<BrowseSortKey>(items.size)
    val missingYear = if (descending) 0 else Int.MAX_VALUE
    for (item in items) {
        if (keys.size and 1023 == 0) checkActive()
        keys.add(BrowseSortKey(item, item.title.lowercase(), item.year ?: missingYear))
    }
    var comparisons = 0
    keys.sortWith { a, b ->
        if (comparisons++ and 1023 == 0) checkActive()
        when (sort) {
            BrowseSort.TITLE -> if (descending) b.title.compareTo(a.title) else a.title.compareTo(b.title)
            BrowseSort.YEAR -> {
                val year = if (descending) b.year.compareTo(a.year) else a.year.compareTo(b.year)
                if (year != 0) year else a.title.compareTo(b.title)
            }
        }
    }
    checkActive()
    return ArrayList<MediaItem>(keys.size).apply {
        for (key in keys) {
            if (size and 1023 == 0) checkActive()
            add(key.item)
        }
    }
}

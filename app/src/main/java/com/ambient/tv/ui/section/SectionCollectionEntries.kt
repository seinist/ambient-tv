package com.ambient.tv.ui.section

import com.ambient.tv.domain.model.MediaItem

/** Collect only the statistics required by the collection tiles, not a second catalog of members. */
private class CollectionAggregate(val title: String, first: MediaItem) {
    var count = 0
        private set
    var representative = first
        private set
    var newestAddedAt = first.addedAt ?: 0L
        private set
    var lastViewedAt = first.lastViewedAt ?: 0L
        private set
    var plays = 0
        private set

    fun add(item: MediaItem) {
        count++
        val added = item.addedAt ?: 0L
        // Strict comparison retains the first member for equal newest dates.
        if (added > newestAddedAt) {
            newestAddedAt = added
            representative = item
        }
        lastViewedAt = maxOf(lastViewedAt, item.lastViewedAt ?: 0L)
        plays += item.viewCount ?: 0
    }

    fun entry(id: String) = CollectionEntry(
        id = id, title = title, itemCount = count, representative = representative,
        newestAddedAt = newestAddedAt, lastViewedAt = lastViewedAt.takeIf { it > 0L },
        plays = plays,
    )
}

internal fun sectionCollectionEntries(
    items: List<MediaItem>, sort: SectionSort, order: SectionSortOrder,
): List<CollectionEntry> {
    val groups = LinkedHashMap<String, CollectionAggregate>()
    for (item in items) {
        for (tag in item.collections) {
            val id = tag.id ?: continue
            // Retain every membership, including duplicate tags, and the first display name.
            groups.getOrPut(id) { CollectionAggregate(tag.name, item) }.add(item)
        }
    }
    val entries = groups.map { (id, aggregate) -> aggregate.entry(id) }
    val comparator = when (sort) {
        SectionSort.TITLE -> compareBy<CollectionEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
        SectionSort.YEAR, SectionSort.RELEASE_DATE -> compareBy<CollectionEntry> { it.representative.year ?: Int.MIN_VALUE }
        SectionSort.RECENTLY_ADDED -> compareBy<CollectionEntry> { it.newestAddedAt ?: 0L }
        SectionSort.RECENTLY_VIEWED -> compareBy<CollectionEntry> { it.lastViewedAt ?: 0L }
        SectionSort.RATING -> compareBy<CollectionEntry> { it.representative.librarySortRating() }
        SectionSort.CRITIC_RATING -> compareBy<CollectionEntry> { it.representative.librarySortCritic() }
        SectionSort.AUDIENCE_RATING -> compareBy<CollectionEntry> { it.representative.librarySortAudience() }
        SectionSort.DURATION -> compareBy<CollectionEntry> { it.representative.durationMs ?: 0L }
        SectionSort.PLAYS -> compareBy<CollectionEntry> { it.plays }
    }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
    return entries.sortedWith(if (order == SectionSortOrder.ASCENDING) comparator else comparator.reversed())
}

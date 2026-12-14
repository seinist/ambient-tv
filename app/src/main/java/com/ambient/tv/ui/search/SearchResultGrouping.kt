package com.ambient.tv.ui.search

import com.ambient.tv.R
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.spotify.SpotifyBrowseItem
import com.ambient.tv.spotify.SpotifyEntityType

private val mediaCategories = intArrayOf(
    R.string.search_movies, R.string.search_shows, R.string.search_episodes, R.string.search_other,
)
private val telegramCategories = intArrayOf(R.string.search_telegram_videos, R.string.search_telegram_audio)

private fun mediaCategory(type: String): Int = when (type) {
    "movie" -> 0
    "show" -> 1
    "episode" -> 2
    else -> 3
}

private fun telegramCategory(type: String): Int = if (type == "track") 1 else 0

/** Preserve category order and original order within each category. */
private inline fun <T> stableSearchGroups(
    items: List<T>, categories: IntArray, category: (T) -> Int,
): List<Pair<Int, List<T>>> {
    if (items.isEmpty()) return emptyList()
    val buckets = arrayOfNulls<ArrayList<T>>(categories.size)
    for (item in items) {
        val index = category(item)
        val bucket = buckets[index] ?: ArrayList<T>().also { buckets[index] = it }
        bucket.add(item)
    }
    return buildList {
        for (index in categories.indices) {
            buckets[index]?.let { add(categories[index] to it) }
        }
    }
}

internal fun searchMediaGroups(items: List<MediaItem>): List<Pair<Int, List<MediaItem>>> =
    stableSearchGroups(items, mediaCategories) { mediaCategory(it.type) }

internal fun rommSearchGroups(items: List<MediaItem>): List<Pair<Int, List<MediaItem>>> =
    if (items.isEmpty()) emptyList() else listOf(R.string.game_library_title to items)

/** X results are one group: videos and GIFs of matching posts. */
internal fun xSearchGroups(items: List<MediaItem>): List<Pair<Int, List<MediaItem>>> =
    if (items.isEmpty()) emptyList() else listOf(R.string.x_search_videos to items)

internal fun xSearchFocusCategory(items: List<MediaItem>, key: String): Int? =
    if (items.any { it.ratingKey == key }) R.string.x_search_videos else null

internal fun telegramSearchGroups(items: List<MediaItem>): List<Pair<Int, List<MediaItem>>> =
    stableSearchGroups(items, telegramCategories) { telegramCategory(it.type) }

internal fun spotifySearchGroups(items: List<SpotifyBrowseItem>): List<Pair<SpotifyEntityType, List<SpotifyBrowseItem>>> {
    if (items.isEmpty()) return emptyList()
    val buckets = arrayOfNulls<ArrayList<SpotifyBrowseItem>>(SpotifyEntityType.entries.size)
    for (item in items) {
        val index = item.type.ordinal
        val bucket = buckets[index] ?: ArrayList<SpotifyBrowseItem>().also { buckets[index] = it }
        bucket.add(item)
    }
    return buildList {
        for (type in SpotifyEntityType.entries) {
            buckets[type.ordinal]?.let { add(type to it) }
        }
    }
}

/** Duplicate keys retain the same first-category precedence as the rendered group order. */
private inline fun firstSearchCategory(
    items: List<MediaItem>, key: String, categories: IntArray, category: (MediaItem) -> Int,
): Int? {
    var best = categories.size
    for (item in items) {
        if (item.ratingKey != key) continue
        val index = category(item)
        if (index == 0) return categories[0]
        if (index < best) best = index
    }
    return if (best < categories.size) categories[best] else null
}

internal fun searchMediaFocusCategory(items: List<MediaItem>, key: String): Int? =
    firstSearchCategory(items, key, mediaCategories) { mediaCategory(it.type) }

internal fun telegramSearchFocusCategory(items: List<MediaItem>, key: String): Int? =
    firstSearchCategory(items, key, telegramCategories) { telegramCategory(it.type) }

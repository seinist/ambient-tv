package com.ambient.tv.domain.model

/** The previous action only needs a key. Next Up also needs the successor's artwork and title. */
data class VideoNeighbors(val previousKey: String? = null, val next: MediaItem? = null) {
    companion object {
        private fun adjacent(items: List<MediaItem>, key: String): VideoNeighbors? {
            val position = items.indexOfFirst { it.ratingKey == key || key in it.linkedRatingKeys }
            if (position < 0) return null
            return VideoNeighbors(items.getOrNull(position - 1)?.ratingKey, items.getOrNull(position + 1))
        }

        /** Resolve both directions from the same season response, including merged Plex items. */
        fun episodes(items: List<MediaItem>, key: String, fallbackIndex: Int? = null): VideoNeighbors {
            val ordered = items.filter { it.type == "episode" }
                .sortedWith(compareBy<MediaItem> { it.index ?: Int.MAX_VALUE }.thenBy { it.ratingKey })
            adjacent(ordered, key)?.let { return it }
            val index = fallbackIndex ?: return VideoNeighbors()
            return VideoNeighbors(
                ordered.lastOrNull { (it.index ?: Int.MAX_VALUE) < index }?.ratingKey,
                ordered.firstOrNull { (it.index ?: Int.MIN_VALUE) > index },
            )
        }

        fun collection(items: List<MediaItem>, key: String, sort: String?): VideoNeighbors {
            val movies = items.filter { it.type == "movie" }
            val ordered = when (sort?.uppercase()) {
                "YEAR" -> movies.sortedWith(compareByDescending<MediaItem> { it.year ?: 0 }.thenBy { it.title.lowercase() })
                "QUEUE" -> movies
                else -> movies.sortedBy { it.title.lowercase() }
            }
            return adjacent(ordered, key) ?: VideoNeighbors()
        }
    }
}

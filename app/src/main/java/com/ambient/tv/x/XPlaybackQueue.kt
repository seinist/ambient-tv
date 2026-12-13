package com.ambient.tv.x

import com.ambient.tv.domain.model.MediaItem

/**
 * The cards a clip was started from, so the shared player offers the next one (OSD next button and
 * Next up), like Monogram's and SmartTube's player queues. Held in memory for the last few pages;
 * the player names a queue by its collection id ([XPlaybackQueue.collectionId]).
 */
object XPlaybackQueue {
    private const val PREFIX = "${XKeys.PREFIX}queue:"
    private const val KEEP = 8
    private val queues = LinkedHashMap<String, List<MediaItem>>()
    private var counter = 0L

    fun owns(collectionId: String) = collectionId.startsWith(PREFIX)

    /** Registers [items] (playable clips only) and returns the collection id for the player route. */
    @Synchronized fun register(items: List<MediaItem>): String {
        val id = PREFIX + (++counter)
        queues[id] = items.filter { parseXClipKey(it.ratingKey) != null }
        while (queues.size > KEEP) queues.remove(queues.keys.first())
        return id
    }

    @Synchronized fun items(collectionId: String): List<MediaItem> = queues[collectionId].orEmpty()
}

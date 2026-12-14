package com.ambient.tv.x

import com.ambient.tv.domain.model.MediaItem

/**
 * The cards a clip was started from, so the shared player offers the next one (OSD next button and
 * Next up), like Monogram's and SmartTube's player queues. Held in memory for the last few pages;
 * the player names a queue by its collection id. A queue remembers where its page continues
 * ([sectionKey], [cursor]), so playback carries on past the cards that were loaded when it started.
 */
object XPlaybackQueue {
    private const val PREFIX = "${XKeys.PREFIX}queue:"
    private const val KEEP = 8

    class Queue internal constructor(
        items: List<MediaItem>,
        /** The page the cards came from (`following`, `user:<handle>`, `search:<query>`); null: no more. */
        val sectionKey: String?,
        cursor: String?,
    ) {
        @Volatile var items: List<MediaItem> = items.filter(::playableCard)
            private set
        @Volatile var cursor: String? = cursor.takeIf { sectionKey != null }
            private set
        /** The clip the player opened last from this queue; more pages load when it nears the end. */
        @Volatile var current: String? = null
        internal val loading = kotlinx.coroutines.sync.Mutex()

        @Synchronized internal fun append(more: List<MediaItem>, next: String?) {
            val known = items.mapTo(HashSet()) { it.ratingKey }
            items = items + more.filter { playableCard(it) && known.add(it.ratingKey) }
            cursor = next
        }

        /** True when [current] is one of the last [margin] clips and the page has more. */
        fun nearEnd(margin: Int = 3): Boolean {
            val key = current ?: return false
            val position = items.indexOfFirst { it.ratingKey == key }
            return cursor != null && position >= 0 && position >= items.size - margin
        }
    }

    /** Videos and GIFs only: photos open the photo viewer, the player skips them. */
    private fun playableCard(item: MediaItem) = parseXClipKey(item.ratingKey) != null && !item.isXPhoto()

    private val queues = LinkedHashMap<String, Queue>()
    private var counter = 0L

    fun owns(collectionId: String) = collectionId.startsWith(PREFIX)

    /** Registers [items] (playable clips only) and returns the collection id for the player route. */
    @Synchronized fun register(items: List<MediaItem>, sectionKey: String? = null, cursor: String? = null): String {
        val id = PREFIX + (++counter)
        queues[id] = Queue(items, sectionKey, cursor)
        while (queues.size > KEEP) queues.remove(queues.keys.first())
        return id
    }

    @Synchronized fun queue(collectionId: String): Queue? = queues[collectionId]

    fun items(collectionId: String): List<MediaItem> = queue(collectionId)?.items.orEmpty()

    /** The player opened [key]: every queue holding it remembers it as the current clip. */
    @Synchronized fun opened(key: String) {
        queues.values.forEach { queue -> if (queue.items.any { it.ratingKey == key }) queue.current = key }
    }
}

package com.ambient.tv.ui.player

import java.util.UUID

/** Manual phone navigation follows the visible folder, without enrolling it in Next Up or autoplay. */
internal class FolderVideoQueue private constructor(private val keys: List<String>) {
    fun neighbor(current: String, direction: Int): String? {
        if (direction != -1 && direction != 1) return null
        val index = keys.indexOf(current)
        return if (index < 0) null else keys.getOrNull(index + direction)
    }

    companion object {
        // Only the opaque token goes in the navigation route. A restored route cannot pick up a different folder.
        private val recent = LinkedHashMap<String, FolderVideoQueue>()
        private const val PREFIX = "folder-video-"

        fun owns(token: String) = token.startsWith(PREFIX)

        @Synchronized
        fun register(selected: String, videos: List<String>): String? {
            val keys = videos.distinct()
            if (keys.size < 2 || selected !in keys) return null
            val token = PREFIX + UUID.randomUUID()
            recent[token] = FolderVideoQueue(keys)
            while (recent.size > 4) recent.remove(recent.keys.first())
            return token
        }

        @Synchronized
        fun find(token: String?): FolderVideoQueue? = recent[token]
    }
}

package com.ambient.tv.x

import com.ambient.tv.domain.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XPlaybackQueueTest {
    private fun clip(id: String) = MediaItem(
        ratingKey = xClipKey(id, 0), title = id, type = "movie", index = null, thumbUrl = null, artUrl = null,
        year = null, summary = null, tagline = null, durationMs = null, viewOffsetMs = null, parentTitle = null,
        parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null, contentRating = null,
        rating = null, studio = null,
    )

    @Test fun keepsOnlyClipsAndKnowsWhereThePageContinues() {
        val id = XPlaybackQueue.register(
            listOf(clip("1"), clip("2"), clip("3").copy(ratingKey = "x:user:alice")), "following", "C1")
        val queue = XPlaybackQueue.queue(id)!!
        assertEquals(listOf(xClipKey("1", 0), xClipKey("2", 0)), queue.items.map { it.ratingKey })
        assertEquals("following", queue.sectionKey)
        assertEquals("C1", queue.cursor)
    }

    @Test fun nearEndFollowsTheOpenedClip() {
        val items = (1..10).map { clip(it.toString()) }
        val id = XPlaybackQueue.register(items, "following", "C1")
        val queue = XPlaybackQueue.queue(id)!!
        assertFalse(queue.nearEnd())
        XPlaybackQueue.opened(xClipKey("2", 0))
        assertFalse(queue.nearEnd())
        XPlaybackQueue.opened(xClipKey("8", 0))
        assertTrue(queue.nearEnd())
    }

    @Test fun appendSkipsKnownCardsAndTakesTheNextCursor() {
        val id = XPlaybackQueue.register(listOf(clip("1"), clip("2")), "user:alice", "C1")
        val queue = XPlaybackQueue.queue(id)!!
        queue.append(listOf(clip("2"), clip("3")), null)
        assertEquals(listOf("1", "2", "3"), queue.items.map { it.title })
        assertNull(queue.cursor)
        XPlaybackQueue.opened(xClipKey("3", 0))
        assertFalse("No cursor: nothing more to load", queue.nearEnd())
    }

    @Test fun aQueueWithoutPageNeverLoadsMore() {
        val queue = XPlaybackQueue.queue(XPlaybackQueue.register(listOf(clip("1")), null, "C1"))!!
        assertNull(queue.cursor)
    }

    @Test fun photosNeverEnterThePlayersQueue() {
        val photo = clip("9").copy(type = "photo")
        val queue = XPlaybackQueue.queue(XPlaybackQueue.register(listOf(clip("1"), photo), "following", "C1"))!!
        assertEquals(listOf(xClipKey("1", 0)), queue.items.map { it.ratingKey })
        queue.append(listOf(clip("9").copy(ratingKey = xClipKey("10", 0), type = "photo"), clip("11")), "C2")
        assertEquals(listOf(xClipKey("1", 0), xClipKey("11", 0)), queue.items.map { it.ratingKey })
    }
}

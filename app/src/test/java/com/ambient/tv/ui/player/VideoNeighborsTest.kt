package com.ambient.tv.ui.player

import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.model.VideoNeighbors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoNeighborsTest {
    private fun item(id: String, episode: Int? = null, year: Int? = null) = MediaItem(
        ratingKey = id, title = id, type = if (episode == null) "movie" else "episode", index = episode,
        thumbUrl = null, artUrl = null, year = year, summary = null, tagline = null, durationMs = null,
        viewOffsetMs = null, parentTitle = null, parentRatingKey = null, grandparentTitle = null,
        grandparentRatingKey = null, contentRating = null, rating = null, studio = null,
    )

    @Test fun previousIsAvailableEvenOnDirectEntryAndAtTheLastEpisode() {
        val season = listOf(item("last", 5), item("first", 1), item("skip"), item("middle", 3))
        assertEquals("first", VideoNeighbors.episodes(season, "middle").previousKey)
        val last = VideoNeighbors.episodes(season, "last")
        assertEquals("middle", last.previousKey)
        assertNull(last.next)
        assertNull(VideoNeighbors.episodes(season, "first").previousKey)
    }

    @Test fun mergedEpisodesAndPlexIndexFallbackUseTheSameOrder() {
        val season = listOf(item("a", 1), item("b", 2).copy(linkedRatingKeys = listOf("version")), item("c", 4))
        assertEquals(VideoNeighbors("a", season.last()), VideoNeighbors.episodes(season, "version"))
        assertEquals(VideoNeighbors("b", season.last()), VideoNeighbors.episodes(season, "unknown", 3))
        assertEquals(VideoNeighbors(), VideoNeighbors.episodes(season, "unknown"))
    }

    @Test fun queueFollowsSourceOrderBothWaysAndNeverWraps() {
        val queue = listOf(item("z"), item("a"), item("m"))
        val middle = VideoNeighbors.collection(queue, "z", "QUEUE").next!!
        assertEquals("a", middle.ratingKey)
        assertEquals(VideoNeighbors("z", queue.last()), VideoNeighbors.collection(queue, middle.ratingKey, "QUEUE"))
        assertNull(VideoNeighbors.collection(queue, "z", "QUEUE").previousKey)
        assertEquals(VideoNeighbors("a"), VideoNeighbors.collection(queue, "m", "QUEUE"))
        assertEquals(VideoNeighbors(), VideoNeighbors.collection(queue, "missing", "QUEUE"))
    }

    @Test fun yearAndTitleOrderHaveDifferentNeighborsAndIgnoreNonMovies() {
        val movies = listOf(item("Z", year = 2025), item("B", year = 2020), item("A", year = 2000), item("C", 1))
        assertEquals(VideoNeighbors("Z", movies[2]), VideoNeighbors.collection(movies, "B", "year"))
        assertEquals(VideoNeighbors("A", movies[0]), VideoNeighbors.collection(movies, "B", null))
    }
}

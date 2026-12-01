package com.ambient.tv.ui.section

import com.ambient.tv.domain.model.MediaItem
import org.junit.Assert.*
import org.junit.Test

class SectionContinueWatchingTest {
    @Test fun includesResumeAndUnstartedNextEpisodesForEveryProvider() {
        for (prefix in listOf("", "jellyfin:", "emby:")) {
            val show = item("${prefix}show").copy(type = "show")
            val resumed = item("${prefix}episode1").copy(type = "episode", grandparentRatingKey = show.ratingKey,
                durationMs = 100_000, viewOffsetMs = 40_000)
            val next = resumed.copy(ratingKey = "${prefix}episode2", viewOffsetMs = 0)
            val foreign = next.copy(ratingKey = "${prefix}foreign", grandparentRatingKey = "${prefix}other-show")
            assertEquals(listOf(next, resumed), sectionContinueWatching(listOf(foreign, next, resumed), listOf(show)))
        }
    }

    @Test fun preservesServerOrderAndDoesNotInferMembershipFromTitles() {
        val movie = item("movie")
        val other = movie.copy(ratingKey = "other-library")
        val second = item("second")
        assertEquals(listOf(second, movie), sectionContinueWatching(listOf(other, second, movie, movie), listOf(movie, second)))
    }

    @Test fun matchesLinkedMovieAndSeriesIds() {
        val movie = item("movie").copy(linkedRatingKeys = listOf("movie-version"))
        val show = item("show").copy(type = "show", linkedRatingKeys = listOf("show-version"))
        val resume = item("movie-version")
        val next = item("episode").copy(type = "episode", grandparentRatingKey = "show-version")
        assertEquals(listOf(resume, next), sectionContinueWatching(listOf(resume, next), listOf(movie, show)))
    }

    @Test fun emptyFeedDoesNotReintroduceLocalProgressAndEmptyLibraryCannotLeakTitles() {
        val started = item("movie").copy(durationMs = 100_000, viewOffsetMs = 40_000)
        assertTrue(sectionContinueWatching(emptyList(), listOf(started)).isEmpty())
        assertTrue(sectionContinueWatching(listOf(started), emptyList()).isEmpty())
    }


    @Test fun boundedResumePreservesFirstMatchingOccurrenceAndLimit() {
        val movie = item("movie")
        val unmatched = movie.copy(ratingKey = "other")
        val linked = unmatched.copy(linkedRatingKeys = listOf("movie"))
        val next = movie.copy(ratingKey = "next", type = "episode", grandparentRatingKey = "movie")
        val feed = listOf(unmatched, linked, linked.copy(title = "Duplicate"), next, movie)
        assertEquals(listOf(linked, next), sectionContinueWatching(feed, listOf(movie), limit = 2))
        assertEquals(listOf(linked, next, movie), sectionContinueWatching(feed, listOf(movie)))
        assertTrue(sectionContinueWatching(feed, listOf(movie), limit = 0).isEmpty())
    }

    @Test fun boundedRankingPreservesStableSortIncludingSpecialDoubleValues() {
        data class Candidate(val id: Int, val rating: Double?, val date: String?, val added: Long?)
        val random = kotlin.random.Random(642)
        val ratings = listOf(null, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.0, 0.0, 1.0, 5.0)
        val dates = listOf(null, "", " ", "2024", "2025-01-01", "2025-01-02")
        repeat(500) {
            val candidates = List(random.nextInt(200)) { index ->
                Candidate(index, ratings.random(random), dates.random(random),
                    if (random.nextBoolean()) null else random.nextLong(-10, 11))
            }
            for (limit in listOf(0, 1, 24, 200)) {
                assertEquals(candidates.sortedByDescending { it.added ?: 0L }.take(limit),
                    sectionTopRanked(candidates, limit) { it.added ?: 0L })
                assertEquals(candidates.filter { !it.date.isNullOrBlank() }.sortedByDescending { it.date }.take(limit),
                    sectionTopRanked(candidates, limit) { it.date?.takeIf(String::isNotBlank) })
                assertEquals(candidates.filter { it.rating != null }.sortedByDescending { it.rating }.take(limit),
                    sectionTopRanked(candidates, limit) { it.rating })
            }
        }
    }

    @Test fun rankingReadsEachKeyOnceAndKeepsEarliestTiesAtTheCutoff() {
        val input = (0 until 10_000).toList()
        var evaluations = 0
        assertEquals(input.take(24), sectionTopRanked(input, 24) { evaluations++; 1L })
        assertEquals(input.size, evaluations)
    }

    private fun item(key: String) = MediaItem(ratingKey = key, title = key, type = "movie",
        index = null, thumbUrl = null, artUrl = "art-$key", year = null, summary = null,
        tagline = null, durationMs = null, viewOffsetMs = null, parentTitle = null,
        parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null,
        contentRating = null, rating = null, studio = null)
}

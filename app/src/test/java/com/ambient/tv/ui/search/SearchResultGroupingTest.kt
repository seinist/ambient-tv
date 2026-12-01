package com.ambient.tv.ui.search

import com.ambient.tv.R
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.spotify.SpotifyBrowseItem
import com.ambient.tv.spotify.SpotifyEntityType
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class SearchResultGroupingTest {
    private fun item(id: String, kind: String, index: Int) = MediaItem(
        ratingKey = id, title = "Item $index", type = kind, index = null,
        thumbUrl = null, artUrl = null, year = null, summary = null, tagline = null,
        durationMs = null, viewOffsetMs = null, parentTitle = null, parentRatingKey = null,
        grandparentTitle = null, grandparentRatingKey = null, contentRating = null,
        rating = null, studio = null,
    )

    @Test fun stableGroupingAndDirectFocusLookupMatchPreviousFilters() {
        val random = Random(642)
        val kinds = listOf("movie", "show", "episode", "track", "season", "album", "", "Movie", "game")
        repeat(250) {
            val items = List(random.nextInt(200)) { index ->
                item(random.nextInt(30).toString(), kinds.random(random), index)
            }
            val media = listOf(
                R.string.search_movies to items.filter { it.type == "movie" },
                R.string.search_shows to items.filter { it.type == "show" },
                R.string.search_episodes to items.filter { it.type == "episode" },
                R.string.search_other to items.filter { it.type !in setOf("movie", "show", "episode") },
            ).filter { it.second.isNotEmpty() }
            val telegram = listOf(
                R.string.search_telegram_videos to items.filter { it.type != "track" },
                R.string.search_telegram_audio to items.filter { it.type == "track" },
            ).filter { it.second.isNotEmpty() }
            assertEquals(media, searchMediaGroups(items))
            assertEquals(telegram, telegramSearchGroups(items))
            repeat(8) {
                val key = random.nextInt(40).toString()
                assertEquals(media.firstOrNull { (_, group) -> group.any { it.ratingKey == key } }?.first,
                    searchMediaFocusCategory(items, key))
                assertEquals(telegram.firstOrNull { (_, group) -> group.any { it.ratingKey == key } }?.first,
                    telegramSearchFocusCategory(items, key))
            }
        }
    }

    @Test fun playbackReturnPrefersProviderAndRenderedCategoryOrder() {
        val items = listOf(item("same", "episode", 0), item("same", "movie", 1))
        val state = SearchUiState(
            results = items,
            jellyfinResults = listOf(item("same", "show", 2)),
            telegramResults = listOf(item("audio", "track", 3), item("audio", "movie", 4)),
        )
        assertEquals("search:plex:${R.string.search_movies}", searchResultFocusAddress(state, "same")?.row)
        assertEquals("search:telegram:${R.string.search_telegram_videos}", searchResultFocusAddress(state, "audio")?.row)
        assertEquals("same", searchResultFocusAddress(state.copy(viewMode = SearchViewMode.LIST), "same")?.item)
        assertNull(searchResultFocusAddress(state.copy(viewMode = SearchViewMode.LIST), "same")?.row)
        assertNull(searchResultFocusAddress(state, "unknown"))
        val linked = item("canonical", "movie", 5).copy(linkedRatingKeys = listOf("alias", "alias"))
        assertEquals("canonical", searchPlaybackReturnItemKey(state.copy(results = listOf(linked)), "alias"))
    }

    @Test fun spotifyGroupsKeepEnumOrderAndOriginalItems() {
        val items = SpotifyEntityType.entries.reversed().flatMap { type ->
            List(3) { index -> SpotifyBrowseItem("${type.name}-$index", type, "Item $index", uri = "spotify:test:$index") }
        }
        val expected = SpotifyEntityType.entries.map { type -> type to items.filter { it.type == type } }
        assertEquals(expected, spotifySearchGroups(items))
        assertTrue(spotifySearchGroups(emptyList()).isEmpty())
    }
}

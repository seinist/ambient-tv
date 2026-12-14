package com.ambient.tv.ui.browse

import com.ambient.tv.domain.model.MediaItem
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class FilteredBrowseSortingTest {
    private fun item(id: String, title: String, year: Int?) = MediaItem(
        ratingKey = id, title = title, type = "movie", index = null, thumbUrl = null, artUrl = null,
        year = year, summary = null, tagline = null, durationMs = null, viewOffsetMs = null,
        parentTitle = null, parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null,
        contentRating = null, rating = null, studio = null,
    )

    @Test fun cachedKeysRetainExactOriginalOrderIncludingUnicodeAndMissingYears() {
        val random = Random(642)
        val titles = listOf("", "A", "a", "Ä", "ä", "İ", "I", "ı", "Σ", "σ", "ς", "ß", "SS", "𐐀", "𐐨", "  title", "Title", "ẞ", "1980s")
        val years = listOf(null, Int.MIN_VALUE, -1, 0, 1, 1999, 2020, Int.MAX_VALUE)
        repeat(500) {
            val items = List(random.nextInt(120)) { index -> item(index.toString(), titles.random(random), years.random(random)) }
            for (sort in BrowseSort.entries) for (descending in listOf(false, true)) {
                val expected = when (sort) {
                    BrowseSort.TITLE -> if (descending) items.sortedByDescending { it.title.lowercase() } else items.sortedBy { it.title.lowercase() }
                    BrowseSort.YEAR -> items.sortedWith(
                        (if (descending) compareByDescending<MediaItem> { it.year ?: 0 } else compareBy { it.year ?: Int.MAX_VALUE })
                            .thenBy { it.title.lowercase() },
                    )
                }
                assertEquals(expected, sortFilteredBrowseItems(items, sort, descending))
            }
        }
    }

    @Test fun cancellationInterruptsPreparationAndComparison() {
        val items = List(20_000) { item(it.toString(), "Title ${20_000-it}", it % 50) }
        var checkpoints = 0
        sortFilteredBrowseItems(items, BrowseSort.TITLE, false) { checkpoints++ }
        assertTrue(checkpoints > 40)
        for (limit in listOf(2, 10, checkpoints / 2, checkpoints)) {
            var checks = 0
            assertThrows(CancellationException::class.java) {
                sortFilteredBrowseItems(items, BrowseSort.TITLE, false) {
                    if (++checks == limit) throw CancellationException()
                }
            }
            assertEquals(limit, checks)
        }
    }
}

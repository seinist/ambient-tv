package com.ambient.tv.youtube

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class YouTubeFirstSectionsTest {
    private fun row(id: String, size: Int = 8) = YouTubeRow(id, (0 until size).map { YouTubeItem("$id-$it", "$id-$it") })

    @Test fun aShortFirstPageIsFilledToTheScreenBeforeItIsShown() = runBlocking {
        val pages = ArrayDeque(listOf(
            YouTubeSectionPage(listOf(row("c")), hasMore = true),
            YouTubeSectionPage(listOf(row("d"), row("e")), hasMore = true),
            YouTubeSectionPage(listOf(row("f")), hasMore = true),
        ))
        var calls = 0
        val sections = YouTubeFirstSections { calls++; pages.removeFirst() }
        val result = sections.filled(listOf(row("a"), row("b")))
        // Two pages bring the screen's four rows (and the fifth that came with them); no third.
        assertEquals(2, calls)
        assertEquals(listOf("a", "b", "c", "d", "e"), result.map { it.id })
    }

    @Test fun partialAndFinalResultsOfOneLoadFetchOnce() = runBlocking {
        var calls = 0
        val sections = YouTubeFirstSections { calls++; YouTubeSectionPage(listOf(row("c"), row("d")), hasMore = true) }
        val partial = sections.filled(listOf(row("a"), row("b")))
        val final = sections.filled(listOf(row("a"), row("b")))
        assertEquals(1, calls)
        assertEquals(partial, final)
        assertEquals(listOf("a", "b", "c", "d"), final.map { it.id })
    }

    @Test fun enoughRowsOrNoMoreSectionsFetchNothing() = runBlocking {
        var calls = 0
        val full = YouTubeFirstSections { calls++; null }
        assertEquals(4, full.filled(listOf(row("a"), row("b"), row("c"), row("d"))).size)
        assertEquals(0, calls)
        // No section key (engine without paged Home, or the last page): the rows stay.
        val none = YouTubeFirstSections { calls++; null }
        assertEquals(listOf("a"), none.filled(listOf(row("a"))).map { it.id })
        assertEquals(1, calls)
        // The last page ends the filling even with fewer rows.
        var last = 0
        val end = YouTubeFirstSections { last++; YouTubeSectionPage(listOf(row("b")), hasMore = false) }
        assertEquals(listOf("a", "b"), end.filled(listOf(row("a"))).map { it.id })
        assertEquals(1, last)
    }

    @Test fun anEmptyLoadDoesNotUseUpTheFill() = runBlocking {
        var calls = 0
        val sections = YouTubeFirstSections { calls++; YouTubeSectionPage(listOf(row("b"), row("c"), row("d")), hasMore = true) }
        assertEquals(emptyList<YouTubeRow>(), sections.filled(emptyList()))
        assertEquals(0, calls)
        assertEquals(4, sections.filled(listOf(row("a"))).size)
        assertEquals(1, calls)
    }

    @Test fun aFailedPageKeepsWhatArrived() = runBlocking {
        var calls = 0
        val sections = YouTubeFirstSections {
            calls++
            if (calls == 1) YouTubeSectionPage(listOf(row("b")), hasMore = true) else throw IOException("offline")
        }
        assertEquals(listOf("a", "b"), sections.filled(listOf(row("a"))).map { it.id })
        // Not retried within the same load; scrolling continues the sections later.
        assertEquals(listOf("a", "b"), sections.filled(listOf(row("a"))).map { it.id })
        assertEquals(2, calls)
    }

    @Test fun rowsOfTheFirstPageAreNotDuplicated() = runBlocking {
        val sections = YouTubeFirstSections { YouTubeSectionPage(listOf(row("b"), row("c"), row("d")), hasMore = false) }
        val result = sections.filled(listOf(row("a"), row("b")))
        assertEquals(listOf("a", "b", "c", "d"), result.map { it.id })
    }
}

package com.ambient.tv.youtube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class YouTubeSectionPagingTest {
    private fun item(id: String) = YouTubeItem(id, id)
    private fun row(id: String, vararg videos: String) = YouTubeRow(id, videos.map(::item))

    @Test fun newSectionsAppendBelowWithoutMovingRowsAbove() {
        val rows = listOf(row("Empfohlen", "a", "b"), row("Musik", "m"))
        val result = appendYouTubeSections(rows, listOf(row("Neu", "n"), row("Gaming", "g")))
        assertEquals(listOf("Empfohlen", "Musik", "Neu", "Gaming"), result.map { it.id })
        assertSame(rows[0], result[0])
        assertSame(rows[1], result[1])
    }

    @Test fun repeatedSectionTitleExtendsTheExistingRow() {
        val rows = listOf(row("Empfohlen", "a", "b"))
        val result = appendYouTubeSections(rows, listOf(row("Empfohlen", "b", "c"), row("Neu", "n"), row("Neu", "n", "o")))
        assertEquals(listOf("Empfohlen", "Neu"), result.map { it.id })
        assertEquals(listOf("a", "b", "c"), result[0].items.map { it.videoId })
        assertEquals(listOf("n", "o"), result[1].items.map { it.videoId })
    }

    @Test fun emptyPageKeepsTheSameList() {
        val rows = listOf(row("Empfohlen", "a"))
        assertSame(rows, appendYouTubeSections(rows, emptyList()))
    }

    @Test fun cacheKeepsLoadedSectionsForTheSessionAndExtendsDeferredOrder() {
        val cache = YouTubeContentCache()
        cache.replace("feed:home", listOf(row("Empfohlen", "a")), preferIncomingOrder = true)
        val visible = cache.appendSections("feed:home", (0 until 30).map { row("S$it", "v$it") })!!
        assertEquals(31, visible.size)
        assertEquals("S29", visible.last().id)

        // A background refresh defers its order; sections loaded afterwards extend that order too.
        cache.replace("feed:home", listOf(row("Neu", "n"), row("Empfohlen", "a")))
        cache.appendSections("feed:home", listOf(row("Später", "s")))
        cache.adoptFreshOrder("feed:home")
        assertEquals(listOf("Neu", "Empfohlen", "Später"), cache.get("feed:home")!!.map { it.id })
    }
}

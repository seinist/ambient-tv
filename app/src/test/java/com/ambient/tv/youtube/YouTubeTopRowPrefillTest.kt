package com.ambient.tv.youtube

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class YouTubeTopRowPrefillTest {
    private fun item(id: String) = YouTubeItem(id, id)
    private fun row(id: String, size: Int) = YouTubeRow(id, (0 until size).map { item("$id-$it") })

    @Test fun shortTopRowsAreFilledBeforeTheyAreShown() = runBlocking {
        val calls = mutableListOf<String>()
        val prefill = YouTubeTopRowPrefill { id ->
            synchronized(calls) { calls += id }
            YouTubeRowPage((4 until 10).map { item("$id-$it") }, hasMore = true)
        }
        val rows = listOf(row("a", 4), row("b", 20), row("c", 4), row("d", 4))
        val result = prefill.filled(rows)
        // Top three rows only; "b" is long enough, "d" is below the top and pages lazily.
        assertEquals(listOf("a", "c"), calls.sorted())
        assertEquals(listOf(10, 20, 10, 4), result.map { it.items.size })
        assertEquals((0 until 10).map { "a-$it" }, result[0].items.map { it.videoId })
    }

    @Test fun partialAndFinalResultsOfOneLoadRequestEachPageOnce() = runBlocking {
        var calls = 0
        val prefill = YouTubeTopRowPrefill { id -> calls++; YouTubeRowPage(listOf(item("$id-x"), item("$id-y"), item("$id-z"), item("$id-w")), hasMore = false) }
        val partial = prefill.filled(listOf(row("a", 4)))
        val final = prefill.filled(listOf(row("a", 4), row("b", 3)))
        assertEquals(2, calls) // "a" once, "b" once when it arrived
        assertEquals(partial[0], final[0])
        assertEquals(8, final[0].items.size)
        assertEquals(7, final[1].items.size)
    }

    @Test fun pagesAreBoundedAndDuplicatesSkipped() = runBlocking {
        var calls = 0
        val prefill = YouTubeTopRowPrefill { id ->
            calls++
            // Each page repeats the row's first video and adds one new one.
            YouTubeRowPage(listOf(item("$id-0"), item("$id-new$calls")), hasMore = true)
        }
        val result = prefill.filled(listOf(row("a", 2)))
        assertEquals(YouTubeTopRowPrefill.MAX_PAGES, calls)
        assertEquals(listOf("a-0", "a-1", "a-new1", "a-new2"), result[0].items.map { it.videoId })
    }

    @Test fun aFailedRowKeepsWhatArrivedAndOthersStillFill() = runBlocking {
        var aCalls = 0
        val prefill = YouTubeTopRowPrefill { id ->
            if (id == "a") {
                if (++aCalls == 1) YouTubeRowPage(listOf(item("a-x")), hasMore = true) else throw IOException("offline")
            } else YouTubeRowPage((0 until 8).map { item("$id-n$it") }, hasMore = true)
        }
        val result = prefill.filled(listOf(row("a", 4), row("b", 4)))
        assertEquals(listOf("a-0", "a-1", "a-2", "a-3", "a-x"), result[0].items.map { it.videoId })
        assertEquals(12, result[1].items.size)
    }

    @Test fun endedOrUnknownRowsStayAsTheyAre() = runBlocking {
        val prefill = YouTubeTopRowPrefill { null }
        val rows = listOf(row("a", 4), YouTubeRow("empty", emptyList()))
        assertEquals(rows, prefill.filled(rows))
    }
}

class YouTubeTopRowPrefillViewModeTest {
    @Test fun onlyRowsSideBySideArePrefilled() {
        assertEquals(true, com.ambient.tv.ui.youtube.youtubeTopRowPrefillApplies(null))
        assertEquals(true, com.ambient.tv.ui.youtube.youtubeTopRowPrefillApplies("LANDSCAPE"))
        assertEquals(true, com.ambient.tv.ui.youtube.youtubeTopRowPrefillApplies("CINEMATIC"))
        assertEquals(false, com.ambient.tv.ui.youtube.youtubeTopRowPrefillApplies("LIST"))
        assertEquals(false, com.ambient.tv.ui.youtube.youtubeTopRowPrefillApplies("INFO_LIST"))
        assertEquals(false, com.ambient.tv.ui.youtube.youtubeTopRowPrefillApplies("WALL"))
        assertEquals(true, com.ambient.tv.ui.youtube.youtubeTopRowPrefillApplies("unknown"))
    }
}

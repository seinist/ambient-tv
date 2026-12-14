package com.ambient.tv.ui.youtube

import com.ambient.tv.youtube.YouTubeItem
import com.ambient.tv.youtube.YouTubeRow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeWarmFeedsTest {
    private fun row(id: String) = YouTubeRow(id, listOf(YouTubeItem(videoId = "v-$id", title = id)))

    @Test fun aLoadAheadOfTheVisitCountsOnlyWhileRecent() {
        YouTubeFreshThisRun.resetForTest()
        try {
            assertTrue(YouTubeFreshThisRun.first("feed:home", nowMs = 0))
            YouTubeFreshThisRun.preloaded("feed:home", nowMs = 1_000)
            assertTrue(!YouTubeFreshThisRun.first("feed:home", nowMs = 1_000 + YouTubeFreshThisRun.PRELOAD_FRESH_MS - 1))
            assertTrue(YouTubeFreshThisRun.first("feed:home", nowMs = 1_000 + YouTubeFreshThisRun.PRELOAD_FRESH_MS))
            assertTrue(YouTubeFreshThisRun.first("feed:subscriptions", nowMs = 1_000))
            // The screen's own load stays valid for the whole run.
            YouTubeFreshThisRun.loaded("feed:home")
            assertTrue(!YouTubeFreshThisRun.first("feed:home", nowMs = Long.MAX_VALUE / 2))
        } finally {
            YouTubeFreshThisRun.resetForTest()
        }
    }

    @Test fun aVisitThatArrivesFirstKeepsTheLoadForItself() {
        val feeds = YouTubeWarmFeeds()
        assertNull(feeds.claim("feed:home"))
        assertNull(feeds.begin("feed:home", 1))
        // Other feeds are unaffected.
        assertNotNull(feeds.begin("feed:subscriptions", 1))
    }

    @Test fun aRunningLoadIsHandedToTheVisitAndNotStartedTwice() {
        val feeds = YouTubeWarmFeeds()
        val flight = feeds.begin("feed:home", 1)!!
        assertNull(feeds.begin("feed:home", 1))
        assertSame(flight, feeds.claim("feed:home"))
        feeds.end("feed:home", flight, listOf(row("a")))
        assertEquals(listOf(row("a")), runBlocking { flight.done.await() })
        // Finished: a later cold visit loads on its own.
        assertNull(feeds.claim("feed:home"))
    }

    @Test fun aJoinedVisitGetsFirstRowsAndTheResultWithoutItsOwnRequest() = runBlocking {
        val feeds = YouTubeWarmFeeds()
        val flight = feeds.begin("feed:home", 7)!!
        val shown = mutableListOf<List<YouTubeRow>>()
        var fetched = false
        val firstRows = CompletableDeferred<Unit>()
        val visit = async {
            youtubeColdFeed(feeds.claim("feed:home"), 7, onRows = { shown += it; firstRows.complete(Unit) }) {
                fetched = true
                emptyList()
            }
        }
        flight.partial.value = listOf(row("a"))
        firstRows.await()
        feeds.end("feed:home", flight, listOf(row("a"), row("b")))
        assertEquals(listOf(row("a"), row("b")), visit.await())
        assertEquals(listOf(row("a")), shown.first())
        assertTrue(!fetched)
    }

    @Test fun aFailedOrForeignLoadFallsBackToTheVisitsOwnRequest() = runBlocking {
        val feeds = YouTubeWarmFeeds()
        val failed = feeds.begin("feed:home", 1)!!
        val visit = async { youtubeColdFeed(failed, 1, onRows = {}) { listOf(row("own")) } }
        yield()
        feeds.end("feed:home", failed, null)
        assertEquals(listOf(row("own")), visit.await())

        // Another account or language: never show that load's rows.
        val other = feeds.begin("feed:home", 1)!!
        assertEquals(listOf(row("own")), youtubeColdFeed(other, 2, onRows = {}) { listOf(row("own")) })
        assertEquals(listOf(row("own")), youtubeColdFeed(null, 2, onRows = {}) { listOf(row("own")) })
    }
}

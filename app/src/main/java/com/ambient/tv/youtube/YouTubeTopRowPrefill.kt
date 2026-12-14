package com.ambient.tv.youtube

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * Fills the rows on screen before a fresh feed is first shown. YouTube's first page of a TV
 * shelf often holds only a few videos; SmartTube continues such rows right after loading, and
 * so did Ambient, but only once the feed was on screen and input was quiet: the top rows
 * appeared with four tiles and filled up a moment later. Here the top [TOP_ROWS] rows below
 * [YouTubeRowPaging.INITIAL_MIN_ITEMS] get their next page(s) in parallel before publication.
 *
 * One instance belongs to one load of one scope: partial and final results of that load reuse
 * the fetched items, so a continuation page is never requested twice or lost. Rows further
 * down keep paging lazily (viewport, focus, idle prefill).
 */
internal class YouTubeTopRowPrefill(private val continueRow: suspend (String) -> YouTubeRowPage?) {
    private val lock = Mutex()
    private val extras = HashMap<String, List<YouTubeItem>>()

    suspend fun filled(rows: List<YouTubeRow>): List<YouTubeRow> = lock.withLock {
        val targets = rows.asSequence().filter { it.items.isNotEmpty() }.take(TOP_ROWS)
            .filter { row -> row.id !in extras && row.items.distinctBy { it.videoId }.size < YouTubeRowPaging.INITIAL_MIN_ITEMS }
            .toList()
        if (targets.isNotEmpty()) {
            coroutineScope { targets.map { row -> async { row.id to fill(row) } }.awaitAll() }
                .forEach { (id, items) -> extras[id] = items }
        }
        merge(rows)
    }

    private suspend fun fill(row: YouTubeRow): List<YouTubeItem> {
        val known = row.items.mapTo(HashSet()) { it.videoId }
        val added = ArrayList<YouTubeItem>()
        try {
            var pages = 0
            while (known.size < YouTubeRowPaging.INITIAL_MIN_ITEMS && pages < MAX_PAGES) {
                pages++
                val page = continueRow(row.id) ?: break
                page.items.filterTo(added) { known.add(it.videoId) }
                if (!page.hasMore) break
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // The row stays as loaded; viewport and idle paging retry it later. Pages that did
            // arrive are kept, their continuation handle has already moved past them.
            Timber.tag("youtube-rows").w("Top row %s prefill failed (%s)", row.id, error.javaClass.simpleName)
        }
        return added
    }

    private fun merge(rows: List<YouTubeRow>): List<YouTubeRow> = rows.map { row ->
        val more = extras[row.id]?.takeIf { it.isNotEmpty() } ?: return@map row
        val ids = row.items.mapTo(HashSet()) { it.videoId }
        val fresh = more.filter { ids.add(it.videoId) }
        if (fresh.isEmpty()) row else row.copy(items = (row.items + fresh).take(YouTubeRowPaging.MAX_ITEMS_PER_ROW))
    }

    companion object {
        /** Rows a TV screen shows at the top of a feed (the phone shows fewer). */
        const val TOP_ROWS = 3
        /** Continuation pages per row before the first display; more come from paging. */
        const val MAX_PAGES = 2
    }
}

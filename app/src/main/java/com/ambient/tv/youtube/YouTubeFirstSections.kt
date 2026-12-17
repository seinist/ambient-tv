package com.ambient.tv.youtube

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * Fills the screen with Home rows before a fresh Home is first shown. YouTube's first TV Home
 * section page often holds only one or two shelves; the next pages used to follow only once the
 * feed was on screen (the last rows reported themselves visible), so on a cold start one or two
 * rows appeared and the others popped in a moment later. Here further section pages are fetched
 * before publication until [SCREEN_ROWS] rows are there (at most [MAX_PAGES] pages); rows below
 * the screen keep loading on scroll as before.
 *
 * One instance belongs to one load of one scope, like [YouTubeTopRowPrefill]: partial and final
 * results of that load reuse the fetched sections, so no section page is requested twice. The
 * engine advances the scope's section key with every page, so scrolling continues after them.
 */
internal class YouTubeFirstSections(private val continueSections: suspend () -> YouTubeSectionPage?) {
    private val lock = Mutex()
    private var attempted = false
    private var extra = emptyList<YouTubeRow>()

    suspend fun filled(rows: List<YouTubeRow>): List<YouTubeRow> = lock.withLock {
        if (!attempted && rows.isNotEmpty()) {
            attempted = true
            extra = fetch(rows)
        }
        appendYouTubeSections(rows, extra)
    }

    private suspend fun fetch(rows: List<YouTubeRow>): List<YouTubeRow> {
        var combined = rows
        try {
            var pages = 0
            while (combined.count { it.items.isNotEmpty() } < SCREEN_ROWS && pages < MAX_PAGES) {
                pages++
                val page = continueSections() ?: break
                combined = appendYouTubeSections(combined, page.rows)
                if (!page.hasMore) break
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // The rows that did arrive are kept; scrolling asks for the next sections again.
            Timber.tag("youtube-rows").w("Home first sections failed (%s)", error.javaClass.simpleName)
        }
        val known = rows.mapTo(HashSet()) { it.id }
        return combined.filter { it.id !in known }
    }

    companion object {
        /** Rows a TV screen shows at once: the top rows plus the one cut by the screen edge. */
        const val SCREEN_ROWS = YouTubeTopRowPrefill.TOP_ROWS + 1
        /** Section pages before the first display; more come from scrolling. */
        const val MAX_PAGES = 2
    }
}

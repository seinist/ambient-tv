package com.ambient.tv.ui.x

import com.ambient.tv.domain.model.MediaItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XGridPendingTest {
    @Test fun firstPageLoadShowsPlaceholders() {
        assertTrue(xGridPending(XBrowseState(sectionKey = "following", loading = true), "following"))
    }

    @Test fun anotherSectionsStateShowsPlaceholdersNotItsPosts() {
        val previous = XBrowseState(sectionKey = "following", items = listOf(post("1")), loading = false)
        assertTrue(xGridPending(previous, "likes"))
        assertTrue(xGridPending(XBrowseState(sectionKey = "following", loading = false, problem = XProblem.FAILED), "likes"))
    }

    @Test fun loadedEmptyOrFailedSectionsShowTheirPanels() {
        assertFalse(xGridPending(XBrowseState(sectionKey = "following", loading = false), "following"))
        assertFalse(xGridPending(XBrowseState(sectionKey = "following", loading = false, problem = XProblem.FAILED), "following"))
        assertFalse(xGridPending(XBrowseState(sectionKey = "following", loading = true, problem = XProblem.SIGNED_OUT), "following"))
    }

    @Test fun aRefreshKeepsTheLoadedPosts() {
        assertFalse(xGridPending(XBrowseState(sectionKey = "following", items = listOf(post("1")), loading = true), "following"))
    }

    private fun post(key: String) = MediaItem(
        ratingKey = key, title = key, type = "clip", index = null,
        thumbUrl = null, artUrl = null, year = null, summary = null, tagline = null,
        durationMs = 100_000, viewOffsetMs = null, parentTitle = null, parentRatingKey = null,
        grandparentTitle = null, grandparentRatingKey = null, contentRating = null, rating = null, studio = null,
    )
}

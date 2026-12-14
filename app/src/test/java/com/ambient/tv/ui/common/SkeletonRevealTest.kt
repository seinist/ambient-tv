package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkeletonRevealTest {
    @Test fun contentThatReplacesASkeletonIsRevealedOnce() {
        val tracker = SkeletonRevealTracker(initialLoading = true)
        assertFalse(tracker.contentArrived(loading = true))
        assertTrue(tracker.contentArrived(loading = false))
        assertFalse(tracker.contentArrived(loading = false))
    }

    @Test fun aPageOpenedWithItsContentIsNotAnimated() {
        val tracker = SkeletonRevealTracker(initialLoading = false)
        assertFalse(tracker.contentArrived(loading = false))
    }

    @Test fun everyLaterReloadIsRevealedAgain() {
        val tracker = SkeletonRevealTracker(initialLoading = false)
        assertFalse(tracker.contentArrived(loading = true))
        assertTrue(tracker.contentArrived(loading = false))
        assertFalse(tracker.contentArrived(loading = true))
        assertTrue(tracker.contentArrived(loading = false))
    }

    @Test fun contentStartsPartlyVisibleAndEndsOpaque() {
        assertEquals(0.4f, skeletonRevealAlpha(0f), 0.0001f)
        assertEquals(0.7f, skeletonRevealAlpha(0.5f), 0.0001f)
        assertEquals(1f, skeletonRevealAlpha(1f), 0f)
        // A page that never loaded keeps progress 1: fully opaque, no layer effect.
        assertEquals(1f, skeletonRevealAlpha(7f), 0f)
    }
}

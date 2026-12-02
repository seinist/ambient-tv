package com.ambient.tv.ui.common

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
}

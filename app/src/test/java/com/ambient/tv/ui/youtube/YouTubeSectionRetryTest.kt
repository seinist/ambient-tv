package com.ambient.tv.ui.youtube

import com.ambient.tv.youtube.YouTubeRowPaging
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeSectionRetryTest {
    @Test fun neverFailedNeverPauses() {
        assertFalse(youtubeSectionRetryPaused(null, 0L))
        assertFalse(youtubeSectionRetryPaused(null, 5_000_000L))
        // The former start value: uptime - Long.MIN_VALUE overflowed and paused forever.
        assertFalse(youtubeSectionRetryPaused(Long.MIN_VALUE, 5_000_000L))
    }

    @Test fun aFailurePausesForTheRetryWindowOnly() {
        val failed = 1_000_000L
        assertTrue(youtubeSectionRetryPaused(failed, failed))
        assertTrue(youtubeSectionRetryPaused(failed, failed + YouTubeRowPaging.RETRY_AFTER_MS - 1))
        assertFalse(youtubeSectionRetryPaused(failed, failed + YouTubeRowPaging.RETRY_AFTER_MS))
        // A clock that went backwards does not block paging.
        assertFalse(youtubeSectionRetryPaused(failed, failed - 1))
    }
}

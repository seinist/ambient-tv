package com.ambient.tv.data.telegram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonogramThumbnailStatsTest {
    private val lines = mutableListOf<String>()
    private val stats = MonogramThumbnailStats { lines += it }

    @Test
    fun fastDownloadsOnlyAppearInTheSummary() {
        repeat(MonogramThumbnailStats.SUMMARY_EVERY - 1) {
            stats.loaded(640, foreground = true, queuedAt = 0, startedAt = 10, found = true, now = 210)
        }
        assertTrue(lines.isEmpty())
        stats.loaded(640, foreground = false, queuedAt = 0, startedAt = 10, found = false, now = 410)
        assertEquals(1, lines.size)
        assertEquals("thumbnails: 25 downloads (visible 24) median=200ms max=400ms visibleWait=10ms missing=1 failed=0", lines.single())
    }

    @Test
    fun slowDownloadsAndFloodWaitsAreLoggedOneByOne() {
        stats.loaded(320, foreground = true, queuedAt = 0, startedAt = 500, found = true, now = 2_500)
        stats.failed(640, foreground = false, queuedAt = 0, startedAt = 0, failure = TelegramFloodWaitException(17), now = 30)
        assertEquals("thumbnail slow: target=320 visible wait=500ms load=2000ms found=true", lines[0])
        assertEquals("thumbnail failed: target=640 prefetch wait=0ms load=30ms reason=FLOOD_WAIT 17 s", lines[1])
    }
}

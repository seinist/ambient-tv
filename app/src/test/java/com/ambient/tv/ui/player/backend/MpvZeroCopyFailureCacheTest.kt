package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class MpvZeroCopyFailureCacheTest {
    @Test fun failureOnlyAffectsTheSameScopeAndExpires() {
        var clock = 0L
        val cache = MpvZeroCopyFailureCache(nowMs = { clock }, ttlMs = 100L)
        cache.record("source-a/1080p")
        assertTrue(cache.contains("source-a/1080p"))
        assertFalse(cache.contains("source-a/2160p"))
        assertFalse(cache.contains("source-b/1080p"))
        assertFalse(cache.contains(null))
        clock = 100L
        assertFalse(cache.contains("source-a/1080p"))
        assertFalse(cache.any())
    }

    @Test fun boundedLruAndExplicitReset() {
        val cache = MpvZeroCopyFailureCache(nowMs = { 0L }, capacity = 2)
        cache.record("a")
        cache.record("b")
        assertTrue(cache.contains("a"))
        cache.record("c")
        assertTrue(cache.contains("a"))
        assertFalse(cache.contains("b"))
        assertTrue(cache.contains("c"))
        cache.clear()
        assertFalse(cache.any())
    }

    @Test fun failureStaysScopedToOneYouTubeVideoAndOneLibraryTitle() {
        fun yt(id: String, hdr: com.ambient.tv.ui.player.HdrStandard? = null) = com.ambient.tv.ui.player.PlaybackMetadata(
            "youtube/$id", id, source = "youtube", mediaId = id, handheldHdrStandard = hdr)
        fun lib(id: String) = com.ambient.tv.ui.player.PlaybackMetadata("player/$id", id, source = "plex", mediaId = id)
        val cache = MpvZeroCopyFailureCache(nowMs = { 0L })
        cache.record(mpvZeroCopyScope(yt("a"), "1920x1080")!!)
        assertTrue(cache.contains(mpvZeroCopyScope(yt("a"), "1920x1080")))
        // One failed video must not send every following SmartTube video to copy-back.
        assertFalse(cache.contains(mpvZeroCopyScope(yt("b"), "1920x1080")))
        assertFalse(cache.contains(mpvZeroCopyScope(yt("c", com.ambient.tv.ui.player.HdrStandard.HDR10), "3840x2160")))
        cache.record(mpvZeroCopyScope(lib("1"), "1920x1080")!!)
        assertTrue(cache.contains(mpvZeroCopyScope(lib("1"), "1920x1080")))
        assertFalse(cache.contains(mpvZeroCopyScope(lib("2"), "1920x1080")))
        assertNull(mpvZeroCopyScope(null, "1920x1080"))
    }
}

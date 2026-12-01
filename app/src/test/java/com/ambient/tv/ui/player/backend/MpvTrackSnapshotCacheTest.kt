package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class MpvTrackSnapshotCacheTest {
    private fun track(id: Int, type: String, selected: Boolean = false) =
        MpvTrack(id, type, null, null, selected)

    @Test fun stableSelectionReusesSnapshotAndTypedLists() {
        val cache = MpvTrackSnapshotCache(arrayOf("vid", "aid", "sid"))
        val selection = mapOf("vid" to "1", "aid" to "2", "sid" to null)
        val reads = mutableListOf<String>()
        var loads = 0
        fun refresh() = cache.refresh(3, { reads.add(it); selection[it] }) {
            loads++
            listOf(track(1, "video"), track(2, "audio", true), track(3, "sub"))
        }
        val first = refresh()
        repeat(100) {
            val next = refresh()
            assertSame(first, next)
            for (type in listOf("video", "audio", "sub")) assertSame(first.tracks(type), next.tracks(type))
        }
        assertEquals(1, loads)
        assertEquals(List(101) { listOf("vid", "aid", "sid") }.flatten(), reads)
        assertEquals(listOf(2), first.tracks("audio").map { it.id })
    }

    @Test fun changesInSelectionCountAndFileInvalidateWithoutMutatingPriorViews() {
        val cache = MpvTrackSnapshotCache(arrayOf("aid"))
        var aid: String? = null
        var count = 1
        var loads = 0
        fun refresh() = cache.refresh(count, { aid }) {
            loads++
            listOf(track(loads, "audio", aid != null))
        }
        val first = refresh()
        aid = "null" // distinguish an actual string from a missing property
        val second = refresh()
        assertNotSame(first, second)
        assertFalse(first.tracks("audio").single().selected)
        assertTrue(second.tracks("audio").single().selected)
        count++
        assertNotSame(second, refresh())
        cache.invalidate()
        assertEquals(4, refresh().tracks("audio").single().id)
        assertEquals(1, first.tracks("audio").single().id)
    }

    @Test fun failedReloadDoesNotPublishSelectionOrDiscardPreviousSnapshot() {
        val cache = MpvTrackSnapshotCache(arrayOf("aid"))
        val original = cache.refresh(1, { "1" }) { listOf(track(1, "audio")) }
        try {
            cache.refresh(1, { "2" }) { error("failed read") }
            fail("Expected failed read")
        } catch (_: IllegalStateException) { }
        assertSame(original, cache.refresh(1, { "1" }) { error("unnecessary reload") })
        assertEquals(2, cache.refresh(1, { "2" }) { listOf(track(2, "audio")) }.tracks("audio").single().id)
    }

    @Test fun typedViewsPreserveOrderAndUnknownTypes() {
        val tracks = listOf(track(3, "audio"), track(1, "video"), track(2, "audio"), track(9, "other"))
        val snapshot = MpvTrackSnapshot(tracks)
        for (type in listOf("audio", "video", "sub", "other", "missing")) {
            assertEquals(tracks.filter { it.type == type }, snapshot.tracks(type))
        }
    }
}

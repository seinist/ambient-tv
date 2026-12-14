package com.ambient.tv.data.browse

import org.junit.Assert.*
import org.junit.Test

class PlaybackBrowseDemandTest {
    @Test fun ordinaryTicksDoNotPublishAndPausedOwnersRemainBusy() {
        val demand = PlaybackBrowseDemand()
        demand.update(1, true, true, false, true, false)
        val buffering = demand.state.value
        assertEquals(BrowsePlaybackMode.VIDEO_ACTIVE, buffering.mode)
        repeat(10_000) { demand.update(1, true, true, true, true, false) }
        assertSame(buffering, demand.state.value)
        demand.update(1, true, true, false, false, false)
        assertEquals(BrowsePlaybackMode.VIDEO_PAUSED, demand.state.value.mode)
        assertTrue(demand.state.value.busy)
        demand.update(2, true, false, true, true, false)
        assertEquals(BrowsePlaybackMode.AUDIO_ACTIVE, demand.state.value.mode)
        demand.update(2, true, false, false, false, false)
        assertEquals(BrowsePlaybackMode.AUDIO_PAUSED, demand.state.value.mode)
        assertTrue(demand.state.value.busy)
    }

    @Test fun shortOwnershipAndReplacementCannotReuseAnIdleRevision() {
        val demand = PlaybackBrowseDemand()
        val before = demand.state.value
        demand.update(1, true, true, true, true, false)
        demand.update(2, false, false, false, false, false)
        assertFalse(demand.state.value.busy)
        assertEquals(before.revision + 2, demand.state.value.revision)
        demand.update(3, false, false, false, true, true)
        assertEquals(BrowsePlaybackMode.REPLACING, demand.state.value.mode)
        assertTrue(demand.state.value.busy)
        demand.update(4, true, true, true, true, false)
        val first = demand.state.value
        demand.update(5, true, true, true, true, false)
        assertEquals(first.revision + 1, demand.state.value.revision)
    }
}

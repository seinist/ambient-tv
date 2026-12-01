package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class VlcAudioSelectionIntentTest {
    @Test fun startupSentinelDoesNotDisableAudio() {
        val intent = VlcAudioSelectionIntent()
        assertNull(intent.restorable(null, -1))
        assertEquals(7, intent.restorable(null, 7))
        intent.remember(null, -1)
        assertNull(intent.deferred)
    }

    @Test fun lastDeferredRequestWinsEvenWithoutSurfaceSnapshot() {
        val intent = VlcAudioSelectionIntent()
        intent.defer(3)
        intent.defer(8)
        intent.remember(2, null)
        assertEquals(8, intent.deferred)
        intent.submitted()
        assertNull(intent.deferred)
        assertEquals(8, intent.restorable(8, 2))
    }

    @Test fun explicitDisableSurvivesReopenAndCanBeReversed() {
        val intent = VlcAudioSelectionIntent()
        intent.defer(-1)
        assertEquals(-1, intent.restorable(null, 2))
        intent.submitted()
        intent.acknowledge(-1, -1)
        assertEquals(-1, intent.restorable(null, -1))
        assertEquals(-1, intent.restorable(null, 2)) // default track on reopen
        intent.defer(5)
        assertEquals(5, intent.restorable(null, -1))
        intent.submitted()
        intent.acknowledge(5, 5)
        assertEquals(5, intent.restorable(null, 5))
        assertEquals(5, intent.restorable(null, -1)) // demux lost the selected ID
    }

    @Test fun refusedDisablePreservesActualTrack() {
        val intent = VlcAudioSelectionIntent()
        intent.acknowledge(-1, 4)
        assertEquals(4, intent.restorable(null, 4))
        assertEquals(4, intent.restorable(null, -1))
    }

    @Test fun pendingRequestSurvivesRepeatedOwnerReplacement() {
        val first = VlcAudioSelectionIntent()
        first.remember(12, 4)
        val second = VlcAudioSelectionIntent()
        first.restorable(null, null)?.let(second::defer)
        second.remember(null, -1)
        assertEquals(12, second.deferred)
        second.defer(6)
        second.remember(12, 4)
        assertEquals(6, second.deferred)
    }
}

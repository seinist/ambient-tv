package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class VlcTrackPresenceTest {
    @Test fun oneReadPerTrackTypeForBothDecisions() {
        var videoReads = 0
        var audioReads = 0
        val observed = vlcTrackPresence(false, false, false, true,
            videoCount = { videoReads++; 1 }, audioCount = { audioReads++; 2 })
        assertEquals(VlcTrackPresence(true, true), observed)
        assertEquals(1, videoReads)
        assertEquals(1, audioReads)
    }

    @Test fun openingRadioAndVisualizationRetainPanelPolicy() {
        assertEquals(VlcTrackPresence(true, false),
            vlcTrackPresence(false, true, false, true, { 0 }, { 0 }))
        assertEquals(VlcTrackPresence(false, true),
            vlcTrackPresence(true, false, false, true, { 0 }, { 1 }))
        assertEquals(VlcTrackPresence(false, false),
            vlcTrackPresence(true, true, true, true, { 0 }, { 0 }))
        assertEquals(VlcTrackPresence(true, true),
            vlcTrackPresence(false, false, true, true, { 1 }, { 1 }))
    }

    @Test fun retirementMustNotReadNativeTracks() {
        var reads = 0
        val observed = vlcTrackPresence(false, true, false, false,
            videoCount = { reads++; 0 }, audioCount = { reads++; 0 })
        assertEquals(VlcTrackPresence(false, true), observed)
        assertEquals(0, reads)
    }

    @Test fun failuresKeepPriorDependentDecisionButStillObserveIndependentAudio() {
        assertEquals(VlcTrackPresence(true, true),
            vlcTrackPresence(true, false, false, true, { error("video") }, { 1 }))
        assertEquals(VlcTrackPresence(false, true),
            vlcTrackPresence(false, true, false, true, { 1 }, { error("audio") }))
    }
}

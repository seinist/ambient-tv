package com.ambient.tv.ui.player.backend

import com.ambient.tv.ui.player.PlaybackOutputChangeWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvMissingAudioOutputStepTest {
    private val wait = MpvMissingAudioOutputStep.WAIT
    private val reload = MpvMissingAudioOutputStep.RELOAD
    private val giveUp = MpvMissingAudioOutputStep.GIVE_UP

    @Test fun reloadOnceThenGiveUpNoLaterThanBefore() {
        assertEquals(wait, mpvMissingAudioOutputStep(1_499, reloaded = false))
        assertEquals(reload, mpvMissingAudioOutputStep(1_500, reloaded = false))
        // The counter restarts at the reload: 1.5 s + 3.5 s = the former 5 s.
        assertEquals(wait, mpvMissingAudioOutputStep(3_499, reloaded = true))
        assertEquals(giveUp, mpvMissingAudioOutputStep(3_500, reloaded = true))
    }

    @Test fun aConfirmedDisplaySwitchAllowsOneEarlyReloadButNeverGivesUp() {
        assertEquals(reload, mpvMissingAudioOutputStep(1_500, reloaded = false, transition = true))
        assertEquals(wait, mpvMissingAudioOutputStep(60_000, reloaded = false, reloadedInTransition = true, transition = true))
        // After the window: the regular reload and fallback still follow.
        assertEquals(reload, mpvMissingAudioOutputStep(1_500, reloaded = false, reloadedInTransition = true))
        assertEquals(giveUp, mpvMissingAudioOutputStep(3_500, reloaded = true, reloadedInTransition = true))
    }

    @Test fun theWindowSettlesOnlyAfterTheConfirmedMode() {
        val window = PlaybackOutputChangeWindow(durationMs = 10_000)
        val key = "plex" to "1"
        window.begin(key, 0, television = true, personalOutput = false)
        assertFalse(window.settledFor(key, 5_000, 1_500))
        window.settle(key, 3_000)
        assertFalse(window.settledFor(key, 4_000, 1_500))
        assertTrue(window.settledFor(key, 4_500, 1_500))
        assertFalse(window.settledFor("plex" to "2", 4_500, 1_500))
        // A new switch starts unsettled again; an ended window is not "settled".
        window.begin(key, 5_000, television = true, personalOutput = false)
        assertFalse(window.settledFor(key, 7_000, 1_500))
        window.settle(key, 6_000)
        assertFalse(window.settledFor(key, 15_000, 1_500))
    }
}

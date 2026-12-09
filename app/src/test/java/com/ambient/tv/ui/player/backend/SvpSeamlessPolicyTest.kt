package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.SvpOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SVP's start: always the warm-up, which the filter runs only where it can. */
class SvpSeamlessPolicyTest {
    private fun filter(seamless: Int) = mpvSvpFilter("balanced", 23.976, 59.94, SvpOptions(), 1920, 1080, seamless = seamless)!!

    @Test fun defaultFilterIsUnchangedAndLevelsAreAppended() {
        assertFalse("seamless" in filter(0))
        assertEquals(filter(0) + ":seamless=1", filter(1))
        assertEquals(filter(0) + ":seamless=2", filter(2))
        assertEquals(filter(0), filter(7))
    }

    @Test fun levelNeedsTheNativeOptionAndARestartableSource() {
        val on = SvpOptions()
        assertEquals(3, svpSeamlessLevel(on, nativeSupported = true, restartable = true, warmSupported = true))
        assertEquals(0, svpSeamlessLevel(on, nativeSupported = false, restartable = true, warmSupported = true))
        // Live TV cannot restart at the attach point; holding would let the audio run ahead.
        assertEquals(0, svpSeamlessLevel(on, nativeSupported = true, restartable = false, warmSupported = true))
        // There is no choice any more: every stored level reads as the warm-up.
        listOf(0, 1, 2, 3, 9).forEach { assertEquals(SvpOptions.SVP_SEAMLESS_WARM, SvpOptions(seamless = it).normalized().seamless) }
        // The quality probe must not change how the start is handled.
        assertEquals(SvpOptions.SVP_SEAMLESS_WARM, svpProbeOptions(SvpOptions(seamless = 1)).seamless)
    }

    @Test fun restartOnlyForASeamlessAttachInRunningPlayback() {
        val plain = filter(0)
        val held = filter(1)
        assertTrue(svpSeamlessNeedsRestart(null, held, awaitingStart = false, seeking = false))
        assertTrue(svpSeamlessNeedsRestart(plain, held, awaitingStart = false, seeking = false))
        // Before the first picture and during a seek the player already waits for video.
        assertFalse(svpSeamlessNeedsRestart(null, held, awaitingStart = true, seeking = false))
        assertFalse(svpSeamlessNeedsRestart(null, held, awaitingStart = false, seeking = true))
        assertFalse(svpSeamlessNeedsRestart(held, held, awaitingStart = false, seeking = false))
        assertFalse(svpSeamlessNeedsRestart(held, null, awaitingStart = false, seeking = false))
        assertFalse(svpSeamlessNeedsRestart(null, plain, awaitingStart = false, seeking = false))
    }

    @Test fun warmUpLevelNeedsItsOwnFeatureAndNeverHoldsOnTheHostPath() {
        assertEquals(filter(0) + ":seamless=3", filter(3))
        assertEquals(3, SvpOptions(seamless = 3).normalized().seamless)
        val warm = SvpOptions(seamless = 3)
        assertEquals(3, svpSeamlessLevel(warm, nativeSupported = true, restartable = true, warmSupported = true))
        // An engine module without the warm-up runs it as "seamless with buffer".
        assertEquals(2, svpSeamlessLevel(warm, nativeSupported = true, restartable = true, warmSupported = false))
        assertEquals(0, svpSeamlessLevel(warm, nativeSupported = true, restartable = false, warmSupported = true))

        val host = filter(3)
        val resident = mpvSvpFilter("balanced", 23.976, 59.94, SvpOptions(hardwareResident = true), 1920, 1080,
            hardwareResident = true, seamless = 3)!!
        assertTrue(":hwresident=1" in resident)
        assertFalse(svpSeamlessHolds(host))
        assertTrue(svpSeamlessHolds(resident))
        assertTrue(svpSeamlessHolds(filter(1)) && svpSeamlessHolds(filter(2)))
        assertFalse(svpSeamlessHolds(filter(0)))
        // Originals play during the warm-up: attaching it in running playback needs no restart.
        assertFalse(svpSeamlessNeedsRestart(filter(0), host, awaitingStart = false, seeking = false))
        // The resident path has no warm-up and holds like level 2.
        assertTrue(svpSeamlessNeedsRestart(null, resident, awaitingStart = false, seeking = false))
    }

    @Test fun changingTheLevelReplacesTheHeldFilter() {
        assertEquals(filter(1), mpvSvpHeldFilter(filter(0), filter(1), inputsTransient = false))
        assertEquals(filter(1), mpvSvpHeldFilter(filter(0), filter(1), inputsTransient = true))
        assertEquals(filter(1), mpvSvpHeldFilter(filter(1), null, inputsTransient = true))
        assertNull(mpvSvpHeldFilter(filter(1), null, inputsTransient = false))
    }

    @Test fun storedQualityVerdictsAreBoundedAndRemovable() {
        var stored = ""
        repeat(40) { stored = SvpSessionMemory.storedWith(stored, "key$it") }
        val keys = SvpSessionMemory.storedKeys(stored)
        assertEquals(32, keys.size)
        assertEquals("key39", keys.last())
        assertFalse("key0" in keys)
        // Storing a known key again moves it to the end instead of duplicating it.
        assertEquals(32, SvpSessionMemory.storedKeys(SvpSessionMemory.storedWith(stored, "key20")).size)
        assertFalse("key20" in SvpSessionMemory.storedKeys(SvpSessionMemory.storedWithout(stored, "key20")))
        assertTrue(SvpSessionMemory.storedKeys("").isEmpty())
    }

    @Test fun restartMarksMeasureFromTheFirstRequestOfABurst() {
        var now = 1_000L
        val marks = SvpRestartMarks { now }
        marks.requested("seek")
        now = 1_200L
        marks.requested("seek")
        assertEquals(SvpRestartMarks.Mark("seek", 500L, 1_500L), marks.restarted(1_500L, "start"))
        // Nothing announced: the file's own start, without a measured wait.
        assertEquals(SvpRestartMarks.Mark("start", -1L, 2_000L), marks.restarted(2_000L, "start"))
    }
}

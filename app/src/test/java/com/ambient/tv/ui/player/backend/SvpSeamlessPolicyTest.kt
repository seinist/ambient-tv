package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.SvpOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The optional seamless SVP start: off by default and only where it can hide the start. */
class SvpSeamlessPolicyTest {
    private fun filter(seamless: Int) = mpvSvpFilter("balanced", 23.976, 59.94, SvpOptions(), 1920, 1080, seamless = seamless)!!

    @Test fun defaultFilterIsUnchangedAndLevelsAreAppended() {
        assertFalse("seamless" in filter(0))
        assertEquals(filter(0) + ":seamless=1", filter(1))
        assertEquals(filter(0) + ":seamless=2", filter(2))
        assertEquals(filter(0), filter(7))
    }

    @Test fun levelNeedsTheNativeOptionAndARestartableSource() {
        val on = SvpOptions(seamless = 2)
        assertEquals(0, svpSeamlessLevel(SvpOptions(), nativeSupported = true, restartable = true))
        assertEquals(2, svpSeamlessLevel(on, nativeSupported = true, restartable = true))
        assertEquals(0, svpSeamlessLevel(on, nativeSupported = false, restartable = true))
        // Live TV cannot restart at the attach point; holding would let the audio run ahead.
        assertEquals(0, svpSeamlessLevel(on, nativeSupported = true, restartable = false))
        assertEquals(0, SvpOptions(seamless = 9).normalized().seamless)
        // The quality probe must not change how the start is handled.
        assertEquals(2, svpProbeOptions(on).seamless)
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

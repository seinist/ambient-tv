package com.ambient.tv.ui.player

import com.ambient.tv.data.local.SvpOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SvpExperimentalTest {
    private val all = SvpExperimentalFeatures(hdrTwoPass = true, seamless = true, seamlessWarm = true,
        gpuMotion = true, parallel = true, codecVectors = true)

    @Test
    fun defaultsCountNothing() {
        assertEquals(0, svpExperimentalActiveCount(SvpOptions(), all))
    }

    @Test
    fun countsOnlyOfferedOptions() {
        val on = SvpOptions(gpuMotion = true, parallel = true, codecVectors = true)
        assertEquals(3, svpExperimentalActiveCount(on, all))
        // An option the player does not offer is not reported as on.
        assertEquals(1, svpExperimentalActiveCount(on, SvpExperimentalFeatures(parallel = true)))
    }

    @Test
    fun entryOnlyWithSomethingToOffer() {
        assertFalse(SvpExperimentalFeatures().any)
        // Warm-up is a variant of the seamless start, not an entry of its own.
        assertFalse(SvpExperimentalFeatures(seamlessWarm = true).any)
        assertTrue(SvpExperimentalFeatures(hdrTwoPass = true).any)
        assertTrue(SvpExperimentalFeatures(frameModeResident = true).any)
        assertEquals(1, svpExperimentalActiveCount(SvpOptions(frameModeResident = true), SvpExperimentalFeatures(frameModeResident = true)))
        assertEquals(0, svpExperimentalActiveCount(SvpOptions(frameModeResident = true), SvpExperimentalFeatures()))
    }
}

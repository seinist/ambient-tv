package com.ambient.tv.ui.common

import com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioVisualizerModesTest {
    @Test
    fun offersOnlyWhatTheDeviceCanShow() {
        assertEquals(listOf("projectm", SHADERTOY_MODE, "spectrum", "off"), audioVisualizerModes(projectM = true, shadertoy = true, withCover = false))
        assertEquals(listOf("spectrum", "off"), audioVisualizerModes(projectM = false, shadertoy = false, withCover = false))
    }

    @Test
    fun coverLeadsForPlayersWithArtworkMode() {
        assertEquals(listOf("cover", "projectm", "spectrum", "off"), audioVisualizerModes(projectM = true, shadertoy = false, withCover = true))
    }
}

package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderSampleSpeedTest {
    @Test fun onlyNormalSpeedIsJudgedForFrameDrops() {
        assertTrue(renderSampleSpeedNormal(1.0))
        assertTrue(renderSampleSpeedNormal(1.004))
        for (speed in listOf(0.5, 0.75, 1.25, 1.5, 2.0)) assertFalse(renderSampleSpeedNormal(speed))
    }
}

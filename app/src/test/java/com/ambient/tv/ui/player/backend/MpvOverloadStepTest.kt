package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Test

class MpvOverloadStepTest {
    @Test
    fun svpQualityStepsDownFirst() {
        assertEquals(MpvOverloadStep.SVP, mpvOverloadStep(true, true, true, true, false))
    }

    @Test
    fun cheaperExtrasGoBeforeSvp() {
        assertEquals(MpvOverloadStep.SHARPENING, mpvOverloadStep(true, false, true, true, false))
        assertEquals(MpvOverloadStep.OPTIONS, mpvOverloadStep(true, false, false, true, false))
        assertEquals(MpvOverloadStep.SVP, mpvOverloadStep(true, false, false, false, true))
    }

    @Test
    fun withoutSvpTheOrderIsUnchanged() {
        assertEquals(MpvOverloadStep.SHARPENING, mpvOverloadStep(false, false, true, true, true))
        assertEquals(MpvOverloadStep.OPTIONS, mpvOverloadStep(false, false, false, true, true))
        assertEquals(MpvOverloadStep.HDR, mpvOverloadStep(false, false, false, false, true))
        assertEquals(MpvOverloadStep.NONE, mpvOverloadStep(false, false, false, false, false))
    }
}

package com.ambient.tv.ui.player

import com.ambient.tv.ui.player.backend.SvpInactiveReason
import com.ambient.tv.ui.player.backend.SvpState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quick area, SVP page and summary rows mark the same SVP state. */
class SvpSelectorMarkTest {
    private val running = SvpState("balanced", sourceFps = 23.976, targetFps = 60.0)

    @Test fun runningOrSwitchedOffSvpIsUnmarked() {
        assertEquals(SvpSelectorMark.NONE, svpSelectorMark("balanced", running, null))
        assertEquals(SvpSelectorMark.NONE, svpSelectorMark("balanced", null, null))
        assertEquals(SvpSelectorMark.NONE, svpSelectorMark("off", running.copy(reason = SvpInactiveReason.OVERLOAD), null))
        assertFalse(svpStatusWarning("balanced", running, null))
    }

    @Test fun overloadProtectionMarksEverySelectorInactive() {
        val overloaded = running.copy(reason = SvpInactiveReason.OVERLOAD)
        assertEquals(SvpSelectorMark.INACTIVE, svpSelectorMark("balanced", overloaded, null))
        assertTrue(svpStatusWarning("balanced", overloaded, null))
        for (reason in listOf(SvpInactiveReason.PASSTHROUGH, SvpInactiveReason.TIMING, SvpInactiveReason.FORMAT,
                SvpInactiveReason.NOT_NEEDED, SvpInactiveReason.RESOLUTION)) {
            assertEquals(reason.name, SvpSelectorMark.INACTIVE, svpSelectorMark("quality", running.copy(reason = reason), null))
        }
    }

    @Test fun warmingUpIsMarkedButNoWarning() {
        val starting = running.copy(reason = SvpInactiveReason.STARTING)
        assertEquals(SvpSelectorMark.STARTING, svpSelectorMark("balanced", starting, null))
        assertFalse(svpStatusWarning("balanced", starting, null))
    }

    @Test fun unavailabilityWinsOverTheLiveState() {
        assertEquals(SvpSelectorMark.UNAVAILABLE, svpSelectorMark("balanced", running, SvpInactiveReason.PERFORMANCE_MODE))
        assertEquals(SvpSelectorMark.UNAVAILABLE, svpSelectorMark("balanced", running.copy(reason = SvpInactiveReason.HDR), null))
        assertTrue(svpStatusWarning("balanced", null, SvpInactiveReason.ENGINE))
    }
}

package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SvpStatusTest {
    private val run = SvpDecision.Run(23.976, 60.0)

    private fun state(
        mode: String = "balanced", custom: Boolean = false, unavailable: SvpInactiveReason? = null,
        overloaded: Boolean = false, decision: SvpDecision = run, inChain: Boolean = true,
        runtime: SvpInactiveReason? = null, backend: Int = 0,
    ) = svpState(mode, custom, unavailable, overloaded, decision, inChain, runtime, backend)

    @Test fun activeShowsRatesPresetAndBackend() {
        assertEquals("23.976 → 60 fps · balanced", formatSvpStatus(state()))
        assertEquals("23.976 → 60 fps · custom · Vulkan", formatSvpStatus(state(custom = true, backend = 2)))
        assertTrue(state()!!.active)
        assertEquals("23.976 → 60 fps · balanced · Vulkan · Copy-back", formatSvpStatus(state(backend = 2)!!.copy(transport = "host-i420")))
        assertEquals("23.976 → 60 fps · balanced · Vulkan · Zero-Copy", formatSvpStatus(state(backend = 2)!!.copy(transport = "hardware-resident")))
        assertNull(svpTransportLabel("unknown"))
    }

    @Test fun inactiveSaysWhyInPriorityOrder() {
        assertNull(state(mode = "off"))
        assertEquals("unavailable (HDR)", formatSvpStatus(state(unavailable = SvpInactiveReason.HDR, overloaded = true)))
        assertEquals("off (load)", formatSvpStatus(state(overloaded = true, runtime = SvpInactiveReason.FORMAT)))
        assertEquals("off (source > 30 fps)", formatSvpStatus(state(decision = SvpDecision.Skip(SvpInactiveReason.SOURCE_RATE_LIMIT))))
        assertEquals("passthrough (format)", formatSvpStatus(state(runtime = SvpInactiveReason.FORMAT)))
        assertEquals("passthrough (timing)", formatSvpStatus(state(runtime = SvpInactiveReason.TIMING)))
        assertEquals("starting", formatSvpStatus(state(inChain = false)))
        assertEquals("not needed (source ≥ target)", formatSvpStatus(state(decision = SvpDecision.Skip(SvpInactiveReason.NOT_NEEDED))))
        assertFalse(state(runtime = SvpInactiveReason.PASSTHROUGH)!!.active)
    }

    @Test fun ratesNeedBothValues() {
        assertNull(svpRates(null, 60.0))
        assertNull(svpRates(0.0, 60.0))
        assertEquals("25 → 50 fps", svpRates(25.0, 50.0))
    }

    @Test fun badgeOnlyWhileInterpolating() {
        assertEquals("SVP 23.976 → 60", svpBadgeLabel(state()))
        assertEquals("SVP 25 → 50", svpBadgeLabel(state(decision = SvpDecision.Run(25.0, 50.0), backend = 2)))
        assertNull(svpBadgeLabel(null))
        assertNull(svpBadgeLabel(state(mode = "off")))
        for (reason in SvpInactiveReason.entries) {
            assertNull(reason.name, svpBadgeLabel(SvpState("balanced", reason = reason, sourceFps = 25.0, targetFps = 50.0)))
        }
        // Transient timing gap and a filter that is not attached yet also hide the chip.
        assertNull(svpBadgeLabel(state(runtime = SvpInactiveReason.TIMING)))
        assertNull(svpBadgeLabel(state(inChain = false)))
    }

    @Test fun badgeWithoutKnownRatesSaysSvp() {
        assertEquals("SVP", svpBadgeLabel(SvpState("balanced")))
        assertEquals("SVP", svpBadgeLabel(SvpState("balanced", sourceFps = 0.0, targetFps = 60.0)))
        assertEquals("SVP", svpBadgeLabel(SvpState("balanced", sourceFps = 24.0, targetFps = Double.NaN)))
    }

    @Test fun compactHandheldBadgeShowsTargetRateOnly() {
        assertEquals("SVP 60", svpBadgeLabel(state(), compact = true))
        assertEquals("SVP 59.94", svpBadgeLabel(SvpState("balanced", sourceFps = 23.976, targetFps = 59.94), compact = true))
        assertEquals("SVP", svpBadgeLabel(SvpState("balanced", sourceFps = 24.0, targetFps = Double.NaN), compact = true))
        assertNull(svpBadgeLabel(state(runtime = SvpInactiveReason.TIMING), compact = true))
        assertNull(svpBadgeLabel(null, compact = true))
    }
}

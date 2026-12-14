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

    @Test fun badgeWhileInterpolatingOrWarmingUp() {
        assertEquals("SVP 23.976 → 60", svpBadgeLabel(state()))
        assertFalse(svpBadgeWarming(state()))
        assertEquals("SVP 25 → 50", svpBadgeLabel(state(decision = SvpDecision.Run(25.0, 50.0), backend = 2)))
        assertNull(svpBadgeLabel(null))
        assertNull(svpBadgeLabel(state(mode = "off")))
        for (reason in SvpInactiveReason.entries - SvpInactiveReason.STARTING) {
            assertNull(reason.name, svpBadgeLabel(SvpState("balanced", reason = reason, sourceFps = 25.0, targetFps = 50.0)))
        }
        // A transient timing gap hides the chip.
        assertNull(svpBadgeLabel(state(runtime = SvpInactiveReason.TIMING)))
        // Warming up (filter being attached, or reporting its start): shown, pulsing.
        assertEquals("SVP 23.976 → 60", svpBadgeLabel(state(inChain = false)))
        assertTrue(svpBadgeWarming(state(inChain = false)))
        assertTrue(svpBadgeWarming(state(runtime = SvpInactiveReason.STARTING)))
        assertEquals("SVP 60", svpBadgeLabel(state(runtime = SvpInactiveReason.STARTING), compact = true))
        // Without a planned run (no target rate) there is nothing to announce.
        assertNull(svpBadgeLabel(SvpState("balanced", reason = SvpInactiveReason.STARTING)))
        assertFalse(svpBadgeWarming(SvpState("balanced", reason = SvpInactiveReason.STARTING, targetFps = Double.NaN)))
        // Load or format problems beat the start: no chip.
        assertNull(svpBadgeLabel(state(overloaded = true, inChain = false)))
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

    @Test fun smoothingChipMirrorsTheSvpChip() {
        assertEquals("Glättung 23.976 → 60", smoothingBadgeLabel("Glättung", 23.976 to 60.0))
        assertEquals("Glättung 60", smoothingBadgeLabel("Glättung", 23.976 to 60.0, compact = true))
        org.junit.Assert.assertNull(smoothingBadgeLabel("Glättung", null))
        org.junit.Assert.assertNull(smoothingBadgeLabel("Glättung", 0.0 to 60.0))
        org.junit.Assert.assertNull(smoothingBadgeLabel("Glättung", 24.0 to Double.NaN))
    }
}

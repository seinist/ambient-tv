package com.ambient.tv.moonlight

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonlightProofReuseTest {
    @Test fun queuedProofMustStillOutliveTheNextRound() {
        assertTrue(moonlightBackgroundProofReusable(stamped = 48_000, now = 50_000))
        assertFalse(moonlightBackgroundProofReusable(stamped = 1_000, now = 50_000))
    }

    @Test fun reusedProofOutlivesTheNextRoundAndItsProbe() {
        val window = MOONLIGHT_PROBE_TTL_MS - MOONLIGHT_PROBE_INTERVAL_MS - MOONLIGHT_PROBE_RENEW_MARGIN_MS
        assertTrue(window > 0)
        assertTrue(moonlightBackgroundProofReusable(1_000, 1_000 + window - 1))
        assertFalse(moonlightBackgroundProofReusable(1_000, 1_000 + window))
        // The next round starts one interval later and still has the margin for its own probe.
        assertTrue(window + MOONLIGHT_PROBE_INTERVAL_MS + MOONLIGHT_PROBE_RENEW_MARGIN_MS <= MOONLIGHT_PROBE_TTL_MS)
    }

    @Test fun missingOrFutureProofIsNotReused() {
        assertFalse(moonlightBackgroundProofReusable(null, 1_000))
        assertFalse(moonlightBackgroundProofReusable(-1, 1_000))
        assertFalse(moonlightBackgroundProofReusable(2_000, 1_000))
    }
}

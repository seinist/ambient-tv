package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class MpvDropCounterContinuityTest {
    @Test fun independentCounterResetCannotHideBehindIncreasingSum() {
        val c = MpvDropCounterContinuity()
        assertTrue(c.observe(10.0, 100.0))
        assertTrue(c.observe(11.0, 101.0))
        assertFalse(c.observe(0.0, 200.0))
        assertTrue(c.observe(1.0, 201.0))
        assertFalse(c.observe(300.0, 0.0))
        assertTrue(c.observe(301.0, 1.0))
    }

    @Test fun stableMissingCounterStillSupportsSamplingButAvailabilityChangesReset() {
        val c = MpvDropCounterContinuity()
        assertFalse(c.observe(Double.NaN, Double.NaN))
        assertTrue(c.observe(Double.NaN, 0.0))
        assertTrue(c.observe(-1.0, 1.0))
        assertFalse(c.observe(0.0, 2.0))
        assertTrue(c.observe(1.0, 3.0))
        assertFalse(c.observe(2.0, Double.POSITIVE_INFINITY))
        assertTrue(c.observe(3.0, Double.NaN))
        assertFalse(c.observe(Double.NaN, Double.NaN))
        assertTrue(c.observe(0.0, 0.0))
    }

    @Test fun explicitInvalidationAndOverflowDoNotMixWindows() {
        val c = MpvDropCounterContinuity()
        assertTrue(c.observe(100.0, 100.0))
        c.reset()
        assertTrue(c.observe(0.0, 0.0))
        assertFalse(c.observe(Double.MAX_VALUE, Double.MAX_VALUE))
        assertTrue(c.observe(1.0, 2.0))
        assertFalse(c.observe(Long.MAX_VALUE.toDouble(), 2.0))
        assertTrue(c.observe(0.0, 0.0))
    }

    @Test fun transitionsMatchIndependentReference() {
        val values = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0, -0.0, 0.0, 1.0, 100.0, Double.MAX_VALUE)
        fun normalized(v: Double) = v.takeIf { it.isFinite() && it >= 0 }
        for (r in values) for (d in values) for (nr in values) for (nd in values) {
            val c = MpvDropCounterContinuity()
            fun usable(a: Double?, b: Double?): Boolean = (a != null || b != null) &&
                (a?.toLong() ?: 0L) <= Long.MAX_VALUE - (b?.toLong() ?: 0L)
            val a = normalized(r); val b = normalized(d)
            val x = normalized(nr); val y = normalized(nd)
            val first = usable(a, b)
            assertEquals(first, c.observe(r, d))
            fun monotonic(old: Double?, next: Double?) = if (old == null) next == null else next != null && next >= old
            val second = usable(x, y) && (!first || (monotonic(a, x) && monotonic(b, y)))
            assertEquals(second, c.observe(nr, nd))
        }
    }
}

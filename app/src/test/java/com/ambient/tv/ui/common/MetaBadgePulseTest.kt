package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class MetaBadgePulseTest {
    @Test
    fun `the shared pulse spans accent to plain once per cycle`() {
        val low = SkeletonPulseCurve.REST_ALPHA - SkeletonPulseCurve.AMPLITUDE
        val high = SkeletonPulseCurve.REST_ALPHA + SkeletonPulseCurve.AMPLITUDE
        assertEquals(0f, metaBadgePulseMix(low), 1e-4f)
        assertEquals(0.5f, metaBadgePulseMix(SkeletonPulseCurve.REST_ALPHA), 1e-4f)
        assertEquals(1f, metaBadgePulseMix(high), 1e-4f)
        // Every value the curve produces maps inside 0..1.
        (0L until SkeletonPulseCurve.PERIOD_MS step 50).forEach {
            val mix = metaBadgePulseMix(SkeletonPulseCurve.alpha(it))
            check(mix in 0f..1f) { "$it -> $mix" }
        }
        assertEquals(0f, metaBadgePulseMix(0f), 0f)
        assertEquals(1f, metaBadgePulseMix(5f), 0f)
    }
}

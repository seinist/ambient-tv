package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Test

class MpvSvpRefreshSignatureTest {
    @Test fun matchesPreviousStringSignatureThroughTransitions() {
        val actual = MpvSvpRefreshSignature()
        var previous: String? = null
        val rates = listOf(null, 0.0, -0.0, 23.976, 25.0, 50.0, 59.94, 60.0, Double.NaN)
        val sizes = listOf(0 to 0, 1920 to 0, 0 to 1080, -1 to 720, 1920 to 1080, 3840 to 2160)
        fun compare(enabled: Boolean, allowed: Boolean, source: Double?, target: Double?, w: Int, h: Int) {
            val size = if (w > 0 && h > 0) w to h else null
            val expected = if (enabled) "$allowed:$source:$target:$size" else "off"
            assertEquals(expected != previous, actual.update(enabled, allowed, source, target, w, h))
            previous = expected
        }
        for (enabled in listOf(false, true, false, true)) {
            for (allowed in listOf(false, true)) for (source in rates) for (target in rates) for ((w, h) in sizes) {
                compare(enabled, allowed, source, target, w, h)
                compare(enabled, allowed, source, target, w, h)
            }
        }
        actual.reset()
        previous = null
        compare(true, true, 25.0, 60.0, 1920, 1080)
        compare(true, true, 25.0, 60.0, 1920, 1080)
    }
}

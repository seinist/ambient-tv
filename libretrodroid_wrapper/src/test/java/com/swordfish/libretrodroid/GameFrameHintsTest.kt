package com.swordfish.libretrodroid

import org.junit.Assert.assertEquals
import org.junit.Test

class GameFrameHintsTest {
    @Test fun targetIsOneDisplayRefresh() {
        assertEquals(16_666_666L, GameFrameHints.targetNanos(60f))
        assertEquals(20_000_000L, GameFrameHints.targetNanos(50f))
        assertEquals(8_333_333L, GameFrameHints.targetNanos(120f))
    }

    @Test fun unknownOrImplausibleRatesCountAsSixtyHertz() {
        for (rate in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, 1000f)) {
            assertEquals(16_666_666L, GameFrameHints.targetNanos(rate))
        }
    }
}

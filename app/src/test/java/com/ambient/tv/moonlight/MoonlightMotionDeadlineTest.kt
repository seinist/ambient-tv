package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightMotionDeadlineTest {
    @Test fun finalSampleGetsDeferredUntilHostDeadlineRatherThanDiscarded() {
        assertEquals(0L, moonlightMotionWaitNanos(100, 0, 10_000_000))
        assertEquals(7_000_000L, moonlightMotionWaitNanos(100, 10_000_000, 13_000_000))
        assertEquals(0L, moonlightMotionWaitNanos(100, 10_000_000, 20_000_000))
        assertEquals(0L, moonlightMotionWaitNanos(100, 10_000_000, 25_000_000))
    }
}

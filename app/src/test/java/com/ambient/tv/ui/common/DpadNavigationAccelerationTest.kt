package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class DpadNavigationAccelerationTest {
    @Test
    fun singlePressesAndEarlyRepeatsStayPrecise() {
        assertEquals(1, dpadNavigationRepeatSteps(0))
        assertEquals(1, dpadNavigationRepeatSteps(7))
        assertEquals(1, dpadNavigationRepeatSteps(14))
    }

    @Test
    fun heldDirectionAcceleratesLogarithmicallyAndIsBounded() {
        assertEquals(2, dpadNavigationRepeatSteps(15))
        assertEquals(3, dpadNavigationRepeatSteps(31))
        assertEquals(4, dpadNavigationRepeatSteps(63))
        assertEquals(4, dpadNavigationRepeatSteps(Int.MAX_VALUE))
    }

    @Test
    fun integerThresholdsMatchPreviousLogarithmicPolicy() {
        val values = (-100..1000).toList() + listOf(Int.MIN_VALUE, Int.MAX_VALUE, 1024, 65536)
        for (repeat in values) {
            val previous = if (repeat < 15) 1 else
                (1 + kotlin.math.log2((repeat.toDouble() + 1.0) / 8.0).toInt()).coerceIn(1, 4)
            assertEquals(previous, dpadNavigationRepeatSteps(repeat))
        }
    }
}

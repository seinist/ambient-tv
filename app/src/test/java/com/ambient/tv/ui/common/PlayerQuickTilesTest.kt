package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerQuickTilesTest {
    @Test
    fun aTileStepsToTheNextValueAndWrapsRound() {
        assertEquals("b", nextQuickValue(listOf("a", "b", "c"), "a"))
        assertEquals("a", nextQuickValue(listOf("a", "b", "c"), "c"))
        assertEquals("a", nextQuickValue(listOf("a", "b", "c"), "unknown"))
        assertEquals("x", nextQuickValue(emptyList(), "x"))
    }

    @Test
    fun speedGoesFasterThenBackToTheSlowest() {
        assertEquals(1.25f, nextQuickSpeed(1f), 0.001f)
        assertEquals(0.5f, nextQuickSpeed(2f), 0.001f)
        assertEquals(1f, nextQuickSpeed(0.8f), 0.001f)
        assertEquals("1×", quickSpeedLabel(1f))
        assertEquals("1.5×", quickSpeedLabel(1.5f))
    }
}

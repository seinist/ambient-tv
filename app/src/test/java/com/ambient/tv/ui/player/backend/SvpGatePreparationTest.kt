package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class SvpGatePreparationTest {
    @Test fun preparationStartsOnceAndDoesNotEnableUntilReady() {
        val gate = SvpGatePreparation()
        val applied = mutableListOf<Boolean>()
        val apply: (Boolean) -> Unit = { applied.add(it) }
        assertFalse(gate.request(false, apply))
        assertTrue(gate.request(true, apply))
        repeat(10) { assertFalse(gate.request(true, apply)) }
        assertFalse(gate.enabled)
        assertTrue(applied.isEmpty())
        gate.finished(true, apply)
        assertTrue(gate.enabled)
        assertEquals(listOf(true), applied)
        assertFalse(gate.request(false, apply))
        assertFalse(gate.enabled)
        assertFalse(gate.request(true, apply))
        assertTrue(gate.enabled)
        assertEquals(listOf(true, false, true), applied)
    }

    @Test fun disabledProfileWinsOverLatePreparation() {
        val gate = SvpGatePreparation()
        val applied = mutableListOf<Boolean>()
        val apply: (Boolean) -> Unit = { applied.add(it) }
        assertTrue(gate.request(true, apply))
        gate.request(false, apply)
        gate.finished(true, apply)
        assertFalse(gate.enabled)
        assertTrue(applied.isEmpty())
    }

    @Test fun unavailableRuntimeDoesNotCauseRepeatedDiskProbes() {
        val gate = SvpGatePreparation()
        val apply: (Boolean) -> Unit = { fail("Unavailable library must not be invoked") }
        assertTrue(gate.request(true, apply))
        gate.finished(false, apply)
        repeat(10) { assertFalse(gate.request(true, apply)) }
        assertFalse(gate.enabled)
    }
}

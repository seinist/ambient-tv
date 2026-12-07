package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class VlcAspectDebounceTest {
    @Test fun initialAndStableGeometry() {
        val state = VlcAspectDebounce()
        assertEquals(1.5f, state.observe(1.5f, null)!!, 0f)
        assertEquals(VlcAspectDebounce.FAST_MS, state.pollIntervalMs)
        assertNull(state.observe(1.501f, 1.5f))
        assertEquals(VlcAspectDebounce.STABLE_MS, state.pollIntervalMs)
    }

    @Test fun changedGeometryNeedsThreeConsecutiveSamples() {
        val state = VlcAspectDebounce()
        assertNull(state.observe(1.33f, 1.78f))
        assertEquals(VlcAspectDebounce.FAST_MS, state.pollIntervalMs)
        assertNull(state.observe(1.331f, 1.78f))
        assertEquals(1.33f, state.observe(1.33f, 1.78f)!!, 0f)
    }

    @Test fun missingOrRevertedGeometryBreaksDebounce() {
        val state = VlcAspectDebounce()
        repeat(2) { assertNull(state.observe(1.33f, 1.78f)) }
        assertNull(state.observe(Float.NaN, 1.78f))
        repeat(2) { assertNull(state.observe(1.33f, 1.78f)) }
        assertNull(state.observe(1.78f, 1.78f))
        repeat(2) { assertNull(state.observe(1.33f, 1.78f)) }
        assertEquals(1.33f, state.observe(1.33f, 1.78f)!!, 0f)
    }

    @Test fun resetDropsPreviousGenerationPendingSamples() {
        val state = VlcAspectDebounce()
        repeat(2) { assertNull(state.observe(1.33f, 1.78f)) }
        state.reset()
        repeat(2) { assertNull(state.observe(1.33f, 1.78f)) }
        assertEquals(1.33f, state.observe(1.33f, 1.78f)!!, 0f)
    }

    @Test fun revisionsDoNotResetGenerationAndCloseIsSticky() {
        val initial = VlcGeometrySignal()
        val event = initial.next(false)
        assertEquals(1L, event.revision)
        assertEquals(initial.generation, event.generation)
        val reset = event.next(true)
        assertEquals(1L, reset.generation)
        assertTrue(reset.next(true, true).next(false).closed)
        assertTrue(event.acceptsSampleFrom(initial))
        assertFalse(reset.acceptsSampleFrom(event))
        assertFalse(reset.next(false, true).acceptsSampleFrom(reset))
    }
}

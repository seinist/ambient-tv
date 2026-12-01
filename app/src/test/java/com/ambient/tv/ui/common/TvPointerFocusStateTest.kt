package com.ambient.tv.ui.common

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPointerFocusStateTest {
    @Test fun stationaryPointerCannotUndoKeysEvenWhenAnotherControlEntersItsPosition() {
        val state = TvPointerFocusState()
        assertTrue(state.onPointer(200f, 400f, entered = true))
        state.onKeyInput()
        repeat(20) {
            assertFalse(state.onPointer(200f, 400f, entered = true))
            assertFalse(state.onPointer(200.2f, 399.8f, entered = false))
        }
        assertTrue(state.onPointer(204f, 400f, entered = false))
        assertTrue(state.onPointer(204f, 400f, entered = true))
        state.onKeyInput()
        assertFalse(state.onPointer(204f, 400f, entered = true))
        assertTrue(state.onPointer(204f, 400f, entered = false, pressed = true))
    }

    @Test fun primitiveCoordinatesMatchNullableReferenceAcrossInterleavedEvents() {
        val random = Random(642)
        val state = TvPointerFocusState()
        var x: Float? = null
        var y: Float? = null
        var pointerActive = true
        val special = listOf(0f, -0f, 1f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        repeat(10_000) {
            if (random.nextInt(5) == 0) {
                state.onKeyInput()
                pointerActive = false
            } else {
                val screenX = if (random.nextBoolean()) special.random(random) else random.nextInt(-200, 201) * .5f
                val screenY = if (random.nextBoolean()) special.random(random) else random.nextInt(-200, 201) * .5f
                val entered = random.nextBoolean()
                val pressed = random.nextInt(8) == 0
                val moved = x == null || y == null || abs(screenX - x!!) > 1f || abs(screenY - y!!) > 1f
                if (moved || pressed) {
                    x = screenX
                    y = screenY
                    pointerActive = true
                }
                assertEquals(moved || pressed || (entered && pointerActive), state.onPointer(screenX, screenY, entered, pressed))
            }
        }
    }
}

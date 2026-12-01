package com.ambient.tv.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SdrHdrDrawStateTest {
    @Test fun stableFramesDoNotRepeatStateChanges() {
        val state = SdrHdrDrawState()
        assertTrue(state.viewportChanged(1920, 1080))
        assertTrue(state.transferChanged(1))
        assertTrue(state.whiteChanged(203f))
        repeat(120) {
            assertFalse(state.viewportChanged(1920, 1080))
            assertFalse(state.transferChanged(1))
            assertFalse(state.whiteChanged(203f))
        }
    }

    @Test fun matrixCacheTracksExactBitsWithoutAliasingCaller() {
        val state = SdrHdrDrawState()
        val matrix = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
        assertTrue(state.matrixChanged(matrix))
        repeat(120) { assertFalse(state.matrixChanged(matrix)) }
        for (index in matrix.indices) {
            matrix[index] += 0.125f
            assertTrue(state.matrixChanged(matrix))
            assertFalse(state.matrixChanged(matrix))
        }
        matrix[1] = 0f
        assertTrue(state.matrixChanged(matrix))
        matrix[1] = -0f
        assertTrue(state.matrixChanged(matrix))
        assertFalse(state.matrixChanged(matrix))
        matrix[1] = Float.fromBits(0x7fc00001)
        assertTrue(state.matrixChanged(matrix))
        assertFalse(state.matrixChanged(matrix))
        matrix[1] = Float.fromBits(0x7fc00002)
        assertTrue(state.matrixChanged(matrix))
        assertFalse(state.matrixChanged(matrix))
        state.reset()
        assertTrue(state.matrixChanged(matrix))
        assertFalse(state.matrixChanged(matrix))
    }

    @Test fun randomizedMatrixBitsAndResetMatchReference() {
        val random = kotlin.random.Random(613)
        val state = SdrHdrDrawState()
        var previous: IntArray? = null
        val data = IntArray(16)
        val floats = FloatArray(16)
        repeat(20000) { n ->
            if (n % 17 == 0) {
                state.reset()
                previous = null
            }
            if (random.nextBoolean()) data[random.nextInt(16)] = random.nextInt()
            for (i in data.indices) floats[i] = Float.fromBits(data[i])
            assertTrue(state.matrixChanged(floats) == (previous?.contentEquals(data) != true))
            assertFalse(state.matrixChanged(floats))
            previous = data.copyOf()
        }
    }

    @Test fun primariesCacheTracksSourceChangesAndWindowReset() {
        val state = SdrHdrDrawState()
        for (first in SdrHdrPrimaries.entries) for (next in SdrHdrPrimaries.entries) {
            state.reset()
            assertTrue(state.primariesChanged(first))
            repeat(120) { assertFalse(state.primariesChanged(first)) }
            state.transferChanged(2)
            state.viewportChanged(1920, 1080)
            state.whiteChanged(203f)
            assertFalse(state.primariesChanged(first))
            assertTrue(state.primariesChanged(next) == (first != next))
            assertFalse(state.primariesChanged(next))
            state.reset()
            assertTrue(state.primariesChanged(next))
        }
    }

    @Test fun changesRemainIndependentAndResetForNewWindow() {
        val state = SdrHdrDrawState()
        state.viewportChanged(1920, 1080)
        state.transferChanged(1)
        state.whiteChanged(203f)
        assertTrue(state.viewportChanged(1080, 1920))
        assertFalse(state.transferChanged(1))
        assertFalse(state.whiteChanged(203f))
        assertTrue(state.transferChanged(2))
        assertTrue(state.whiteChanged(250f))
        assertFalse(state.viewportChanged(1080, 1920))
        assertFalse(state.transferChanged(2))
        assertFalse(state.whiteChanged(250f))
        state.reset()
        assertTrue(state.viewportChanged(1080, 1920))
        assertTrue(state.transferChanged(2))
        assertTrue(state.whiteChanged(250f))
    }
}

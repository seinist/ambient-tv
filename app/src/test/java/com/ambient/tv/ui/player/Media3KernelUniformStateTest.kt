package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3KernelUniformStateTest {
    private fun pass(vertical: Boolean, sigmoid: Boolean = false, antiring: Float = 0f,
                     scale: Float = 1f, width: Float = 32f) = Media3KernelPassUniforms(
        floatArrayOf(width, 24f),
        if (vertical) floatArrayOf(0f, 1f) else floatArrayOf(1f, 0f),
        if (!sigmoid) floatArrayOf(0f, 0f) else if (vertical) floatArrayOf(0f, 1f) else floatArrayOf(1f, 0f),
        floatArrayOf(scale),
        floatArrayOf(antiring),
    )

    @Test fun onlyChangedUniformsAreUploaded() {
        val state = Media3KernelUniformState()
        val calls = mutableListOf<String>()
        val upload: (String, FloatArray) -> Unit = { name, _ -> calls += name }
        state.apply(pass(false), upload) {}
        assertEquals(5, calls.size)
        calls.clear()
        state.apply(pass(true), upload) {}
        assertEquals(listOf("uDir"), calls)
        calls.clear()
        state.apply(pass(true, sigmoid = true, antiring = .5f, scale = .8f, width = 64f), upload) {}
        assertEquals(listOf("uInputSize", "uSigmoid", "uFilterScale", "uAntiRing"), calls)
        calls.clear()
        state.apply(pass(true, sigmoid = true, antiring = .5f, scale = .8f, width = 64f), upload) {}
        assertTrue(calls.isEmpty())
        state.invalidate()
        state.apply(pass(true), upload) {}
        assertEquals(5, calls.size)
    }

    @Test fun failureInvalidatesPartiallyAppliedUniforms() {
        for (failAt in 0..5) {
            val state = Media3KernelUniformState()
            state.apply(pass(false), { _, _ -> }) {}
            val next = pass(true, sigmoid = true, antiring = .5f, scale = .8f, width = 64f)
            val failure = IllegalStateException("injected")
            var calls = 0
            val caught = runCatching {
                state.apply(next, { _, _ -> if (calls++ == failAt) throw failure }) {
                    if (failAt == 5) throw failure
                }
            }.exceptionOrNull()
            assertSame(failure, caught)
            calls = 0
            state.apply(next, { _, _ -> calls++ }) {}
            assertEquals(5, calls)
        }
    }
}

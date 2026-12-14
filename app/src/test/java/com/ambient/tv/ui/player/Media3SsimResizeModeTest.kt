package com.ambient.tv.ui.player

import androidx.media3.common.VideoFrameProcessingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3SsimResizeModeTest {
    @Test fun specializationPreservesAllOtherShaderSource() {
        assertEquals(SSIM_RESIZE_SHADER, media3SsimResizeSource(SsimResizeMode.REFERENCE))
        val down = media3SsimResizeSource(SsimResizeMode.DOWN)
        val superRes = media3SsimResizeSource(SsimResizeMode.SUPER)
        assertTrue(down.contains("const float uVariance = 0.0;"))
        assertTrue(superRes.contains("const float uSquare = 0.0;"))
        assertEquals(SSIM_RESIZE_SHADER, down.replace("const float uVariance = 0.0;", "uniform float uVariance;"))
        assertEquals(SSIM_RESIZE_SHADER, superRes.replace("const float uSquare = 0.0;", "uniform float uSquare;"))
    }

    @Test fun automaticModeRetriesOnlyCleanGlFailures() {
        for (mode in SsimResizeMode.entries) {
            for (failSpecial in listOf(false, true)) for (failReference in listOf(false, true)) {
                val calls = mutableListOf<SsimResizeMode>()
                val result = runCatching {
                    ssimResizeWithFallback(mode) { selected ->
                        calls += selected
                        if (if (selected == SsimResizeMode.REFERENCE) failReference else failSpecial)
                            throw VideoFrameProcessingException("compile failure")
                        selected
                    }
                }
                val retry = mode != SsimResizeMode.REFERENCE && failSpecial
                assertEquals(if (retry) listOf(mode, SsimResizeMode.REFERENCE) else listOf(mode), calls)
                assertEquals(if (mode == SsimResizeMode.REFERENCE || retry) !failReference else true, result.isSuccess)
                if (result.isSuccess) assertEquals(calls.last(), result.getOrThrow())
            }
        }
        val failure = VideoFrameProcessingException("compile failure")
        failure.addSuppressed(IllegalStateException("cleanup failed"))
        var calls = 0
        val result = runCatching {
            ssimResizeWithFallback(SsimResizeMode.DOWN) { calls++; throw failure }
        }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(1, calls)
        for (mode in SsimResizeMode.entries) {
            val cause = IllegalStateException("GL construction failure")
            cause.addSuppressed(IllegalStateException("cleanup failed"))
            val wrapped = VideoFrameProcessingException(cause)
            var attempts = 0
            val wrappedResult = runCatching {
                ssimResizeWithFallback(mode) { attempts++; throw wrapped }
            }
            assertSame(wrapped, wrappedResult.exceptionOrNull())
            assertEquals(1, attempts)
        }
        val first = VideoFrameProcessingException("specialized compile failure")
        val second = VideoFrameProcessingException("reference compile failure")
        val both = runCatching {
            ssimResizeWithFallback(SsimResizeMode.SUPER) { mode ->
                throw if (mode == SsimResizeMode.REFERENCE) second else first
            }
        }
        assertSame(second, both.exceptionOrNull())
        assertSame(first, second.suppressed.single())
    }
}

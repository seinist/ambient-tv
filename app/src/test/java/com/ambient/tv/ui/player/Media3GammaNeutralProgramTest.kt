package com.ambient.tv.ui.player

import androidx.media3.common.VideoFrameProcessingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3GammaNeutralProgramTest {
    private val bodies = listOf(MEDIA3_DEBAND_SHADER, MEDIA3_DEBLOCK_SHADER, MEDIA3_FILM_GRAIN_SHADER,
        MEDIA3_UNSHARP_SHADER, MEDIA3_CAS_SHADER, MEDIA3_RCAS_SHADER, MEDIA3_DENOISE_SHADER)

    @Test fun onlyQualifiedNeutralBodiesAreSpecialized() {
        for (body in bodies + "unrelated shader") for (gamma in -20..20) {
            val exponent = media3GammaExponent(gamma)
            val (reference, referenceSpecialized) = media3CreateFragmentEffectProgram(body, exponent, true) { it }
            val (actual, specialized) = media3CreateFragmentEffectProgram(body, exponent) { it }
            assertFalse(referenceSpecialized)
            assertEquals(body in bodies && gamma == 0, specialized)
            if (specialized) {
                assertEquals(reference.replace(
                    "uniform float uOutGamma;\nvec4 finish(vec3 c) { return uOutGamma == 1.0 ? vec4(c, 1.0) : vec4(pow(max(c, vec3(0.0)), vec3(uOutGamma)), 1.0); }",
                    "vec4 finish(vec3 c) { return vec4(c, 1.0); }",
                ), actual)
                assertFalse(actual.contains("uniform float uOutGamma;"))
            } else assertEquals(reference, actual)
            assertTrue(actual.endsWith(body))
        }
    }

    @Test fun retryOriginalOnlyAfterCleanGlFailure() {
        for (body in bodies) for (failSpecial in listOf(false, true)) for (failReference in listOf(false, true)) {
            val first = VideoFrameProcessingException("specialized setup")
            val second = VideoFrameProcessingException("reference setup")
            var calls = 0
            val result = runCatching {
                media3CreateFragmentEffectProgram(body, 1f) { source ->
                    calls++
                    if (!source.contains("uniform float uOutGamma;") && failSpecial) throw first
                    if (source.contains("uniform float uOutGamma;") && failReference) throw second
                    source
                }
            }
            assertEquals(if (failSpecial) 2 else 1, calls)
            assertEquals(!failSpecial || !failReference, result.isSuccess)
            if (result.isSuccess) assertEquals(!failSpecial, result.getOrThrow().second)
            else {
                assertSame(second, result.exceptionOrNull())
                assertSame(first, second.suppressed.single())
            }
        }
        for (wrapped in listOf(false, true)) {
            val cause = IllegalStateException("GL setup")
            val failure = VideoFrameProcessingException(cause)
            (if (wrapped) cause else failure).addSuppressed(IllegalStateException("cleanup"))
            var calls = 0
            val result = runCatching {
                media3CreateFragmentEffectProgram(bodies.first(), 1f) { calls++; throw failure }
            }
            assertSame(failure, result.exceptionOrNull())
            assertEquals(1, calls)
        }
    }
}

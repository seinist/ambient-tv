package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3KernelAntiRingHotpathTest {
    @Test fun separableUpscalingAndReferencePolarPreserveTheirCentralTapContracts() {
        for ((key, kernel) in MEDIA3_KERNELS) {
            val baseline = media3KernelShader(kernel, referencePolar = true)
            val downscale = media3KernelShader(kernel, downscaling = true)
            for (antiring in listOf(Int.MIN_VALUE, -1, 0, 1, 25, 100, Int.MAX_VALUE)) {
                val shader = media3KernelShader(kernel, antiring = antiring, referencePolar = true)
                assertEquals(key, downscale, media3KernelShader(kernel, downscaling = true, antiring = antiring))
                if (kernel.polar || antiring <= 0) {
                    assertEquals(key, baseline, shader)
                    continue
                }
                assertEquals(key, baseline.substringBefore("void main()"), shader.substringBefore("void main()"))
                val main = shader.substringAfter("void main()")
                assertTrue(key, main.contains("for (int i = " + (1 - kernel.taps) + "; i <= " + kernel.taps + "; i++)"))
                assertTrue(key, main.contains("float w = weight(abs(float(i) - f));"))
                assertTrue(key, main.contains("sum += sampleColor * w;\n    wsum += w;"))
                assertTrue(key, main.contains("if (i == 0) center = sampleColor;"))
                assertTrue(key, main.contains("if (i == 1) nextCenter = sampleColor;"))
                assertTrue(key, main.contains("abs(wsum) > 1e-6 ? sum / wsum : texel(across + uDir * floor(along + 0.5))"))
                assertTrue(key, main.contains("vec3 a = center;"))
                assertTrue(key, main.contains("uDir.x > 0.5 ? nextCenter : texel(p + vec2(1.0, 0.0))"))
                assertTrue(key, main.contains("uDir.y > 0.5 ? nextCenter : texel(p + vec2(0.0, 1.0))"))
                assertTrue(key, main.contains("vec3 d = texel(p + vec2(1.0, 1.0));"))
                assertTrue(key, main.contains("min(min(a, b), min(c, d))"))
                assertTrue(key, main.contains("max(max(a, b), max(c, d))"))
                assertFalse(key, main.contains("antiRing(color,"))
            }
        }
    }

    @Test fun smallPolarCenterReuseIsAutomaticAndReferenceRemainsAvailable() {
        for ((key, kernel) in MEDIA3_KERNELS) {
            val eligible = key == "ewa_robidoux" || key == "ewa_robidouxsharp"
            for (downscaling in listOf(false, true)) for (antiring in listOf(-1, 0, 1, 25, 100)) {
                val reference = generateMedia3KernelShader(kernel, downscaling, antiring, referencePolar = true)
                val candidate = generateMedia3KernelShader(kernel, downscaling, antiring)
                assertEquals(key, reference, media3KernelShader(kernel, downscaling, antiring, referencePolar = true))
                assertEquals(key, candidate, media3KernelShader(kernel, downscaling, antiring))
                if (!eligible || downscaling || antiring <= 0) {
                    if (media3UsePrunedPolarSupport(kernel, downscaling)) assertTrue(key, reference != candidate)
                    else assertEquals(key, reference, candidate)
                    continue
                }
                assertEquals(key, reference.substringBefore("void main()"), candidate.substringBefore("void main()"))
                val main = candidate.substringAfter("void main()")
                assertTrue(key, main.contains("for (int y = -1; y <= 2; y++)"))
                assertTrue(key, main.contains("for (int x = -1; x <= 2; x++)"))
                assertTrue(key, main.contains("float w = weight(length(o - f));\n      if (w != 0.0)"))
                assertTrue(key, main.contains("if (y == 0 && x == 0) sampleColor = a;"))
                assertTrue(key, main.contains("else if (y == 0 && x == 1) sampleColor = b;"))
                assertTrue(key, main.contains("else if (y == 1 && x == 0) sampleColor = c;"))
                assertTrue(key, main.contains("else if (y == 1 && x == 1) sampleColor = d;"))
                assertTrue(key, main.contains("sum += sampleColor * w;\n        wsum += w;"))
                assertTrue(key, main.contains("wsum > 1e-6 ? sum / wsum : texel(floor(src + 0.5))"))
                assertTrue(key, main.contains("min(min(a, b), min(c, d))"))
                assertTrue(key, main.contains("max(max(a, b), max(c, d))"))
                assertFalse(key, main.contains("antiRing(color,"))
            }
        }
    }

    @Test fun widePolarSupportPruningSkipsOnlyGuaranteedZeroWeightsInOriginalOrder() {
        for ((key, kernel) in MEDIA3_KERNELS.filterValues { it.polar && it.taps >= 3 }) {
            val rows = media3PolarSupportRows(kernel)
            val actual = rows.flatMap { row -> (row.firstX..row.lastX).map { x -> x to row.y } }
            val original = (1 - kernel.taps..kernel.taps).flatMap { y ->
                (1 - kernel.taps..kernel.taps).map { x -> x to y }
            }
            assertTrue(key, actual.size < original.size)
            assertEquals(key, original.filter { it in actual }, actual)
            val skipped = original.filterNot { it in actual }
            for ((x, y) in skipped) {
                val dx = maxOf(0, -x, x - 1)
                val dy = maxOf(0, -y, y - 1)
                assertTrue(key, kotlin.math.sqrt((dx * dx + dy * dy).toDouble()) > kernel.support + 0.25)
                for (fx in 0..64) for (fy in 0..64) {
                    val distance = kotlin.math.hypot(x - fx / 64.0, y - fy / 64.0)
                    assertEquals(key, 0.0, kernel.value(distance), 0.0)
                }
            }
            val ref = generateMedia3KernelShader(kernel, false, 100, referencePolar = true)
            val candidate = media3KernelShader(kernel, antiring = 100)
            val optimized = key != "ewa_lanczos4sharpest"
            assertEquals(key, optimized, media3UsePrunedPolarSupport(kernel, false))
            assertEquals(key, optimized, ref != candidate)
            assertEquals(key, if (optimized) 52 else 60, actual.size)
            assertEquals(key, candidate, generateMedia3KernelShader(kernel, false, 100))
            assertEquals(key, ref.substringBefore("void main()"), candidate.substringBefore("void main()"))
            assertTrue(key, candidate.contains("float w = weight(length(o - f));"))
            assertTrue(key, candidate.contains("sum += texel(base + o) * w;"))
            assertEquals(key, ref.substringAfter("vec3 color ="), candidate.substringAfter("vec3 color ="))
            assertEquals(key, generateMedia3KernelShader(kernel, true, 0),
                generateMedia3KernelShader(kernel, true, 0, referencePolar = true))
        }
    }

    @Test fun optimizedPolarSetupFallsBackOnlyAfterRecoverableFailure() {
        val calls = mutableListOf<Boolean>()
        val failed = androidx.media3.common.VideoFrameProcessingException("compile")
        val second = androidx.media3.common.VideoFrameProcessingException("reference failed")
        val cleanup = IllegalStateException("rollback").apply { addSuppressed(Exception("cleanup failed")) }
        val wrapped = androidx.media3.common.VideoFrameProcessingException(cleanup)
        val unexpected = IllegalArgumentException("unexpected")
        val fatal = AssertionError("fatal")
        fun expectFailure(expected: Throwable, block: () -> Unit) {
            try {
                block()
                error("did not fail")
            } catch (actual: Throwable) {
                assertTrue(actual === expected)
            }
        }
        assertEquals("optimized", media3KernelProgramWithFallback(true) { calls.add(it); "optimized" })
        assertEquals(listOf(false), calls)
        calls.clear()
        assertEquals("reference", media3KernelProgramWithFallback(true) { calls.add(it); if (!it) throw failed; "reference" })
        assertEquals(listOf(false, true), calls)
        calls.clear()
        assertEquals("reference", media3KernelProgramWithFallback(true) { calls.add(it); if (!it) throw IllegalStateException("bad binder"); "reference" })
        assertEquals(listOf(false, true), calls)
        calls.clear()
        expectFailure(failed) { media3KernelProgramWithFallback(false) { calls.add(it); throw failed } }
        assertEquals(listOf(false), calls)
        for (error in listOf(unexpected, cleanup, wrapped, fatal)) {
            calls.clear()
            expectFailure(error) { media3KernelProgramWithFallback(true) { calls.add(it); throw error } }
            assertEquals(listOf(false), calls)
        }
        calls.clear()
        expectFailure(second) { media3KernelProgramWithFallback(true) { calls.add(it); if (!it) throw failed; throw second } }
        assertEquals(listOf(false, true), calls)
        assertTrue(second.suppressed.single() === failed)
        calls.clear()
        expectFailure(failed) { media3KernelProgramWithFallback(true) { calls.add(it); throw failed } }
        assertEquals(listOf(false, true), calls)
        assertTrue(failed.suppressed.isEmpty())
    }
}

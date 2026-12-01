package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3KernelAntiRingHotpathTest {
    @Test fun onlySeparableUpscalingWithAntiRingingRetainsCentralTaps() {
        for ((key, kernel) in MEDIA3_KERNELS) {
            val baseline = media3KernelShader(kernel)
            val downscale = media3KernelShader(kernel, downscaling = true)
            for (antiring in listOf(Int.MIN_VALUE, -1, 0, 1, 25, 100, Int.MAX_VALUE)) {
                val shader = media3KernelShader(kernel, antiring = antiring)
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

    @Test fun smallPolarCenterReuseIsQualificationOnly() {
        for ((key, kernel) in MEDIA3_KERNELS) {
            val eligible = key == "ewa_robidoux" || key == "ewa_robidouxsharp"
            for (downscaling in listOf(false, true)) for (antiring in listOf(-1, 0, 1, 25, 100)) {
                val reference = generateMedia3KernelShader(kernel, downscaling, antiring)
                val candidate = generateMedia3KernelShader(kernel, downscaling, antiring, preferPolarCenterReuse = true)
                assertEquals(key, reference, media3KernelShader(kernel, downscaling, antiring))
                if (!eligible || downscaling || antiring <= 0) {
                    assertEquals(key, reference, candidate)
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
}

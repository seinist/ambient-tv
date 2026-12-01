package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3SpatialShaderHotpathTest {
    @Test fun cubicReusesCenterSamplesAndPreservesOriginalWeightEvaluation() {
        val shader = media3CubicShader(50)
        assertTrue(shader.startsWith("#define MEDIA3_CUBIC_REUSE_CENTER 1\n"))
        assertEquals(MEDIA3_CUBIC_SHADER, media3CubicShader(0))
        assertEquals(MEDIA3_CUBIC_SHADER, media3CubicShader(-1))
        assertEquals(shader, media3CubicShader(100))
        val main = shader.substringAfter("void main()")
        assertTrue(main.contains("for (int j = -1; j <= 2; j++)"))
        assertTrue(main.contains("for (int i = -1; i <= 2; i++)"))
        assertTrue(main.contains("float wy = cubicWeight(float(j) - f.y);"))
        assertTrue(main.contains("float w = cubicWeight(float(i) - f.x) * wy;"))
        assertTrue(main.contains("vec3 sampleColor = tap(base + vec2(float(i), float(j)));"))
        assertTrue(main.contains("sum += sampleColor * w;\n      weights += w;"))
        val reuse = main.substringAfter("#ifdef MEDIA3_CUBIC_REUSE_CENTER", "")
            .substringAfter("#ifdef MEDIA3_CUBIC_REUSE_CENTER", "").substringBefore("#else")
        assertEquals(1, Regex("""\btap\(""").findAll(reuse).count())
        assertTrue(main.contains("if (j == 0 && i == 0) a = sampleColor;"))
        assertTrue(main.contains("if (j == 0 && i == 1) b = sampleColor;"))
        assertTrue(main.contains("if (j == 1 && i == 0) c = sampleColor;"))
        assertTrue(main.contains("if (j == 1 && i == 1) d = sampleColor;"))
        val clamp = main.substringAfter("if (uAntiRing > 0.0)")
        assertTrue(clamp.contains("#ifndef MEDIA3_CUBIC_REUSE_CENTER"))
        assertFalse(clamp.substringAfter("#endif").contains("tap("))
        assertTrue(clamp.contains("min(min(a, b), min(c, d))"))
        assertTrue(clamp.contains("max(max(a, b), max(c, d))"))
    }

    @Test fun cubicHoistsOnlyInvariantXWeightsAndKeepsRowMajorAccumulation() {
        for (antiring in listOf(0, 50, 100)) {
            val reference = media3CubicShader(antiring)
            val candidate = media3CubicShader(antiring, hoistWeights = true)
            assertEquals(reference.substringBefore("  for (int j"), candidate.substringBefore("  float wx0"))
            assertEquals(reference.substringAfter("  vec3 color ="), candidate.substringAfter("  vec3 color ="))
            assertTrue(candidate.contains("for (int j = -1; j <= 2; j++)"))
            assertFalse(candidate.contains("for (int i ="))
            for (i in -1..2) {
                assertTrue(candidate.contains("float wx" + (i + 1) + " = cubicWeight(float(" + i + ") - f.x);"))
                assertTrue(candidate.contains("float w = wx" + (i + 1) + " * wy;"))
                assertTrue(candidate.contains("tap(base + vec2(float(" + i + "), float(j)))"))
            }
            assertEquals(4, Regex("""sum \+= sampleColor \* w;""").findAll(candidate).count())
            assertEquals(4, Regex("""weights \+= w;""").findAll(candidate).count())
            if (antiring > 0) for ((row, names) in listOf(0 to listOf("a", "b"), 1 to listOf("c", "d"))) {
                for (name in names) assertTrue(candidate.contains("if (j == " + row + ") " + name + " = sampleColor;"))
            }
        }
    }

    @Test fun adaptiveKeepsAllTapsButDefersOuterLuminanceUntilAfterFlatReturn() {
        val shader = MEDIA3_ADAPTIVE_SHARPEN_SHADER
        assertEquals(25, Regex("""\btap\(""").findAll(shader).count())
        val flatReturn = shader.indexOf("if (weightsum <= 1e-6 || lowthrsum <= 1e-6)")
        assertTrue(flatReturn >= 0)
        assertTrue(shader.lastIndexOf("tap(") < flatReturn)
        assertTrue(shader.indexOf("float outerLuma = ctl(c[i]);") > flatReturn)
        assertTrue(shader.contains("for (int i = 0; i < 13; i++) luma[i] = ctl(c[i]);"))
        assertTrue(shader.contains("for (int i = 1; i < 13; i++)"))
        assertTrue(shader.contains("for (int i = 13; i < 25; i++)"))
        val literalIndices = Regex("""luma\[(\d+)\]""").findAll(shader)
            .map { it.groupValues[1].toInt() }.toList()
        // 13 is the declaration's array size; actual constant accesses are 0..12.
        assertEquals(1, literalIndices.count { it == 13 })
        assertTrue(literalIndices.all { it <= 13 })
    }
}

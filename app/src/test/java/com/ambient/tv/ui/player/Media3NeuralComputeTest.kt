package com.ambient.tv.ui.player

import com.ambient.tv.data.local.Media3ImageOptions
import com.ambient.tv.data.local.VideoImageCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The original MPV compute graphs must be represented, not surrogate sharpening. */
class Media3NeuralComputeTest {
    private fun syntheticModel(key: String): String {
        val art = key in MEDIA3_ARTCNN_SCALERS
        val count = if (art) 8 else 4
        val prefix = if (art) "conv2d" else "conv"
        return buildString {
            repeat(count) { n ->
                val bind = if (n == 0) "LUMA" else prefix + (n - 1)
                append("//!DESC ").append(if (art) "ArtCNN" else "CuNNy").append(" pass ").append(n).append("\n")
                append("//!COMPUTE 24 32 12 16\n//!HOOK LUMA\n//!BIND ")
                    .append(bind).append('\n')
                if (n < count - 1) append("//!SAVE ").append(prefix).append(n).append('\n')
                append("//!WIDTH LUMA.w 2.0 *\n//!HEIGHT LUMA.h 2.0 *\n")
                append("#extension GL_EXT_shader_explicit_arithmetic_types_float16 : enable\n")
                append("#ifdef GL_EXT_shader_explicit_arithmetic_types_float16\n")
                append("# define V4 f16vec4\n# define M4 f16mat4\n# define F float16_t\n")
                append("#else\n# define V4 vec4\n# define M4 mat4\n# define F float\n#endif\n")
                if (key in MEDIA3_CUNNY_QUANTIZED_SCALERS && n in 1..2) {
                    append("#extension GL_EXT_spirv_intrinsics : require\n")
                    append("spirv_instruction (extensions = [\"SPV_KHR_integer_dot_product\"], capabilities = [6019, 6018], id = 4450)\n")
                    append("int dp4(int a, int b, spirv_literal int fmt);\n")
                }
                append("void hook() {\n")
                append("  imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), ")
                append("V4(0.25, 0.0, 0.0, 1.0));\n}\n")
            }
        }
    }

    @Test fun parsesComputeLayoutsIncludingQuantizedModels() {
        for (key in MEDIA3_NEURAL_COMPUTE_SCALERS) {
            val passes = requireNotNull(media3ComputePasses(key, syntheticModel(key)))
            assertEquals(if (key in MEDIA3_ARTCNN_SCALERS) 8 else 4, passes.size)
            assertEquals("LUMA", passes.first().bindings.first())
            assertNull(passes.last().save)
            assertEquals(listOf(24, 32, 12, 16),
                listOf(passes[0].tileWidth, passes[0].tileHeight,
                    passes[0].localWidth, passes[0].localHeight))
            assertEquals(2, passes[0].widthMultiplier)
            assertEquals(2, passes[0].heightMultiplier)
            val shader = media3ComputeShader(passes[0])
            assertTrue(shader.startsWith("#version 310 es"))
            assertTrue(shader.contains("layout(local_size_x = 12, local_size_y = 16"))
            assertTrue(shader.contains("layout(rgba16f, binding = 0)"))
            assertTrue(Regex("""#\s*define\s+V4\s+vec4""").containsMatchIn(shader))
            assertTrue(shader.contains("imageStore(out_image"))
            assertTrue(shader.contains("void main() { hook(); }"))
            assertFalse(shader.contains("GL_EXT_shader_explicit_arithmetic_types_float16"))
            if (key in MEDIA3_CUNNY_QUANTIZED_SCALERS) {
                val qShader = media3ComputeShader(passes[1])
                assertTrue(qShader.contains("int cunnySignedByte("))
                assertTrue(qShader.contains("int dp4("))
                assertFalse(qShader.contains("spirv_instruction"))
                assertFalse(qShader.contains("GL_EXT_spirv_intrinsics"))
            }
        }
        assertNull(media3ComputePasses("cunny_fast_soft",
            syntheticModel("cunny_fast_soft") + "\n#extension GL_EXT_spirv_intrinsics : require\n"))
        assertNull(media3ComputePasses("cunny_fast_soft_q", syntheticModel("cunny_fast_soft")))
    }

    @Test fun sharedQuantizedDotKeepsEverySignedWeightAndAllAccumulatorUpdates() {
        for (byte in 0..255) for (lane in 0..3) {
            val value = byte.toUInt() shl (lane * 8)
            val actual = media3CuNnySignedWeight(value)
            assertEquals(if (byte >= 128) byte - 256 else byte, actual[lane])
            assertTrue(actual.indices.filter { it != lane }.all { actual[it] == 0 })
        }
        val files = requireNotNull(File("src/main/res/raw").listFiles())
            .filter { it.name.startsWith("quality_cunny_") && "_soft_q_" in it.name }
        assertEquals(3, files.size)
        val originalCall = Regex("""(?m)^\s*(r\d+) = D\((r\d+), (s\d+_\d+_\d+), (0x[0-9A-Fa-f]{8}), (0x[0-9A-Fa-f]{8}), (0x[0-9A-Fa-f]{8}), (0x[0-9A-Fa-f]{8})\);$""")
        for (file in files) {
            val key = file.name.substringBeforeLast('_').removePrefix("quality_")
            val passes = requireNotNull(media3ComputePasses(key, file.readText()))
            var changed = 0
            for (pass in passes) {
                val reference = media3ComputeShader(pass)
                val candidate = media3ComputeShader(pass, preferSharedDot = true)
                val calls = originalCall.findAll(reference).toList()
                if (calls.isEmpty()) {
                    assertEquals(reference, candidate)
                    continue
                }
                changed++
                assertTrue(candidate.contains("bitfieldExtract(packedValue, 24, 8)"))
                assertFalse(candidate.contains("#define D("))
                val generated = candidate.lineSequence().filter { " + cunnySharedDot(" in it }.map { it.trim() }.toList()
                assertEquals(calls.size, generated.size)
                for ((i, call) in calls.withIndex()) {
                    val weights = (4..7).map { group ->
                        val code = call.groupValues[group].removePrefix("0x").toLong(16)
                        val signed = (0..3).map { lane ->
                            val byte = ((code shr (8 * lane)) and 255).toInt()
                            if (byte >= 128) byte - 256 else byte
                        }
                        "ivec4(" + signed.joinToString(", ") + ")"
                    }
                    val expected = call.groupValues[1] + " = " + call.groupValues[2] +
                        " + cunnySharedDot(" + call.groupValues[3] + ", " + weights.joinToString(", ") + ");"
                    assertEquals(expected, generated[i])
                }
                assertNull(media3CuNnySharedDotSource(reference.replaceFirst("0x", "0X")))
            }
            assertEquals(2, changed)
        }
    }

    @Test fun compactArtCnnKeepsSourceWeightsAndExactTileCoverage() {
        val files = requireNotNull(File("src/main/res/raw").listFiles())
            .filter { it.name.startsWith("quality_artcnn") && it.name.endsWith(".glsl") }
        assertEquals(6, files.size)
        for (file in files) {
            val key = file.name.substringBeforeLast('_').removePrefix("quality_")
            val original = requireNotNull(media3ComputePasses(key, file.readText()))
            val compact = requireNotNull(media3ArtCnnCompactPasses(original))
            assertEquals(original.last(), compact.last())
            for (index in 0 until 7) {
                val old = original[index]
                val next = compact[index]
                assertEquals(old.source, next.source)
                assertEquals(8, next.localWidth)
                assertEquals(8, next.localHeight)
                assertEquals(old.tileWidth / old.localWidth, next.tileWidth / next.localWidth)
                assertEquals(old.tileHeight / old.localHeight, next.tileHeight / next.localHeight)
                assertEquals(old, next.copy(localWidth = old.localWidth, localHeight = old.localHeight,
                    tileWidth = old.tileWidth, tileHeight = old.tileHeight))
                for (width in listOf(1, 7, 8, 9, 17, 33)) {
                    for (height in listOf(1, 7, 8, 9, 13, 35)) {
                        val visited = IntArray(width * height)
                        for (gy in 0 until (height - 1) / 8 + 1)
                            for (gx in 0 until (width - 1) / 8 + 1)
                                for (ly in 0 until 8) for (lx in 0 until 8) {
                                    val x = gx * 8 + lx
                                    val y = gy * 8 + ly
                                    if (x < width && y < height) visited[y * width + x]++
                                }
                        assertTrue(visited.all { it == 1 })
                    }
                }
            }
            val malformed = original.toMutableList()
            malformed[0] = malformed[0].copy(tileWidth = 13)
            assertNull(media3ArtCnnCompactPasses(malformed))
        }
    }

    @Test fun malformedWorkgroupOrDependenciesFailClosed() {
        val shader = syntheticModel("artcnn16")
        assertNull(media3ComputePasses("artcnn16", shader.replace("//!BIND conv2d0", "//!BIND MISSING")))
        assertNull(media3ComputePasses("artcnn16", shader.replace("//!COMPUTE 24 32 12 16", "//!COMPUTE 24 32 64 64")))
        assertNull(media3ComputePasses("artcnn16", shader.replace("void hook()", "vec4 hook()")))
        assertNull(media3ComputePasses("artcnn16", shader.substringBefore("//!DESC ArtCNN pass 7")))
    }

    @Test fun conservativeBudgetsAndFallbackArePerModel() {
        assertTrue(media3NeuralComputeBudgetAllows("artcnn16", 256, 144, 512, 288, 24f))
        assertFalse(media3NeuralComputeBudgetAllows("artcnn16", 640, 360, 1280, 720, 24f))
        assertTrue(media3NeuralComputeBudgetAllows("artcnn32", 160, 90, 320, 180, 24f))
        assertFalse(media3NeuralComputeBudgetAllows("artcnn32", 320, 180, 640, 360, 24f))
        assertTrue(media3NeuralComputeBudgetAllows("cunny_veryfast_soft", 640, 360, 1280, 720, 24f))
        assertFalse(media3NeuralComputeBudgetAllows("cunny_fast_ds", 640, 360, 1280, 720, 24f))
        assertFalse(media3NeuralComputeBudgetAllows("cunny_fast_soft", 640, 360, 768, 432, 24f))
        assertTrue(media3NeuralComputeBudgetAllows("cunny_fast_soft_q", 160, 90, 320, 180, 24f))
        assertFalse(media3NeuralComputeBudgetAllows("cunny_fast_soft_q", 480, 270, 960, 540, 24f))
        assertFalse(media3NeuralComputeBudgetAllows("artcnn16", 0, 144, 512, 288, 24f))

        for (key in MEDIA3_NEURAL_COMPUTE_SCALERS) {
            assertTrue(key in MEDIA3_HEAVY_SCALERS)
            assertTrue(key in MEDIA3_SHADER_SCALERS)
            if (key in MEDIA3_CUNNY_QUANTIZED_SCALERS)
                assertTrue(VideoImageCatalog.media3Scalers.getValue(key).contains("GLES"))
            else assertEquals(VideoImageCatalog.mpvShaders.getValue(key), VideoImageCatalog.media3Scalers.getValue(key))
            val o = Media3ImageOptions(enabled = true, scaler = key, superResolution = true)
            assertEquals(key, o.normalized().scaler)
            assertFalse(o.normalized().superResolution)
            assertFalse(media3SuperResRowVisible(o, upscalerVisible = true))
            assertFalse(media3AntiRingRowVisible(o, upscalerVisible = true, downscalerVisible = false))
            assertFalse(media3SigmoidRowVisible(o, upscalerVisible = true))
            assertEquals(listOf(Media3Stage.Scale(key)), media3EffectPlan(o, upscaling = true))
            assertEquals(listOf(Media3Stage.Scale("catmull_rom")),
                media3EffectPlan(o, upscaling = true, computeAllowed = false))
            assertTrue(media3EffectPlan(o, upscaling = false).isEmpty())
        }
    }
}

package com.ambient.tv.ui.player

import com.ambient.tv.data.local.Media3ImageOptions
import com.ambient.tv.data.local.VideoImageCatalog
import kotlinx.serialization.json.Json
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FSRCNNX MPV-shader identity, half-float graph and safe Media3 processing budget. */
class Media3FsrcnnxTest {
    private fun model(total: Int): String {
        require(total in listOf(14, 26))
        val featureCount = if (total == 14) 2 else 4
        val items = mutableListOf<String>()
        repeat(featureCount) { n ->
            items += "//!HOOK LUMA\n//!DESC feature map " + (n + 1) + "\n//!BIND LUMA\n" +
                "//!SAVE FEATURE" + (n + 1) + "\nvec4 hook() { return vec4(LUMA_texOff(vec2(0))); }\n"
        }
        // Alternate reuse of the MODEL1 and MODEL2 aliases across four mapping levels.
        repeat(4 * featureCount) { n ->
            val input = if (n < featureCount) "FEATURE1" else "MODEL1"
            val output = "MAP" + (n + 1)
            items += "//!HOOK LUMA\n//!DESC mapping " + n + "\n//!BIND " + input +
                "\n//!SAVE " + output + "\nvec4 hook() { return " + input + "_texOff(0); }\n"
            if (n == 0) {
                // Subsequent mapping blocks use MODEL1 already generated.
                items[items.lastIndex] = items.last().replace("//!SAVE MAP1", "//!SAVE MODEL1")
            }
        }
        // Some model stages are residual and sub-convolution; last is aggregation.
        while (items.size < total - 1) {
            val n = items.size
            items += "//!HOOK LUMA\n//!DESC subband " + n +
                "\n//!BIND MODEL1\n//!SAVE RES" + n +
                "\nvec4 hook() { return MODEL1_texOff(0); }\n"
        }
        items += "//!HOOK LUMA\n//!DESC aggregation\n//!BIND SUBCONV1\n" +
            "vec4 hook() { return SUBCONV1_tex(SUBCONV1_pos); }\n"
        items[total - 2] = items[total - 2].replace(Regex("//!SAVE [A-Z0-9]+"), "//!SAVE SUBCONV1")
        return items.joinToString("")
    }

    @Test fun modelsCanBeParsedWithoutRewritingTheirLearnedWeights() {
        for (count in listOf(14, 26)) {
            val passes = requireNotNull(media3FsrcnnxPasses(model(count)))
            assertEquals(count, passes.size)
            assertEquals("FEATURE1", passes.first().save)
            assertNull(passes.last().save)
            assertEquals("aggregation", passes.last().description)
            assertEquals(listOf("SUBCONV1"), passes.last().bindings)
            val first = media3FsrcnnxFragment(passes.first())
            assertTrue(first.contains("precision highp float"))
            assertTrue(first.contains("inputLuma(vTexSamplingCoord"))
            assertTrue(first.contains("vec4 cnnHook()"))
            assertFalse(first.contains("//!HOOK"))
            val last = media3FsrcnnxFragment(passes.last())
            assertTrue(last.contains("uniform sampler2D uSUBCONV1;"))
        }
    }

    @Test fun fusedFirstLayerSharesEveryTapWithoutReorderingAnyWeights() {
        val resources = requireNotNull(File("src/main/res/raw").listFiles())
            .filter { it.name.startsWith("quality_fsrcnnx") && it.name.endsWith(".glsl") }
        assertEquals(2, resources.size)
        for (file in resources) {
            val passes = requireNotNull(media3FsrcnnxPasses(file.readText()))
            val (count, shader) = requireNotNull(media3FsrcnnxFusedFeatures(passes))
            assertEquals(if (passes.size == 14) 2 else 4, count)
            assertEquals(25, Regex("sampleY = inputLuma").findAll(shader).count())
            assertEquals(1, Regex("texture\\(uLUMA,").findAll(shader).count())
            for (i in 0 until count) {
                val original = passes[i].body.lineSequence().filter { it.startsWith("res += ") }
                    .map { it.substringBefore(" * float") }.toList()
                val generated = shader.lineSequence().filter { it.startsWith("res" + i + " += ") }
                    .map { it.substringBefore(" * sampleY").replaceFirst("res" + i, "res") }.toList()
                assertEquals(original, generated)
                assertEquals(25, original.size)
            }
            val changed = passes.toMutableList()
            changed[0] = changed[0].copy(body = changed[0].body.replaceFirst("vec2(-2,-2)", "vec2(-2,-1)"))
            assertNull(media3FsrcnnxFusedFeatures(changed))
        }
        assertNull(media3FsrcnnxFusedFeatures(requireNotNull(media3FsrcnnxPasses(model(14)))))
    }

    @Test fun fusedMappingRetainsAllFourLayersAndIndependentPRelu() {
        val files = requireNotNull(File("src/main/res/raw").listFiles())
            .filter { it.name.startsWith("quality_fsrcnnx") && it.name.endsWith(".glsl") }
        assertEquals(2, files.size)
        for (file in files) {
            val passes = requireNotNull(media3FsrcnnxPasses(file.readText()))
            val count = if (passes.size == 14) 2 else 4
            val plan = passes.map { Media3TexturePass(it.bindings, it.save) }
            val slots = media3TextureSlotPlan(plan)
            val inputs = media3TextureInputSlots(plan, slots, "LUMA")
            for (layer in 1..4) {
                val (actualCount, shader) = requireNotNull(media3FsrcnnxFusedMapping(passes, layer))
                assertEquals(count, actualCount)
                assertEquals(count * 9, Regex("sampleFeature = texture\\(").findAll(shader).count())
                val start = layer * count
                val outputSlots = (start until start + count).map { slots.slotByPass[it] }
                assertEquals(count, outputSlots.distinct().size)
                assertTrue(outputSlots.none { it in inputs[start] })
                for (i in 0 until count) {
                    val original = passes[start + i].body.lineSequence().filter { it.startsWith("res += ") }
                        .map { it.substringBefore(" * ") }.toList()
                    val generated = shader.lineSequence().filter { it.startsWith("res" + i + " += ") }
                        .map { it.substringBefore(" * sampleFeature").replaceFirst("res" + i, "res") }.toList()
                    assertEquals(original, generated)
                    val activation = passes[start + i].body.lineSequence().single { it.startsWith("res = max") }
                    assertTrue(shader.contains(activation.replace(Regex("\\bres\\b"), "res" + i)))
                    assertTrue(inputs[start + i].contentEquals(inputs[start]))
                }
                val malformed = passes.toMutableList()
                malformed[start] = malformed[start].copy(body = malformed[start].body
                    .replaceFirst("vec2(-1,-1)", "vec2(0,-1)"))
                assertNull(media3FsrcnnxFusedMapping(malformed, layer))
            }
            assertNull(media3FsrcnnxFusedMapping(passes, 0))
            assertNull(media3FsrcnnxFusedMapping(passes, 5))
        }
    }

    @Test fun residualMrtProtectsEverySkipInputWithoutAdditionalSlots() {
        val files = requireNotNull(File("src/main/res/raw").listFiles())
            .filter { it.name.startsWith("quality_fsrcnnx") && it.name.endsWith(".glsl") }
        assertEquals(2, files.size)
        for (file in files) {
            val passes = requireNotNull(media3FsrcnnxPasses(file.readText()))
            val (count, shader) = requireNotNull(media3FsrcnnxFusedResidual(passes))
            val group = 5 * count until 6 * count
            val plan = passes.map { Media3TexturePass(it.bindings, it.save) }
            val original = media3TextureSlotPlan(plan)
            val fused = media3TextureSlotPlan(plan, group)
            val inputs = media3TextureInputSlots(plan, fused, "LUMA")
            val inputUnion = group.flatMap { inputs[it].toList() }.toSet()
            val outputs = group.map { fused.slotByPass[it] }
            assertEquals(original.slotCount, fused.slotCount)
            assertEquals(count, outputs.distinct().size)
            assertTrue(outputs.none { it in inputUnion })
            assertEquals(2 * count, Regex("texture\\(").findAll(shader).count())
            for (i in 0 until count) {
                val originalTerms = passes[group.first + i].body.lineSequence()
                    .filter { it.startsWith("res += mat4") }.map { it.substringBefore(" * ") }.toList()
                val generated = shader.lineSequence().filter { it.startsWith("res" + i + " += mat4") }
                    .map { it.substringBefore(" * ").replaceFirst("res" + i, "res") }.toList()
                assertEquals(originalTerms, generated)
                assertTrue(shader.contains("res" + i + " += texture(uFEATURE" + (i + 1) + ","))
            }
            val malformed = passes.toMutableList()
            malformed[group.first] = malformed[group.first].copy(body = malformed[group.first].body
                .replace("res += FEATURE1_texOff(0);", "res += FEATURE2_texOff(0);"))
            assertNull(media3FsrcnnxFusedResidual(malformed))
        }
    }

    @Test fun mrtIsRequestedByDefaultButOnlyAdmittedOnGles3() {
        assertTrue(MEDIA3_FSRCNNX_MRT_DEFAULT)
        assertTrue(media3FsrcnnxMrtAdmitted(requested = true, es3 = true))
        assertFalse(media3FsrcnnxMrtAdmitted(requested = true, es3 = false))
        assertFalse(media3FsrcnnxMrtAdmitted(requested = false, es3 = true))
    }

    @Test fun mrtLimitsCoverAttachmentsAndTheCombinedSamplerSet() {
        for (outputs in 0..6) for (samplers in 0..9) {
            for (draw in 0..6) for (color in 0..6) for (units in 0..9) {
                assertEquals(outputs in 2..4 && samplers in 1..units && outputs <= minOf(draw, color),
                    media3FsrcnnxMrtLimitsAllow(outputs, samplers, draw, color, units))
            }
        }
    }

    @Test fun candidateGraphIsRetiredBeforeReferenceAndNeverReentered() {
        for (stage in 0..3) for (cleanupFails in listOf(false, true)) for (retryFails in listOf(false, true)) {
            val failure = IllegalStateException("candidate")
            val cleanup = IllegalStateException("cleanup")
            val reference = IllegalArgumentException("reference")
            val live = mutableSetOf<Int>()
            val created = mutableListOf<Boolean>()
            var serial = 0
            val route = Media3FsrcnnxRoute(true, { candidate ->
                created += candidate
                if (candidate && stage == 0) throw failure
                if (!candidate && retryFails) throw reference
                Pair(candidate, ++serial).also { assertTrue(live.add(it.second)) }
            }, { graph ->
                assertTrue(live.remove(graph.second))
                if (graph.first && cleanupFails) throw cleanup
            }, { it === failure })
            val result = runCatching {
                route.setup { if (it.first && stage == 1) throw failure }
                if (stage == 2) route.setup { if (it.first) throw failure }
                if (stage == 3) route.recover(failure) { assertFalse(it.first) }
            }
            when {
                stage != 0 && cleanupFails -> {
                    assertTrue(result.exceptionOrNull() === failure)
                    assertTrue(failure.suppressed.single() === cleanup)
                    assertTrue(runCatching { route.setup {} }.isFailure)
                    assertEquals(listOf(true), created)
                }
                retryFails -> {
                    assertTrue(result.exceptionOrNull() === reference)
                    assertTrue(reference.suppressed.single() === failure)
                    assertEquals(listOf(true, false), created)
                }
                else -> {
                    assertTrue(result.isSuccess)
                    assertFalse(route.current.first)
                    assertEquals(listOf(true, false), created)
                    assertTrue(runCatching { route.recover(failure) {} }.exceptionOrNull() === failure)
                }
            }
            route.release()
            route.release()
            assertTrue(live.isEmpty())
            assertTrue(runCatching { route.setup {} }.isFailure)
        }
    }

    @Test fun fatalOrUnrecoverableCandidateErrorDoesNotBuildReference() {
        for (failure in listOf(AssertionError("fatal"), IllegalStateException("unsafe"))) {
            var creates = 0
            val route = Media3FsrcnnxRoute<Any>(true, { creates++; throw failure }, {}, { false })
            assertTrue(runCatching { route.setup {} }.exceptionOrNull() === failure)
            assertEquals(1, creates)
            route.release()
        }
    }

    @Test fun invalidBindOrderOrMalformedShaderFailsClosed() {
        val valid = model(14)
        assertNull(media3FsrcnnxPasses(valid.replace("//!BIND MODEL1", "//!BIND UNKNOWN")))
        assertNull(media3FsrcnnxPasses(valid.replace("vec4 hook()", "float hook()")))
        assertNull(media3FsrcnnxPasses(valid.substringBefore("//!DESC aggregation")))
        assertNull(media3FsrcnnxPasses(""))
    }

    @Test fun budgetRequiresAtLeastOnePointThreeTimesAndStaysWithinSourceRate() {
        assertTrue(media3FsrcnnxBudgetAllows("fsrcnnx8", 640, 360, 1280, 720, 30f))
        assertFalse(media3FsrcnnxBudgetAllows("fsrcnnx8", 640, 360, 768, 432, 24f))
        assertFalse(media3FsrcnnxBudgetAllows("fsrcnnx8", 640, 360, 1920, 1080, 24f))
        assertFalse(media3FsrcnnxBudgetAllows("fsrcnnx8", 1280, 720, 1920, 1080, 30f))
        assertFalse(media3FsrcnnxBudgetAllows("fsrcnnx8", 640, 360, 1280, 720, 60f))
        assertTrue(media3FsrcnnxBudgetAllows("fsrcnnx16", 480, 270, 960, 540, 30f))
        assertFalse(media3FsrcnnxBudgetAllows("fsrcnnx16", 640, 360, 1280, 720, 30f))
        assertFalse(media3FsrcnnxBudgetAllows("fsr", 480, 270, 960, 540, 30f))
    }

    @Test fun plannerReportsRealFallbackRatherThanInactiveSelectedShader() {
        for (key in MEDIA3_FSRCNNX_SCALERS) {
            assertEquals(VideoImageCatalog.mpvShaders.getValue(key), VideoImageCatalog.media3Scalers.getValue(key))
            assertTrue(key in MEDIA3_HEAVY_SCALERS)
            assertTrue(key in MEDIA3_SHADER_SCALERS)
            val saved = Media3ImageOptions(enabled = true, scaler = key, superResolution = true)
            assertEquals(key, saved.normalized().scaler)
            assertFalse(saved.normalized().superResolution)
            assertFalse(media3SuperResRowVisible(saved, upscalerVisible = true))
            assertFalse(media3AntiRingRowVisible(saved, true, false))
            assertFalse(media3SigmoidRowVisible(saved, true))
            assertEquals(listOf(Media3Stage.Scale(key)), media3EffectPlan(saved, upscaling = true))
            val fallen = media3EffectPlan(saved, upscaling = true, fsrcnnxAllowed = false)
            assertEquals(listOf(Media3Stage.Scale("catmull_rom")), fallen)
            assertEquals("Catmull-Rom", media3AppliedProcessing(true, "catmull_rom", fallen).upscaler)
            assertTrue(media3EffectPlan(saved, upscaling = false).isEmpty())
        }
    }

    @Test fun oldAndNewSettingsRoundTrip() {
        val codec = Json { encodeDefaults = true }
        val previous = codec.decodeFromString<Media3ImageOptions>(
            """{"enabled":true,"scaler":"anime4k"}""")
        assertEquals("anime4k", previous.normalized().scaler)
        val next = Media3ImageOptions(enabled = true, scaler = "fsrcnnx16",
            sharpening = "cas", gamma = 4)
        assertEquals(next, codec.decodeFromString<Media3ImageOptions>(codec.encodeToString(next)))
    }
}

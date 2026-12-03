@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import java.nio.ByteBuffer

private const val FSRCNNX_TIMING_BATCHES = 5
private const val FSRCNNX_TIMING_FRAMES = 8

private data class FsrcnnxTimingEvidence(
    val medianRatio: Double,
    val maxReferenceNoise: Double,
    val worstTailRatio: Double,
    val nonRegressing: Boolean,
    val materialGain: Boolean,
)

/** A/B/A brackets each candidate with reference samples. Do not average away a slow tail. */
private fun fsrcnnxTimingEvidence(batches: List<Triple<LongArray, LongArray, LongArray>>): FsrcnnxTimingEvidence {
    require(batches.size == FSRCNNX_TIMING_BATCHES)
    fun median(samples: LongArray): Double {
        require(samples.size == FSRCNNX_TIMING_FRAMES && samples.all { it > 0 })
        val sorted = samples.sortedArray()
        return sorted[3] / 2.0 + sorted[4] / 2.0
    }
    var maxNoise = 0.0
    var worstTail = 0.0
    var nonRegressing = true
    val ratios = batches.map { (before, candidate, after) ->
        val a = median(before)
        val b = median(candidate)
        val c = median(after)
        val reference = a / 2.0 + c / 2.0
        maxNoise = maxOf(maxNoise, kotlin.math.abs(a - c) / reference)
        // With eight frames, nearest-rank p95 is the maximum. Use the observed
        // reference envelope, not a threshold that tolerates arbitrary slowdown.
        val tail = candidate.max() / maxOf(before.max(), after.max()).toDouble()
        worstTail = maxOf(worstTail, tail)
        if (b > maxOf(a, c) || tail > 1.0) nonRegressing = false
        b / reference
    }.sorted()
    val ratio = ratios[ratios.size / 2]
    return FsrcnnxTimingEvidence(ratio, maxNoise, worstTail, nonRegressing,
        nonRegressing && ratio <= 0.90 && 1.0 - ratio > maxNoise)
}

/**
 * Real-device offscreen GLES smoke test. Runs production FSRCNNX multi-pass programs on
 * a known constant-gray input and checks GLSL compilation, FP16 FBOs and readback.
 * Android/JVM unit tests cannot guarantee shader compilation on the target GPU.
 */
internal fun auditMedia3FsrcnnxShaders(context: Context, log: (String) -> Unit) {
    Media3AuditEglSession.create(64, 64, log).use {
        val es3 = media3CurrentGlCapabilities().es3
        val textures = mutableListOf<Int>()
        val fbos = mutableListOf<Int>()
        val programs = mutableListOf<BaseGlShaderProgram>()

        fun inputTexture(width: Int, height: Int, patterned: Boolean, phase: Int = 0): Int {
            val tex = GlUtil.createTexture(width, height, false)
            textures += tex
            val bytes = ByteBuffer.allocateDirect(width * height * 4)
            for (y in 0 until height) for (x in 0 until width) {
                bytes.put((if (patterned) (17 * x + 31 * y + phase * 43) and 255 else 128).toByte())
                bytes.put((if (patterned) (43 * x + 11 * y + phase * 71) and 255 else 128).toByte())
                bytes.put((if (patterned) (7 * x + 53 * y + phase * 19) and 255 else 128).toByte())
                bytes.put(255.toByte())
            }
            bytes.position(0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
            GlUtil.checkGlError()
            return tex
        }

        fun execute(label: String, effect: GlEffect, width: Int, expected: Int,
            patterned: Boolean = false, referenceGraph: Boolean = false,
            resizeFrom: Int? = null): Pair<ByteArray, Media3IntermediateFormat?> {
            val program = effect.toGlShaderProgram(context, false) as BaseGlShaderProgram
            programs += program
            if (resizeFrom != null) program.configure(resizeFrom, resizeFrom)
            val size = program.configure(width, width)
            check(size.width == expected && size.height == expected) {
                label + " output " + size.width + "x" + size.height + ", expected " + expected
            }
            val input = inputTexture(width, width, patterned)
            // Exercise an offset output viewport as well as a separate ES3 read binding.
            val output = GlUtil.createTexture(expected + 2, expected + 2, false)
            textures += output
            val fbo = GlUtil.createFboForTexture(output)
            fbos += fbo
            GlUtil.focusFramebufferUsingCurrentContext(fbo, expected, expected)
            GLES20.glViewport(1, 1, expected, expected)
            if (es3) GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
            GlUtil.checkGlError()
            program.drawFrame(input, 0L)
            val graph = program as? Media3FsrcnnxShaderProgram
            if (label.endsWith("MRT candidate")) {
                checkNotNull(graph)
                check(graph.usesFusedFeatures)
                check(graph.fusedMappingLayers == if ("mapping" in label) 4 else 0)
                check(graph.usesFusedResidual == ("residual" in label))
            }
            if (referenceGraph) {
                checkNotNull(graph)
                check(!graph.usesFusedFeatures && graph.fusedMappingLayers == 0 && !graph.usesFusedResidual)
            }
            val predictionFormat = graph?.predictionFormat
            val state = IntArray(4)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, state, 0)
            check(state[0] == fbo)
            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, state, 0)
            check(state.contentEquals(intArrayOf(1, 1, expected, expected)))
            if (es3) {
                GLES30.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, state, 0)
                check(state[0] == 0) { "${label} changed the independent read framebuffer" }
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbo)
            }
            GlUtil.checkGlError()
            val actual = ByteBuffer.allocateDirect(expected * expected * 4)
            GLES20.glReadPixels(1, 1, expected, expected,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, actual)
            GlUtil.checkGlError()
            if (!patterned) for (channel in 0..2) {
                val center = (expected / 2 * expected + expected / 2) * 4
                val value = actual.get(center + channel).toInt() and 255
                check(value in 70..195) { label + " channel " + channel + "=" + value + ", expected gray 128" }
            }
            val result = ByteArray(actual.capacity()).also { actual.position(0); actual.get(it) }
            // Avoid accumulating two full compiled CNN graphs while comparing the models.
            program.release()
            programs.remove(program)
            log("PASS " + label + " real GLES shader, " + width + " to " + expected)
            return result to predictionFormat
        }
        /** Offscreen shader service-time comparison, never part of playback or production admission. */
        fun qualifyWholeGraph(key: String, width: Int, height: Int, outWidth: Int,
            outHeight: Int): FsrcnnxTimingEvidence {
            val geometry = "${width}x${height} to ${outWidth}x${outHeight}"
            check(media3FsrcnnxBudgetAllows(key, width, height, outWidth, outHeight, 30f))
            val textureStart = textures.size
            val fboStart = fbos.size
            val programStart = programs.size
            val reference = Media3FsrcnnxEffect(key, outWidth, outHeight,
                preferFusedFeatures = false, preferFusedMapping = false, preferFusedResidual = false)
                .toGlShaderProgram(context, false) as Media3FsrcnnxShaderProgram
            programs += reference
            // Ordinary production defaults: the benchmark must measure what playback constructs.
            val candidate = Media3FsrcnnxEffect(key, outWidth, outHeight)
                .toGlShaderProgram(context, false) as Media3FsrcnnxShaderProgram
            programs += candidate
            for (program in listOf(reference, candidate)) {
                val size = program.configure(width, height)
                check(size.width == outWidth && size.height == outHeight)
            }
            check(reference.predictionFormat == candidate.predictionFormat &&
                reference.predictionFormat == Media3IntermediateFormat.R16F)
            val inputs = intArrayOf(inputTexture(width, height, false),
                inputTexture(width, height, true), inputTexture(width, height, true, phase = 1))
            val output = GlUtil.createTexture(outWidth, outHeight, false)
            textures += output
            val fbo = GlUtil.createFboForTexture(output)
            fbos += fbo

            fun draw(program: Media3FsrcnnxShaderProgram, index: Int) {
                GlUtil.focusFramebufferUsingCurrentContext(fbo, outWidth, outHeight)
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
                GlUtil.checkGlError()
                program.drawFrame(inputs[index % inputs.size], index * 33333L)
                if (program === candidate) {
                    check(program.usesFusedFeatures && program.fusedMappingLayers == 4 &&
                        program.usesFusedResidual) { "$key full MRT route fell back" }
                } else {
                    check(!program.usesFusedFeatures && program.fusedMappingLayers == 0 &&
                        !program.usesFusedResidual) { "$key reference unexpectedly used MRT" }
                }
            }

            // A fence covers only this isolated test stream. Do not add a glFinish or
            // any per-frame wait to the production graph merely to collect timing.
            fun awaitDraw() {
                val fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
                check(fence != 0L)
                try {
                    val status = GLES30.glClientWaitSync(fence, GLES30.GL_SYNC_FLUSH_COMMANDS_BIT, 10_000_000_000L)
                    check(status == GLES30.GL_ALREADY_SIGNALED || status == GLES30.GL_CONDITION_SATISFIED) {
                        "$key completion fence status=$status"
                    }
                    GlUtil.checkGlError()
                } finally {
                    GLES30.glDeleteSync(fence)
                }
                GlUtil.checkGlError()
            }

            val pixels = ByteBuffer.allocateDirect(outWidth * outHeight * 4)
            fun read(program: Media3FsrcnnxShaderProgram, index: Int): ByteArray {
                draw(program, index)
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbo)
                try {
                    pixels.clear()
                    GLES20.glReadPixels(0, 0, outWidth, outHeight,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
                    GlUtil.checkGlError()
                    return ByteArray(pixels.capacity()).also { pixels.position(0); pixels.get(it) }
                } finally {
                    GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
                }
            }

            // The same scratch slots survive distinct inputs; compare complete RGB output,
            // not a layer, a compile-success marker or a fallback against itself.
            repeat(2 * inputs.size) { frame ->
                val expected = read(reference, frame)
                val actual = read(candidate, frame)
                if (frame % inputs.size != 0) {
                    check((4 until expected.size step 4).any { i ->
                        expected[i] != expected[0] || expected[i + 1] != expected[1] ||
                            expected[i + 2] != expected[2]
                    }) { "$key patterned reference unexpectedly constant" }
                }
                check(expected.contentEquals(actual)) { "$key whole-graph pixel mismatch at $geometry frame=$frame" }
            }
            log("PASS $key whole-graph MRT parity: $geometry")

            fun sample(program: Media3FsrcnnxShaderProgram): LongArray {
                repeat(2) { index -> draw(program, index); awaitDraw() }
                return LongArray(FSRCNNX_TIMING_FRAMES) { index ->
                    val started = System.nanoTime()
                    draw(program, index)
                    awaitDraw()
                    (System.nanoTime() - started).also { check(it > 0) }
                }
            }
            val batches = List(FSRCNNX_TIMING_BATCHES) { batch ->
                val before = sample(reference)
                val optimized = sample(candidate)
                val after = sample(reference)
                log("$key $geometry batch=$batch completion_ns " +
                    "A=${before.joinToString(",")} B=${optimized.joinToString(",")} A2=${after.joinToString(",")}")
                Triple(before, optimized, after)
            }
            val result = fsrcnnxTimingEvidence(batches)
            log("$key $geometry paired median ratio=${result.medianRatio} " +
                "reference noise=${result.maxReferenceNoise} worst tail ratio=${result.worstTailRatio}")
            if (result.nonRegressing) log("PASS $key whole-graph MRT timing: $geometry")
            else log("SKIP $key whole-graph MRT timing outside paired reference envelope: $geometry")
            // Bound fixture memory across the cases; failure paths use the enclosing finally.
            while (programs.size > programStart) programs.removeAt(programs.lastIndex).release()
            while (fbos.size > fboStart) GlUtil.deleteFbo(fbos.removeAt(fbos.lastIndex))
            while (textures.size > textureStart) GlUtil.deleteTexture(textures.removeAt(textures.lastIndex))
            return result
        }

        try {
            val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
            val version = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
            val hasFp16 = "GL_EXT_color_buffer_half_float" in extensions ||
                (version.contains("OpenGL ES 3") && "GL_EXT_color_buffer_float" in extensions)
            if (!media3FragmentHighp() || !hasFp16) {
                log("SKIP FSRCNNX GL: no fragment highp or renderable FP16")
                return
            }
            execute("FSRCNNX 8", Media3FsrcnnxEffect("fsrcnnx8", 32, 32), 16, 32)
            execute("FSRCNNX 16", Media3FsrcnnxEffect("fsrcnnx16", 32, 32), 16, 32)
            // Exercise the complete original and preferred prediction paths with
            // nonconstant RGB and an odd input extent, including final bilinear scaling.
            for (key in listOf("fsrcnnx8", "fsrcnnx16")) {
                val reference = execute("$key RGBA prediction reference",
                    Media3FsrcnnxEffect(key, 31, 31, preferRedPrediction = false,
                        preferFusedFeatures = false, preferFusedMapping = false, preferFusedResidual = false),
                    17, 31, patterned = true, referenceGraph = true)
                val candidate = execute("$key preferred luma prediction",
                    Media3FsrcnnxEffect(key, 31, 31, preferFusedFeatures = false,
                        preferFusedMapping = false, preferFusedResidual = false),
                    17, 31, patterned = true, referenceGraph = true)
                val referenceFormat = checkNotNull(reference.second)
                val candidateFormat = checkNotNull(candidate.second)
                check(referenceFormat != Media3IntermediateFormat.R16F)
                log("$key prediction formats: reference=$referenceFormat candidate=$candidateFormat")
                val optimized = referenceFormat == Media3IntermediateFormat.RGBA16F &&
                    candidateFormat == Media3IntermediateFormat.R16F
                if (optimized || referenceFormat == candidateFormat) {
                    check(reference.first.contentEquals(candidate.first)) {
                        "$key prediction storage changed output pixels"
                    }
                }
                if (optimized) {
                    log("PASS $key full-frame prediction format parity R16F")
                } else {
                    // A working fallback is not evidence that the FP16 red target was used.
                    if (referenceFormat == candidateFormat) log("PASS $key fallback prediction parity")
                    log("SKIP $key R16F prediction qualification: reference=$referenceFormat candidate=$candidateFormat")
                }
            }
            if (es3) {
                for (key in listOf("fsrcnnx8", "fsrcnnx16")) {
                    for ((sourceSize, outputSize) in listOf(17 to 31, 16 to 32)) {
                        val reference = execute("$key separate feature reference",
                            Media3FsrcnnxEffect(key, outputSize, outputSize, preferRedPrediction = false,
                                preferFusedFeatures = false, preferFusedMapping = false, preferFusedResidual = false),
                            sourceSize, outputSize, patterned = true, referenceGraph = true)
                        val candidate = execute("$key MRT candidate",
                            Media3FsrcnnxEffect(key, outputSize, outputSize, preferRedPrediction = false,
                                preferFusedFeatures = true, preferFusedMapping = false, preferFusedResidual = false),
                            sourceSize, outputSize, patterned = true)
                        check(reference.second == candidate.second && reference.first.contentEquals(candidate.first)) {
                            "$key feature MRT changed output pixels"
                        }
                        log("PASS $key feature MRT parity: $sourceSize to $outputSize")
                        val full = execute("$key feature and mapping MRT candidate",
                            Media3FsrcnnxEffect(key, outputSize, outputSize, preferRedPrediction = false,
                                preferFusedFeatures = true, preferFusedMapping = true, preferFusedResidual = false),
                            sourceSize, outputSize, patterned = true)
                        check(reference.second == full.second && reference.first.contentEquals(full.first)) {
                            "$key mapping MRT changed output pixels"
                        }
                        log("PASS $key mapping MRT parity: $sourceSize to $outputSize")
                        val residual = execute("$key feature mapping residual MRT candidate",
                            Media3FsrcnnxEffect(key, outputSize, outputSize, preferRedPrediction = false,
                                preferFusedFeatures = true, preferFusedMapping = true, preferFusedResidual = true),
                            sourceSize, outputSize, patterned = true)
                        check(reference.second == residual.second && reference.first.contentEquals(residual.first)) {
                            "$key residual MRT changed output pixels"
                        }
                        log("PASS $key residual MRT parity: $sourceSize to $outputSize")
                    }
                }
                for (key in listOf("fsrcnnx8", "fsrcnnx16")) {
                    val fallbackReference = execute("$key transactional reference",
                        Media3FsrcnnxEffect(key, 31, 31, preferRedPrediction = false,
                            preferFusedFeatures = false, preferFusedMapping = false, preferFusedResidual = false),
                        17, 31, patterned = true, referenceGraph = true)
                    for (point in Media3FsrcnnxFaultPoint.entries) {
                        var injected = false
                        val recovered = execute("$key fallback " + point,
                            Media3FsrcnnxEffect(key, 31, 31, preferRedPrediction = false,
                                preferFusedFeatures = true, preferFusedMapping = true, preferFusedResidual = true,
                                auditFault = { actual ->
                                    if (actual == point && !injected) {
                                        injected = true
                                        error("injected FSRCNNX " + point)
                                    }
                                }), 17, 31, patterned = true, referenceGraph = true)
                        check(injected && fallbackReference.second == recovered.second &&
                            fallbackReference.first.contentEquals(recovered.first)) {
                            "FSRCNNX fallback failed at " + point
                        }
                        log("PASS $key transactional same-model fallback " + point)
                    }
                    var targets = 0
                    val resized = execute("$key resize fallback",
                        Media3FsrcnnxEffect(key, 31, 31, preferRedPrediction = false,
                            preferFusedFeatures = true, preferFusedMapping = true, preferFusedResidual = true,
                            auditFault = { point ->
                                if (point == Media3FsrcnnxFaultPoint.TARGET && ++targets == 7) {
                                    error("injected FSRCNNX resize target failure")
                                }
                            }), 17, 31, patterned = true, referenceGraph = true, resizeFrom = 16)
                    check(targets == 7 && fallbackReference.second == resized.second &&
                        fallbackReference.first.contentEquals(resized.first))
                    log("PASS $key transactional resize fallback")
                }
                for (key in listOf("fsrcnnx8", "fsrcnnx16")) {
                    val small = qualifyWholeGraph(key, 160, 90, 240, 135)
                    val maximum = if (key == "fsrcnnx8") qualifyWholeGraph(key, 640, 360, 1280, 720)
                        else qualifyWholeGraph(key, 480, 270, 960, 540)
                    if (small.nonRegressing && maximum.nonRegressing &&
                        (small.materialGain || maximum.materialGain)) {
                        log("PASS $key whole-graph MRT material gain")
                    } else log("SKIP $key whole-graph MRT material gain not established")
                }
            } else log("SKIP FSRCNNX feature MRT: needs GLES3")
            // Use the same offset viewport and independent read-FBO checks for the
            // remaining fragment scalers, including the no-intermediate fast paths.
            execute("Mitchell separable", Media3KernelEffect("mitchell", 32, 32), 16, 32)
            execute("Mitchell downscale", Media3KernelEffect("mitchell", 16, 16, downscaling = true), 32, 16)
            execute("EWA Lanczos polar", Media3KernelEffect("ewa_lanczos", 32, 32), 16, 32)
            execute("Oversample direct", Media3KernelEffect("oversample", 32, 32), 16, 32)
            execute("RAVU Lite active", Media3RavuEffect("ravu_lite_r3", 32, 32), 16, 32)
            execute("RAVU Lite direct", Media3RavuEffect("ravu_lite_r3", 32, 32), 32, 32)
            auditMedia3GraphPass(log)
            val original = fbos[0]
            val scratch = fbos[1]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, original)
            if (es3) GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
            GLES20.glViewport(2, 3, 16, 16)
            GlUtil.checkGlError()
            val failure = IllegalStateException("injected pass failure")
            val tracker = Media3FrameTargets()
            val actualFailure = runCatching {
                tracker.render(es3) {
                    focus(scratch, 16, 16)
                    throw failure
                }
            }.exceptionOrNull()
            check(actualFailure === failure)
            val restored = IntArray(4)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, restored, 0)
            check(restored[0] == original)
            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, restored, 0)
            check(restored.contentEquals(intArrayOf(2, 3, 16, 16)))
            if (es3) {
                GLES30.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, restored, 0)
                check(restored[0] == 0)
            }
            GlUtil.checkGlError()
            log("PASS multipass framebuffer and viewport restoration")
        } finally {
            programs.forEach { val _ = runCatching { it.release() } }
            fbos.forEach { val _ = runCatching { GlUtil.deleteFbo(it) } }
            textures.forEach { val _ = runCatching { GlUtil.deleteTexture(it) } }
        }
    }
}

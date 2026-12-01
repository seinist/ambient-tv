@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import java.nio.ByteBuffer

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

        fun inputTexture(width: Int, height: Int, patterned: Boolean): Int {
            val tex = GlUtil.createTexture(width, height, false)
            textures += tex
            val bytes = ByteBuffer.allocateDirect(width * height * 4)
            for (y in 0 until height) for (x in 0 until width) {
                bytes.put((if (patterned) (17 * x + 31 * y) and 255 else 128).toByte())
                bytes.put((if (patterned) (43 * x + 11 * y) and 255 else 128).toByte())
                bytes.put((if (patterned) (7 * x + 53 * y) and 255 else 128).toByte())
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
            programs.forEach { runCatching { it.release() } }
            fbos.forEach { runCatching { GlUtil.deleteFbo(it) } }
            textures.forEach { runCatching { GlUtil.deleteTexture(it) } }
        }
    }
}

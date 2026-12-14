@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Real-device offscreen GLES smoke test. Runs production SSim multi-pass programs on
 * consecutive neutral/colored frames, noninteger ratios and resize/reconfigure cycles.
 * Full-frame checks catch phase-dependent cubic-weight errors that exact 2x and center-only
 * samples miss. Repeated edge frames also detect stale intermediate textures.
 * Android/JVM unit tests cannot guarantee shader compilation on the target GPU.
 */
internal fun auditMedia3SsimShaders(context: Context, log: (String) -> Unit) {
    Media3AuditEglSession.create(64, 64, log).use {
        auditMedia3GraphProgramRollback(log)
        fun uploadFrame(texture: Int, width: Int, height: Int, rgb: IntArray?) {
            val bytes = ByteBuffer.allocateDirect(width * height * 4)
            for (y in 0 until height) for (x in 0 until width) {
                val color = rgb ?: when {
                    x < width / 3 && y in height / 3 until height * 2 / 3 -> intArrayOf(24, 200, 40)
                    x < width / 2 -> intArrayOf(210, 40, 24)
                    else -> intArrayOf(24, 40, 210)
                }
                color.forEach { bytes.put(it.toByte()) }
                bytes.put(255.toByte())
            }
            bytes.position(0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
            GlUtil.checkGlError()
        }

        fun execute(label: String, effect: GlEffect, sizes: List<IntArray>, referenceEffect: GlEffect) {
            val program = effect.toGlShaderProgram(context, false) as Media3SsimProgram
            var referenceProgram: Media3SsimProgram? = null
            var varianceComparisons = 0
            var varianceFallback = false
            val es3 = GLES20.glGetString(GLES20.GL_VERSION).orEmpty().contains("OpenGL ES 3")
            val state = IntArray(4)
            val samples = listOf(
                "dark gray" to intArrayOf(32, 32, 32),
                "gray" to intArrayOf(128, 128, 128),
                "red" to intArrayOf(210, 40, 24),
                "green" to intArrayOf(24, 200, 40),
                "blue" to intArrayOf(24, 40, 210),
                "edges" to null,
                "gray again" to intArrayOf(128, 128, 128),
                "edges again" to null,
            )
            try {
                val reference = referenceEffect.toGlShaderProgram(context, false) as Media3SsimProgram
                referenceProgram = reference
                check(reference.resizeMode == SsimResizeMode.REFERENCE)
                for ((width, height, expectedWidth, expectedHeight) in sizes) {
                    val size = program.configure(width, height)
                    check(size.width == expectedWidth && size.height == expectedHeight) {
                        "$label output ${size.width}x${size.height}, expected ${expectedWidth}x$expectedHeight"
                    }
                    // A compatible configure must keep the same resource generation.
                    val repeated = program.configure(width, height)
                    check(repeated.width == size.width && repeated.height == size.height)
                    repeat(2) {
                        val referenceSize = reference.configure(width, height)
                        check(referenceSize.width == size.width && referenceSize.height == size.height)
                    }
                    val referenceFormat = reference.varianceFormat
                    val candidateFormat = program.varianceFormat
                    if (referenceFormat == null) {
                        check(candidateFormat == null)
                    } else {
                        check(referenceFormat == Media3IntermediateFormat.RGBA16F)
                        check(candidateFormat == Media3IntermediateFormat.RG16F ||
                            candidateFormat == Media3IntermediateFormat.RGBA16F)
                        if (candidateFormat != Media3IntermediateFormat.RG16F) varianceFallback = true
                    }
                    var input = 0
                    var output = 0
                    var fbo = 0
                    try {
                        input = GlUtil.createTexture(width, height, false)
                        output = GlUtil.createTexture(expectedWidth + 2, expectedHeight + 4, false)
                        fbo = GlUtil.createFboForTexture(output)
                        var firstEdges: ByteArray? = null
                        samples.forEachIndexed { frame, (name, rgb) ->
                            uploadFrame(input, width, height, rgb)
                            fun render(selected: BaseGlShaderProgram): ByteArray {
                                GlUtil.focusFramebufferUsingCurrentContext(fbo, expectedWidth + 2, expectedHeight + 4)
                                GLES20.glClearColor(0f, 0f, 0f, 0f)
                                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                                GLES20.glViewport(1, 2, expectedWidth, expectedHeight)
                                if (es3) GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
                                selected.drawFrame(input, frame * 33_333L)
                                GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, state, 0)
                                check(state[0] == fbo) { "$label changed the output framebuffer" }
                                GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, state, 0)
                                check(state.contentEquals(intArrayOf(1, 2, expectedWidth, expectedHeight))) {
                                    "$label changed the output viewport"
                                }
                                if (es3) {
                                    GLES20.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, state, 0)
                                    check(state[0] == 0) { "$label changed the independent read framebuffer" }
                                    GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbo)
                                }
                                val actual = ByteBuffer.allocateDirect(expectedWidth * expectedHeight * 4)
                                GLES20.glReadPixels(1, 2, expectedWidth, expectedHeight,
                                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, actual)
                                GlUtil.checkGlError()
                                val pixels = ByteArray(actual.capacity())
                                actual.position(0)
                                actual.get(pixels)
                                return pixels
                            }
                            val expectedPixels = render(reference)
                            val pixels = render(program)
                            check(expectedPixels.contentEquals(pixels)) { "$label resize/variance storage parity failed at ${width}x$height $name" }
                            if (candidateFormat == Media3IntermediateFormat.RG16F) varianceComparisons++
                            for (pixel in 0 until expectedWidth * expectedHeight) {
                                check((pixels[pixel * 4 + 3].toInt() and 255) == 255) { "$label $name alpha" }
                                if (rgb != null) {
                                    for (channel in 0..2) {
                                        val value = pixels[pixel * 4 + channel].toInt() and 255
                                        check(abs(value - rgb[channel]) <= 6) {
                                            "$label ${width}x$height $name pixel $pixel channel $channel=$value, expected ${rgb[channel]}"
                                        }
                                    }
                                    if (rgb[0] == rgb[1] && rgb[1] == rgb[2]) {
                                        val values = (0..2).map { pixels[pixel * 4 + it].toInt() and 255 }
                                        check(values.max() - values.min() <= 2) { "$label $name gained a tint" }
                                    }
                                }
                            }
                            if (rgb == null) {
                                firstEdges?.let { check(it.contentEquals(pixels)) { "$label stale edge-frame data" } }
                                    ?: run { firstEdges = pixels }
                            }
                        }
                        log("PASS $label ${width}x$height to ${expectedWidth}x$expectedHeight, ${samples.size} consecutive frames")
                    } finally {
                        if (fbo != 0) GlUtil.deleteFbo(fbo)
                        if (output != 0) GlUtil.deleteTexture(output)
                        if (input != 0) GlUtil.deleteTexture(input)
                    }
                }
            } finally {
                media3ReleaseShaderResources({ program.release() }, { referenceProgram?.release() })
                program.release() // terminal teardown is idempotent
            }
            check(runCatching { program.configure(sizes.first()[0], sizes.first()[1]) }
                .exceptionOrNull() is IllegalStateException) { "$label accepted configure after release" }
            log("PASS $label compatible configure and terminal release lifecycle")
            if (program.resizeMode == SsimResizeMode.REFERENCE) {
                log("SKIP $label specialized resize qualification: compile fallback")
            } else {
                log("PASS $label specialized resize: ${sizes.size * samples.size} exact full-frame comparisons")
            }
            if (varianceFallback) {
                log("SKIP $label RG16F variance qualification: RGBA16F fallback")
            } else if (varianceComparisons > 0) {
                check(varianceComparisons == sizes.size * samples.size)
                log("PASS $label RG16F variance: $varianceComparisons exact full-frame comparisons")
            }
        }
        val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
        val version = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
        val hasFp16 = "GL_EXT_color_buffer_half_float" in extensions ||
            (version.contains("OpenGL ES 3") && "GL_EXT_color_buffer_float" in extensions)
        // Exercise the compatibility allocator even on a context without FP16.
        val capabilities = media3CurrentGlCapabilities()
        val fallback = capabilities.copy(halfFloatTarget = false)
        val rgba8 = media3Intermediate(8, 8, false, fallback)
        try {
            GlUtil.focusFramebufferUsingCurrentContext(rgba8.fbo, 8, 8)
            GLES20.glClearColor(1f, 0f, 1f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            val pixel = ByteBuffer.allocateDirect(4)
            GLES20.glReadPixels(4, 4, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixel)
            GlUtil.checkGlError()
            check((pixel.get(0).toInt() and 255) == 255 && pixel.get(1).toInt() == 0 &&
                (pixel.get(2).toInt() and 255) == 255 && (pixel.get(3).toInt() and 255) == 255)
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            rgba8.release()
        }
        if (capabilities.halfFloatPool) {
            val rgba16f = media3Intermediate(8, 8, true, capabilities)
            try {
                GlUtil.focusFramebufferUsingCurrentContext(rgba16f.fbo, 8, 8)
                check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE)
                GlUtil.checkGlError()
            } finally {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                rgba16f.release()
            }
        }
        log("PASS shared mutable texture compatibility allocator")
        if (!media3FragmentHighp() || !hasFp16) {
            log("SKIP SSim GL: no fragment highp or renderable FP16")
            return
        }
        // Allocate and retire real targets while a foreign draw FBO remains bound.
        val caps = media3CurrentGlCapabilities()
        val outer = media3Intermediate(8, 8, false, caps)
        try {
            GlUtil.focusFramebufferUsingCurrentContext(outer.fbo, 8, 8)
            if (caps.es3) GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
            val state = IntArray(1)
            fun checkBindings() {
                GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, state, 0)
                check(state[0] == outer.fbo)
                if (caps.es3) {
                    GLES20.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, state, 0)
                    check(state[0] == 0)
                }
                GlUtil.checkGlError()
            }
            val retired = media3SsimIntermediate(8, 8, caps)
            try {
                checkBindings()
                check(GLES20.glIsTexture(retired.texture) && GLES20.glIsFramebuffer(retired.fbo))
            } finally {
                retired.release()
            }
            check(!GLES20.glIsTexture(retired.texture) && !GLES20.glIsFramebuffer(retired.fbo))
            val successor = media3Intermediate(8, 8, false, caps)
            try {
                retired.release()
                check(GLES20.glIsTexture(successor.texture) && GLES20.glIsFramebuffer(successor.fbo))
                checkBindings()
            } finally {
                successor.release()
            }
            log("PASS shared intermediate allocation, binding restoration and terminal release")
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            outer.release()
        }
        execute("SSimDown", Media3SsimDownEffect(16, 12), listOf(
            intArrayOf(32, 24, 16, 12), intArrayOf(29, 21, 16, 11), intArrayOf(32, 24, 16, 12),
        ), Media3SsimDownEffect(16, 12, forceReferenceResize = true))
        val superSizes = listOf(
            intArrayOf(16, 12, 32, 24), intArrayOf(19, 13, 32, 22), intArrayOf(16, 12, 32, 24),
        )
        execute("SSimSuper Cubic", Media3SsimSuperEffect(
            Media3CubicScaleEffect(32, 24, b = 0f, c = 0.5f)), superSizes,
            Media3SsimSuperEffect(Media3CubicScaleEffect(32, 24, b = 0f, c = 0.5f),
                forceReferenceResize = true, forceReferenceVariance = true))
        execute("SSimSuper Lanczos3", Media3SsimSuperEffect(
            Media3KernelEffect("ssim_lanczos3", 32, 24, sigmoid = false)), superSizes,
            Media3SsimSuperEffect(Media3KernelEffect("ssim_lanczos3", 32, 24, sigmoid = false),
                forceReferenceResize = true, forceReferenceVariance = true))
    }
}

/** A failed graph pass must retire its earlier linked passes before reference fallback. */
private fun auditMedia3GraphProgramRollback(log: (String) -> Unit) {
    val vertex = """#version 100
attribute vec4 aFramePosition;
varying mediump vec2 vTexSamplingCoord;
void main() { gl_Position = aFramePosition; vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5; }
"""
    val fragment = """#version 100
precision mediump float;
uniform sampler2D uTexSampler;
varying mediump vec2 vTexSamplingCoord;
void main() { gl_FragColor = texture2D(uTexSampler, vTexSamplingCoord); }
"""
    val vertices = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())
    fun linked(owner: Media3ShaderResources, source: String = fragment, sampler: String = "uTexSampler"): Int {
        Media3GraphPass.create(owner, vertices, source, listOf(sampler), booleanArrayOf(true), vertex = vertex)
        val current = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, current, 0)
        GlUtil.checkGlError()
        check(current[0] != 0 && GLES20.glIsProgram(current[0]))
        return current[0]
    }
    for (compileFailure in listOf(true, false)) {
        val owner = Media3ShaderResources()
        try {
            val previous = linked(owner)
            if (compileFailure) {
                val error = runCatching { linked(owner, fragment + "\ninvalid_shader_token\n") }.exceptionOrNull()
                check(error is androidx.media3.common.VideoFrameProcessingException)
            } else {
                val error = runCatching { linked(owner, sampler = "uMissingRequiredSampler") }.exceptionOrNull()
                check(error is IllegalStateException)
            }
            // A deleted current program survives until unbound. Match Media3's API 28
            // workaround, where actual program deletion is deferred to context teardown.
            GLES20.glUseProgram(0)
            GlUtil.checkGlError()
            if (android.os.Build.VERSION.SDK_INT != 28) check(!GLES20.glIsProgram(previous))
            check(runCatching { owner.build { Unit } }.isFailure)
        } finally {
            GLES20.glUseProgram(0)
            owner.release()
        }
        val successor = Media3ShaderResources()
        try {
            linked(successor)
        } finally {
            GLES20.glUseProgram(0)
            successor.release()
        }
        GlUtil.checkGlError()
    }
    log("PASS graph program construction rollback and successor isolation")
}

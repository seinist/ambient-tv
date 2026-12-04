@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import java.nio.ByteBuffer

/**
 * Real-device offscreen GLES smoke test. Runs production NNEDI3 multi-pass programs on
 * a known constant-gray input and checks GLSL compilation, FP16 FBOs and readback.
 * Android/JVM unit tests cannot guarantee shader compilation on the target GPU.
 */
internal fun auditMedia3Nnedi3Shaders(context: Context, log: (String) -> Unit, full: Boolean = false) {
    Media3AuditEglSession.create(64, 64, log).use {
        val textures = mutableListOf<Int>()
        val fbos = mutableListOf<Int>()
        val programs = mutableListOf<BaseGlShaderProgram>()

        fun grayTexture(width: Int, height: Int): Int {
            val tex = GlUtil.createTexture(width, height, false)
            textures += tex
            val bytes = ByteBuffer.allocateDirect(width * height * 4)
            repeat(width * height) {
                bytes.put(128.toByte()); bytes.put(128.toByte()); bytes.put(128.toByte()); bytes.put(255.toByte())
            }
            bytes.position(0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
            GlUtil.checkGlError()
            return tex
        }

        fun execute(label: String, effect: GlEffect, width: Int, expected: Int) {
            val program = effect.toGlShaderProgram(context, false) as BaseGlShaderProgram
            programs += program
            val size = program.configure(width, width)
            check(size.width == expected && size.height == expected) {
                label + " output " + size.width + "x" + size.height + ", expected " + expected
            }
            val input = grayTexture(width, width)
            val output = GlUtil.createTexture(expected, expected, false)
            textures += output
            val fbo = GlUtil.createFboForTexture(output)
            fbos += fbo
            GlUtil.focusFramebufferUsingCurrentContext(fbo, expected, expected)
            program.drawFrame(input, 0L)
            val actual = ByteBuffer.allocateDirect(4)
            GLES20.glReadPixels(expected / 2, expected / 2, 1, 1,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, actual)
            GlUtil.checkGlError()
            for (channel in 0..2) {
                val value = actual.get(channel).toInt() and 255
                check(value in 103..153) { label + " channel " + channel + "=" + value + ", expected gray 128" }
            }
            // Do not retain earlier compiled CNNs while the reference/candidate
            // graph runs. The largest pinned models are deliberately expensive.
            program.release()
            programs.remove(program)
            log("PASS " + label + " real GLES shader, " + width + " to " + expected)
        }
        // Compare both production graphs on the same nonuniform image, including
        // odd geometry, colored edges, interpolation, and the original RGBA path.
        fun compareLumaStorage(key: String) {
            val width = 17
            val height = 13
            val outW = width * 2
            val outH = height * 2
            val input = GlUtil.createTexture(width, height, false)
            textures += input
            val bytes = ByteBuffer.allocateDirect(width * height * 4)
            for (y in 0 until height) for (x in 0 until width) {
                bytes.put(((x * 17 + y * 31) and 255).toByte())
                bytes.put(((x * 43 + y * 11) and 255).toByte())
                bytes.put(((x * 7 + y * 53) and 255).toByte())
                bytes.put(255.toByte())
            }
            bytes.position(0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
            GlUtil.checkGlError()
            val output = GlUtil.createTexture(outW, outH, false)
            textures += output
            val fbo = GlUtil.createFboForTexture(output)
            fbos += fbo
            fun render(singleChannel: Boolean): Pair<ByteArray, List<Media3IntermediateFormat>> {
                val program = Media3Nnedi3Effect(key, outW, outH,
                    preferSingleChannel = singleChannel).toGlShaderProgram(context, false) as Media3Nnedi3Program
                try {
                    val size = program.configure(width, height)
                    check(size.width == outW && size.height == outH)
                    GlUtil.focusFramebufferUsingCurrentContext(fbo, outW, outH)
                    // Prevent a no-op or partial candidate draw from matching stale reference pixels.
                    GLES20.glClearColor(0f, 0f, 0f, 0f)
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                    GlUtil.checkGlError()
                    program.drawFrame(input, 0L)
                    val readback = ByteBuffer.allocateDirect(outW * outH * 4)
                    GLES20.glReadPixels(0, 0, outW, outH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, readback)
                    GlUtil.checkGlError()
                    val pixels = ByteArray(outW * outH * 4).also { readback.position(0); readback.get(it) }
                    check((3 until pixels.size step 4).all { pixels[it] == 255.toByte() }) {
                        "$key frame not fully rendered"
                    }
                    return pixels to program.intermediateFormats
                } finally {
                    program.release()
                }
            }
            val (referencePixels, referenceFormats) = render(false)
            val (candidatePixels, candidateFormats) = render(true)
            check(referenceFormats.size == 4 && candidateFormats.size == 4)
            check(referenceFormats.none { it == Media3IntermediateFormat.R16F })
            val optimized = referenceFormats.all { it == Media3IntermediateFormat.RGBA16F } &&
                candidateFormats.all { it == Media3IntermediateFormat.R16F }
            val comparable = referenceFormats.zip(candidateFormats).all { (reference, candidate) ->
                reference == candidate ||
                    (reference == Media3IntermediateFormat.RGBA16F && candidate == Media3IntermediateFormat.R16F)
            }
            log("$key intermediate formats: reference=$referenceFormats candidate=$candidateFormats")
            if (comparable) {
                check(referencePixels.contentEquals(candidatePixels)) { "$key single-channel pixel parity failed" }
            }
            if (optimized) {
                log("PASS $key full-frame intermediate format parity R16F x4")
            } else {
                if (comparable) log("PASS $key compatible intermediate parity")
                log("SKIP $key R16F intermediate qualification: reference=$referenceFormats candidate=$candidateFormats")
            }
        }

        try {
            val version = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
            if (!media3FragmentHighp() || !version.contains("OpenGL ES 3")) {
                log("SKIP NNEDI3 GL: needs GLES3 with highp fragments")
                return
            }
            execute("NNEDI3 16", Media3Nnedi3Effect("nnedi3_nns16", 32, 32), 16, 32)
            execute("NNEDI3 32", Media3Nnedi3Effect("nnedi3_nns32", 32, 32), 16, 32)
            compareLumaStorage("nnedi3_nns16")
            compareLumaStorage("nnedi3_nns32")
            if (full) {
                execute("NNEDI3 64", Media3Nnedi3Effect("nnedi3_nns64", 32, 32), 16, 32)
                execute("NNEDI3 128", Media3Nnedi3Effect("nnedi3_nns128", 32, 32), 16, 32)
                execute("NNEDI3 256", Media3Nnedi3Effect("nnedi3_nns256", 32, 32), 16, 32)
                execute("NNEDI3 256 win8x6", Media3Nnedi3Effect("nnedi3_nns256_win8x6", 32, 32), 16, 32)
                for (key in listOf("nnedi3_nns64", "nnedi3_nns128", "nnedi3_nns256", "nnedi3_nns256_win8x6")) {
                    compareLumaStorage(key)
                }
            }
        } finally {
            programs.forEach { val _ = runCatching { it.release() } }
            fbos.forEach { val _ = runCatching { GlUtil.deleteFbo(it) } }
            textures.forEach { val _ = runCatching { GlUtil.deleteTexture(it) } }
        }
    }
}

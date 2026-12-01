@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import java.nio.ByteBuffer

/**
 * Real-device offscreen GLES smoke test. Runs production Neural Compute multi-pass programs on
 * a known constant-gray input and checks GLSL compilation, FP16 FBOs and readback.
 * Android/JVM unit tests cannot guarantee shader compilation on the target GPU.
 */
internal fun auditMedia3NeuralComputeShaders(context: Context, log: (String) -> Unit, full: Boolean = false) {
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
                check(value in 40..210) { label + " channel " + channel + "=" + value + ", expected gray 128" }
            }
            log("PASS " + label + " real GLES shader, " + width + " to " + expected)
        }
        // Compare the entire output of the same long-lived production program against
        // a freshly linked instance. Repeated configure, changing input pixels, odd
        // resize and return to the original dimensions must not expose stale targets.
        fun patternedFrame(program: BaseGlShaderProgram, width: Int, height: Int,
                           seed: Int, pts: Long, offset: Boolean = false): Pair<Pair<Int, Int>, ByteArray> {
            val size = program.configure(width, height)
            val input = GlUtil.createTexture(width, height, false)
            textures += input
            val bytes = ByteBuffer.allocateDirect(width * height * 4)
            for (y in 0 until height) for (x in 0 until width) {
                bytes.put(((x * 17 + y * 31 + seed * 71) and 255).toByte())
                bytes.put(((x * 43 + y * 11 + seed * 29) and 255).toByte())
                bytes.put(((x * 7 + y * 53 + seed * 97) and 255).toByte())
                bytes.put(255.toByte())
            }
            bytes.position(0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
            val x = if (offset) 1 else 0
            val y = if (offset) 2 else 0
            val output = GlUtil.createTexture(size.width + x * 2, size.height + y * 2, false)
            textures += output
            val fbo = GlUtil.createFboForTexture(output)
            fbos += fbo
            GlUtil.focusFramebufferUsingCurrentContext(fbo, size.width + x * 2, size.height + y * 2)
            GLES20.glViewport(x, y, size.width, size.height)
            GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
            program.drawFrame(input, pts)
            val state = IntArray(4)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, state, 0)
            check(state[0] == fbo) { "Neural compute changed the output framebuffer" }
            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, state, 0)
            check(state.contentEquals(intArrayOf(x, y, size.width, size.height))) {
                "Neural compute changed the output viewport"
            }
            GLES20.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, state, 0)
            check(state[0] == 0) { "Neural compute changed the independent read framebuffer" }
            GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, state, 0)
            check(state[0] == 0) { "Neural compute left its program bound" }
            GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbo)
            val pixels = ByteBuffer.allocateDirect(size.width * size.height * 4)
            GLES20.glReadPixels(x, y, size.width, size.height,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            GlUtil.checkGlError()
            val result = ByteArray(pixels.capacity())
            pixels.position(0)
            pixels.get(result)
            return (size.width to size.height) to result
        }

        fun compareSharedDot(key: String) {
            for ((width, height) in listOf(16 to 16, 19 to 13)) {
                fun render(shared: Boolean): Pair<Pair<Int, Int>, ByteArray> {
                    val program = Media3NeuralComputeEffect(key, 32, 32, preferSharedDot = shared)
                        .toGlShaderProgram(context, false) as BaseGlShaderProgram
                    try {
                        return patternedFrame(program, width, height, 7, 0L, offset = true)
                    } finally {
                        program.release()
                    }
                }
                val reference = render(false)
                val candidate = render(true)
                check(reference.first == candidate.first && reference.second.contentEquals(candidate.second)) {
                    "$key shared signed dot changed output pixels"
                }
                log("PASS $key shared signed dot parity: ${width}x$height")
            }
        }

        fun compareCompactArtCnn(key: String) {
            for ((width, height) in listOf(16 to 16, 19 to 13)) {
                fun render(compact: Boolean): Pair<Pair<Int, Int>, ByteArray> {
                    val program = Media3NeuralComputeEffect(key, 32, 32, preferCompactArtCnn = compact)
                        .toGlShaderProgram(context, false) as BaseGlShaderProgram
                    try {
                        return patternedFrame(program, width, height, 7, 0L, offset = true)
                    } finally {
                        program.release()
                    }
                }
                val reference = render(false)
                val candidate = render(true)
                check(reference.first == candidate.first && reference.second.contentEquals(candidate.second)) {
                    "$key compact workgroup changed output pixels"
                }
                log("PASS $key compact workgroup parity: ${width}x$height")
            }
        }

        fun executeLifecycle(key: String) {
            val effect = Media3NeuralComputeEffect(key, 32, 32)
            val reused = effect.toGlShaderProgram(context, false) as BaseGlShaderProgram
            programs += reused
            var first: ByteArray? = null
            try {
                val sequence = listOf(16 to 16, 16 to 16, 19 to 13, 16 to 16)
                sequence.forEachIndexed { index, (width, height) ->
                    // Fresh reference on the same driver, not a baseline-build parity claim.
                    val fresh = effect.toGlShaderProgram(context, false) as BaseGlShaderProgram
                    try {
                        val pts = index * 33_333L
                        val expected = patternedFrame(fresh, width, height, index, pts)
                        val actual = patternedFrame(reused, width, height, index, pts, offset = true)
                        check(actual.first == expected.first && actual.second.contentEquals(expected.second)) {
                            "$key stale or divergent output after configure $index ($width x $height)"
                        }
                        if (index == 0) first = actual.second
                        if (index == 1) check(!actual.second.contentEquals(checkNotNull(first))) {
                            "$key output did not respond to changed input"
                        }
                    } finally {
                        fresh.release()
                    }
                }
                log("PASS $key full-frame repeated configure/resize parity")
            } finally {
                programs.remove(reused)
                reused.release()
            }
            check(runCatching { reused.configure(16, 16) }.exceptionOrNull() is IllegalStateException)
            check(runCatching { reused.drawFrame(0, 0L) }.exceptionOrNull() is IllegalStateException)
            val successor = effect.toGlShaderProgram(context, false) as BaseGlShaderProgram
            try {
                val before = patternedFrame(successor, 16, 16, 5, 0L)
                // A driver may recycle the old GL names. Releasing the retired owner
                // again must not delete any resource belonging to its successor.
                reused.release()
                val after = patternedFrame(successor, 16, 16, 5, 0L)
                check(before.first == after.first && before.second.contentEquals(after.second)) {
                    "$key repeated release corrupted a successor program"
                }
            } finally {
                successor.release()
            }
            log("PASS $key terminal release and successor isolation")
        }

        try {
            val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
            val version = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
            val hasFp16 = "GL_EXT_color_buffer_half_float" in extensions ||
                (version.contains("OpenGL ES 3") && "GL_EXT_color_buffer_float" in extensions)
            if (!media3FragmentHighp() || !hasFp16 ||
                (!version.contains("OpenGL ES 3.1") && !version.contains("OpenGL ES 3.2"))) {
                log("SKIP neural compute GL: requires GLES3.1, FP16 and highp")
                return
            }
            // Exercise the production storage-only allocator, not a render target.
            // Compile-only checks miss mutable textures, which GLES rejects as writable images.
            val drawBinding = IntArray(1)
            val readBinding = IntArray(1)
            val currentBinding = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, drawBinding, 0)
            GLES20.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, readBinding, 0)
            GlUtil.checkGlError()
            val image = media3CreateHalfFloatStorage(4, 4)
            try {
                GLES31.glBindImageTexture(0, image, 0, false, 0,
                    GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
                GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, currentBinding, 0)
                check(currentBinding[0] == drawBinding[0])
                GLES20.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, currentBinding, 0)
                check(currentBinding[0] == readBinding[0])
                GlUtil.checkGlError()
                log("PASS neural compute FP16 storage-only image binding")
            } finally {
                try {
                    GLES31.glBindImageTexture(0, 0, 0, false, 0,
                        GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
                } finally {
                    GlUtil.deleteTexture(image)
                }
            }
            check(!GLES20.glIsTexture(image))
            auditMedia3NeuralLuma(log)
            for (key in MEDIA3_CUNNY_QUANTIZED_SCALERS) compareSharedDot(key)
            for (key in if (full) MEDIA3_ARTCNN_SCALERS else setOf("artcnn16", "artcnn32")) {
                compareCompactArtCnn(key)
            }
            execute("ArtCNN C4F16", Media3NeuralComputeEffect("artcnn16", 32, 32), 16, 32)
            execute("CuNNy Veryfast SOFT", Media3NeuralComputeEffect("cunny_veryfast_soft", 32, 32), 16, 32)
            if (full) {
                for (key in MEDIA3_NEURAL_COMPUTE_SCALERS - setOf("artcnn16", "cunny_veryfast_soft")) {
                    execute(key, Media3NeuralComputeEffect(key, 32, 32), 16, 32)
                }
                // Three actual graphs that reduce the number of intermediate targets.
                for (key in listOf("artcnn16", "artcnn32", "cunny_faster_soft_q")) {
                    executeLifecycle(key)
                }
            }
        } finally {
            programs.forEach { runCatching { it.release() } }
            fbos.forEach { runCatching { GlUtil.deleteFbo(it) } }
            textures.forEach { runCatching { GlUtil.deleteTexture(it) } }
        }
    }
}

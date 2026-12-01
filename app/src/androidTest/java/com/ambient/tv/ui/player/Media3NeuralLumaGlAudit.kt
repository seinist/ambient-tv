@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
import androidx.media3.common.util.GlUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Compare the actual sampled RGBA values, not just the stored red component. */
internal fun auditMedia3NeuralLuma(log: (String) -> Unit) {
    val owner = Media3ShaderResources()
    val draw = IntArray(1)
    val read = IntArray(1)
    val viewport = IntArray(4)
    GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, draw, 0)
    GLES20.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, read, 0)
    GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewport, 0)
    GlUtil.checkGlError()
    fun restore() {
        GLES20.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, draw[0])
        GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, read[0])
        GLES20.glViewport(viewport[0], viewport[1], viewport[2], viewport[3])
        GlUtil.checkGlError()
    }
    try {
        val width = 17
        val height = 13
        val input = owner.acquire({ GlUtil.createTexture(width, height, false) }, GlUtil::deleteTexture)
        val data = ByteBuffer.allocateDirect(width * height * 4)
        for (y in 0 until height) for (x in 0 until width) {
            data.put(((x * 17 + y * 31) and 255).toByte())
            data.put(((x * 43 + y * 11) and 255).toByte())
            data.put(((x * 7 + y * 53) and 255).toByte())
            data.put(255.toByte())
        }
        data.position(0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, data)
        GlUtil.checkGlError()
        val rgba = owner.acquire({ media3SsimIntermediate(width, height) }, Media3Intermediate::release)
        val candidate = owner.acquire({ media3NeuralLumaIntermediate(width, height) }, Media3Intermediate::release)
        val format = IntArray(1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, candidate.texture)
        GLES31.glGetTexLevelParameteriv(GLES20.GL_TEXTURE_2D, 0, GLES31.GL_TEXTURE_INTERNAL_FORMAT, format, 0)
        GlUtil.checkGlError()
        check(format[0] == GLES30.GL_R16F || format[0] == GLES30.GL_RGBA16F)
        // Same arithmetic as the production prepareLuma pass.
        val prepare = owner.acquire({ media3GlProgram("""#version 100
precision highp float;
varying vec2 vTexSamplingCoord;
uniform sampler2D uRgb;
void main() {
    vec3 linear = texture2D(uRgb, vTexSamplingCoord).rgb;
    vec3 encoded = pow(clamp(linear, 0.0, 1.0), vec3(1.0 / 2.2));
    float y = dot(encoded, vec3(0.2126, 0.7152, 0.0722));
    gl_FragColor = vec4(y, 0.0, 0.0, 1.0);
}""") }, { it.delete() })
        val sample = owner.acquire({ media3GlProgram("""#version 100
precision highp float;
varying vec2 vTexSamplingCoord;
uniform highp sampler2D uRgb;
void main() { gl_FragColor = texture2D(uRgb, vTexSamplingCoord); }
""") }, { it.delete() })
        fun focus(target: Media3Intermediate, w: Int, h: Int) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target.fbo)
            GLES20.glViewport(0, 0, w, h)
            GlUtil.checkGlError()
        }
        for (target in listOf(rgba, candidate)) {
            focus(target, width, height)
            prepare.use()
            prepare.setSamplerTexIdUniform("uRgb", input, 0)
            media3DrawQuad(prepare)
        }
        // Only the float-color extension guarantees the float readback used here.
        val floatReadback = " GL_EXT_color_buffer_float " in
            " ${GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()} "
        for ((w, h) in listOf(width to height, (width * 2 + 1) to (height * 2 + 1), 8 to 6)) {
            val output = if (floatReadback) {
                owner.acquire({ media3SsimIntermediate(w, h) }, Media3Intermediate::release)
            } else {
                // A fixed-point output guarantees portable RGBA/UNSIGNED_BYTE readback.
                val texture = owner.acquire({ GlUtil.createTexture(w, h, false) }, GlUtil::deleteTexture)
                val fbo = owner.acquire({ GlUtil.createFboForTexture(texture) }, GlUtil::deleteFbo)
                Media3Intermediate(texture, fbo)
            }
            val byteCount = w * h * 4 * (if (floatReadback) 4 else 1)
            val pixels = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
            fun sampled(target: Media3Intermediate): ByteArray {
                focus(output, w, h)
                GLES20.glClearColor(1f, 0f, 1f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                sample.use()
                sample.setSamplerTexIdUniform("uRgb", target.texture, 0)
                media3DrawQuad(sample)
                pixels.clear()
                GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA,
                    if (floatReadback) GLES20.GL_FLOAT else GLES20.GL_UNSIGNED_BYTE, pixels)
                GlUtil.checkGlError()
                if (floatReadback) {
                    check(pixels.getFloat(4) == 0f && pixels.getFloat(8) == 0f &&
                        pixels.getFloat(12) == 1f) { "Unexpected sampled luma channels" }
                } else {
                    check(pixels.get(1) == 0.toByte() && pixels.get(2) == 0.toByte() &&
                        pixels.get(3) == 255.toByte()) { "Unexpected sampled luma channels" }
                }
                return ByteArray(byteCount).also { pixels.position(0); pixels.get(it) }
            }
            check(sampled(rgba).contentEquals(sampled(candidate))) { "Neural luma parity failed: ${w}x${h}" }
        }
        log("PASS neural luma sampled RGBA parity: " +
            if (format[0] == GLES30.GL_R16F) "R16F" else "RGBA16F fallback")
    } catch (failure: Throwable) {
        media3ShaderRollback(failure) { restore() }
        media3ShaderRollback(failure) { owner.release() }
        throw failure
    }
    media3ReleaseShaderResources({ restore() }, { owner.release() })
}

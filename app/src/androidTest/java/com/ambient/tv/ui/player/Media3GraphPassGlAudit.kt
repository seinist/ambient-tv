@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.GLES20
import androidx.media3.common.util.GlUtil
import java.nio.ByteBuffer

/** Compare actual driver pixels with Media3's legacy binder on the current EGL context. */
internal fun auditMedia3GraphPass(log: (String) -> Unit) {
    val fragment = """#version 100
precision highp float;
varying vec2 vTexSamplingCoord;
uniform sampler2D uA;
uniform sampler2D uB;
uniform vec2 uInputSize;
uniform float uEncodedRgb;
void main() {
    vec3 a = texture2D(uA, vTexSamplingCoord).rgb;
    vec3 b = texture2D(uB, vTexSamplingCoord).rgb;
    gl_FragColor = vec4(mix(a, b, uEncodedRgb) * (uInputSize.x / uInputSize.y), 1.0);
}
"""
    val owner = Media3ShaderResources()
    try {
        fun gray(value: Int): Int {
            val texture = owner.acquire({ GlUtil.createTexture(2, 2, false) }, GlUtil::deleteTexture)
            val bytes = ByteBuffer.allocateDirect(16)
            repeat(4) {
                repeat(3) { bytes.put(value.toByte()) }
                bytes.put(255.toByte())
            }
            bytes.position(0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, 2, 2,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
            GlUtil.checkGlError()
            return texture
        }
        val a = gray(48)
        val b = gray(144)
        val c = gray(208)
        val output = owner.acquire({ GlUtil.createTexture(8, 8, false) }, GlUtil::deleteTexture)
        val fbo = owner.acquire({ GlUtil.createFboForTexture(output) }, GlUtil::deleteFbo)
        // Bind both read and draw in the isolated fixture, independent of prior ES3 audits.
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, 8, 8)
        GlUtil.checkGlError()
        val legacy = owner.acquire({ media3GlProgram(fragment) }, { it.delete() })
        val graph = Media3GraphPass.create(owner,
            GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds()), fragment,
            listOf("uA", "uB"), booleanArrayOf(true, false),
            sizeName = "uInputSize", encodedName = "uEncodedRgb")
        val delta = Media3GraphPass.create(owner,
            GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds()), fragment,
            listOf("uA", "uB"), booleanArrayOf(true, false),
            extraUniforms = listOf("uInputSize" to 2, "uEncodedRgb" to 1))
        delta.configure(0, 0)
        val pixels = ByteBuffer.allocateDirect(8 * 8 * 4)
        fun read(): ByteArray {
            pixels.clear()
            GLES20.glReadPixels(0, 0, 8, 8, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            GlUtil.checkGlError()
            return ByteArray(pixels.capacity()).also { pixels.position(0); pixels.get(it) }
        }
        val sentinel = byteArrayOf(255.toByte(), 0, 255.toByte(), 255.toByte())
        fun clear() {
            GLES20.glClearColor(1f, 0f, 1f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GlUtil.checkGlError()
        }
        for (geometry in 0..3) {
            val width = 4 + geometry
            val height = 8
            repeat(6) { frame ->
                // Repeated and alternating scalar/vector values exercise each delta independently.
                val blend = (geometry + (frame / 2) % 2) / 5f
                graph.configure(width, height, blend)
                val input = if (frame % 2 == 0) a else c
                val fixed = if (frame % 3 == 0) b else a
                graph.setTexture(1, fixed)
                clear()
                legacy.use()
                legacy.setFloatsUniformIfPresent("uInputSize", floatArrayOf(width.toFloat(), height.toFloat()))
                legacy.setFloatsUniformIfPresent("uEncodedRgb", floatArrayOf(blend))
                legacy.setSamplerTexIdUniform("uA", input, 0)
                legacy.setSamplerTexIdUniform("uB", fixed, 1)
                media3DrawQuad(legacy)
                val expected = read()
                check(!expected.copyOfRange(0, 4).contentEquals(sentinel)) { "Legacy graph did not draw" }
                clear()
                for (unit in 0..1) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                }
                graph.draw(input)
                check(expected.contentEquals(read())) {
                    "Graph binder pixel mismatch at geometry " + geometry + " frame " + frame
                }
                clear()
                for (unit in 0..1) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                }
                delta.setTexture(1, fixed)
                delta.draw(input, floatArrayOf(width.toFloat(), height.toFloat(), blend))
                check(expected.contentEquals(read())) {
                    "Graph delta mismatch at geometry " + geometry + " frame " + frame
                }
            }
        }
    } catch (failure: Throwable) {
        media3ShaderRollback(failure) { owner.release() }
        throw failure
    }
    owner.release()
    log("PASS graph binder 48 legacy-vs-retained/delta full-frame comparisons")
}

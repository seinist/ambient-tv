@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import java.nio.FloatBuffer

/** Single-input fullscreen effects own their program uniforms, but not shared texture/vertex state. */
internal class Media3SinglePassProgram private constructor(
    private val program: GlProgram,
    private val vertices: FloatBuffer,
    private val position: Int,
    private val sampler: Int,
    private val inputSize: Int,
    private val gamma: Int,
    private val seed: Int,
) {
    private val uniformLocations = mutableMapOf<String, Int>()
    private var configured = false
    private var uniformsDirty = true
    private var width = 0
    private var height = 0
    private var outGamma = 1f

    /** Geometry changes invalidate program uniforms; configure itself changes no GL state. */
    fun configure(inputWidth: Int, inputHeight: Int, outGamma: Float) {
        if (configured && width == inputWidth && height == inputHeight && this.outGamma == outGamma) return
        width = inputWidth
        height = inputHeight
        this.outGamma = outGamma
        uniformsDirty = true
        configured = true
    }

    /** Only used by the static setup callback while this program is current. Missing uniforms are intentional. */
    fun setFloat(name: String, value: Float) {
        val location = uniformLocations.getOrPut(name) { program.getUniformLocation(name) }
        if (location >= 0) GLES20.glUniform1f(location, value)
    }

    fun draw(inputTexId: Int, frameSeed: Float, uniforms: () -> Unit) {
        check(configured) { "Single-pass shader is not configured" }
        check(inputTexId != 0) { "Single-pass shader requires a texture" }
        program.use()
        if (uniformsDirty) {
            GLES20.glUniform1i(sampler, 0)
            if (inputSize >= 0) GLES20.glUniform2f(inputSize, width.toFloat(), height.toFloat())
            if (gamma >= 0) GLES20.glUniform1f(gamma, outGamma)
            uniforms()
            GlUtil.checkGlError()
            uniformsDirty = false
        }
        // Vertex arrays and input textures can be changed by any other Media3 effect.
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glVertexAttribPointer(position, GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            GLES20.GL_FLOAT, false, 0, vertices)
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GlUtil.checkGlError()
        // Same LINEAR / CLAMP_TO_EDGE sampling as Media3's default sampler. Do not
        // cache texture IDs or their mutable sampling state across frames.
        GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, inputTexId, GLES20.GL_LINEAR)
        if (seed >= 0) GLES20.glUniform1f(seed, frameSeed)
        GlUtil.checkGlError()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
    }

    fun release() {
        configured = false
        program.delete()
    }

    companion object {
        fun create(vertex: String, fragment: String): Media3SinglePassProgram {
            val vertices = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())
            val current = IntArray(1)
            try {
                val gl = GlProgram(vertex, media3FragmentSamplerPrecision(fragment))
                try {
                    // GlProgram 1.11.1 links and makes itself current. Use the public GL
                    // query for the attribute, without changing vertex-array state at setup.
                    GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, current, 0)
                    val position = GLES20.glGetAttribLocation(current[0], "aFramePosition")
                    val sampler = gl.getUniformLocation("uTexSampler")
                    val inputSize = gl.getUniformLocation("uInputSize")
                    val gamma = gl.getUniformLocation("uOutGamma")
                    val seed = gl.getUniformLocation("uSeed")
                    GlUtil.checkGlError()
                    check(current[0] != 0 && position >= 0 && sampler >= 0) { "Invalid fullscreen shader" }
                    return Media3SinglePassProgram(gl, vertices, position, sampler, inputSize, gamma, seed)
                } catch (failure: Throwable) {
                    try { gl.delete() } catch (cleanup: Throwable) {
                        if (cleanup !== failure) failure.addSuppressed(cleanup)
                    }
                    throw failure
                }
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }
    }
}

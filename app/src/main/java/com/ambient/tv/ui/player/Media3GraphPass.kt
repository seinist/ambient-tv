@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import java.nio.FloatBuffer

/** A linked, graph-owned fullscreen pass. Only program-local uniforms persist across draws. */
internal class Media3GraphPass private constructor(
    private val program: GlProgram,
    private val vertices: FloatBuffer,
    private val position: Int,
    private val samplers: IntArray,
    private val inputUnits: BooleanArray,
    private val sizeLocation: Int,
    private val encodedLocation: Int,
) {
    private val textures = IntArray(samplers.size)
    private var configured = false
    private var dirty = true
    private var width = 0
    private var height = 0
    private var encodedRgb = 0f

    fun configure(width: Int, height: Int, encodedRgb: Float = 0f) {
        if (configured && this.width == width && this.height == height && this.encodedRgb == encodedRgb) return
        this.width = width
        this.height = height
        this.encodedRgb = encodedRgb
        configured = true
        dirty = true
    }

    fun setTexture(unit: Int, texture: Int) {
        check(!inputUnits[unit] && texture != 0)
        textures[unit] = texture
    }

    fun draw(input: Int) {
        check(configured)
        // Validate every required texture before changing GL state.
        for (i in samplers.indices) check((if (inputUnits[i]) input else textures[i]) != 0)
        program.use()
        if (dirty) {
            for (i in samplers.indices) GLES20.glUniform1i(samplers[i], i)
            if (sizeLocation >= 0) GLES20.glUniform2f(sizeLocation, width.toFloat(), height.toFloat())
            if (encodedLocation >= 0) GLES20.glUniform1f(encodedLocation, encodedRgb)
            GlUtil.checkGlError()
            dirty = false
        }
        // Other effects can modify context state. Rebind the vertex array and every sampler
        // on every pass; use the same LINEAR / CLAMP_TO_EDGE contract as GlProgram.
        vertices.position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glVertexAttribPointer(position, GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            GLES20.GL_FLOAT, false, 0, vertices)
        GLES20.glEnableVertexAttribArray(position)
        for (i in samplers.indices) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
            GlUtil.checkGlError()
            GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, if (inputUnits[i]) input else textures[i], GLES20.GL_LINEAR)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
    }

    companion object {
        /** The existing graph resource owner deletes all programs on failed construction/release. */
        fun create(owner: Media3ShaderResources, vertices: FloatBuffer, fragment: String,
                   names: List<String>, inputUnits: BooleanArray, vertex: String = RAVU_VERTEX,
                   sizeName: String? = null, encodedName: String? = null): Media3GraphPass = owner.build {
            require(names.size == inputUnits.size && names.distinct().size == names.size)
            try {
                val gl = acquire({ GlProgram(vertex, media3FragmentSamplerPrecision(fragment)) }, GlProgram::delete)
                gl.use()
                val current = IntArray(1)
                GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, current, 0)
                val position = GLES20.glGetAttribLocation(current[0], "aFramePosition")
                val samplers = IntArray(names.size) { gl.getUniformLocation(names[it]) }
                val size = sizeName?.let(gl::getUniformLocation) ?: -1
                val encoded = encodedName?.let(gl::getUniformLocation) ?: -1
                GlUtil.checkGlError()
                check(current[0] != 0 && position >= 0 && samplers.all { it >= 0 }) { "Invalid graph shader" }
                Media3GraphPass(gl, vertices, position, samplers, inputUnits.copyOf(), size, encoded)
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }
    }
}

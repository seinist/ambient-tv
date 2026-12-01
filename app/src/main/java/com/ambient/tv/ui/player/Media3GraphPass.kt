@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import java.nio.FloatBuffer

/** A linked, graph-owned fullscreen pass. Only program-local uniforms persist across draws. */
internal class Media3GraphPass private constructor(
    private val program: Int,
    private val vertices: FloatBuffer,
    private val position: Int,
    private val samplers: IntArray,
    private val inputUnits: BooleanArray,
    private val sizeLocation: Int,
    private val encodedLocation: Int,
    private val extraLocations: IntArray,
    private val extraWidths: IntArray,
) {
    private val textures = IntArray(samplers.size)
    private var configured = false
    private var dirty = true
    private var width = 0
    private var height = 0
    private var encodedRgb = 0f
    private val lastExtra = FloatArray(extraWidths.sum())
    private var extraValid = false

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

    fun draw(input: Int, extra: FloatArray? = null) {
        check(configured)
        require((extra?.size ?: 0) == lastExtra.size)
        // Validate every required texture before changing GL state.
        for (i in samplers.indices) check((if (inputUnits[i]) input else textures[i]) != 0)
        GLES20.glUseProgram(program)
        GlUtil.checkGlError()
        if (dirty) {
            for (i in samplers.indices) GLES20.glUniform1i(samplers[i], i)
            if (sizeLocation >= 0) GLES20.glUniform2f(sizeLocation, width.toFloat(), height.toFloat())
            if (encodedLocation >= 0) GLES20.glUniform1f(encodedLocation, encodedRgb)
            GlUtil.checkGlError()
            dirty = false
        }
        if (extra != null && extra.isNotEmpty()) uploadExtra(extra)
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

    /** Shared resize programs may alternate uniform sets each pass. Commit only checked uploads. */
    private fun uploadExtra(values: FloatArray) {
        var offset = 0
        var uploaded = false
        try {
            for (i in extraLocations.indices) {
                val count = extraWidths[i]
                val changed = !extraValid || values[offset].toRawBits() != lastExtra[offset].toRawBits() ||
                    (count == 2 && values[offset + 1].toRawBits() != lastExtra[offset + 1].toRawBits())
                val location = extraLocations[i]
                if (changed && location >= 0) {
                    if (count == 1) GLES20.glUniform1f(location, values[offset])
                    else GLES20.glUniform2f(location, values[offset], values[offset + 1])
                    uploaded = true
                }
                offset += count
            }
            if (uploaded) GlUtil.checkGlError()
            values.copyInto(lastExtra)
            extraValid = true
        } catch (failure: Throwable) {
            // A partial upload can have changed the linked program. Retry all fields.
            extraValid = false
            throw failure
        }
    }

    companion object {
        /** The existing graph resource owner deletes all programs on failed construction/release. */
        fun create(owner: Media3ShaderResources, vertices: FloatBuffer, fragment: String,
                   names: List<String>, inputUnits: BooleanArray, vertex: String = RAVU_VERTEX,
                   sizeName: String? = null, encodedName: String? = null,
                   extraUniforms: List<Pair<String, Int>> = emptyList()): Media3GraphPass = owner.build {
            require(names.size == inputUnits.size && names.distinct().size == names.size)
            require(extraUniforms.all { it.second == 1 || it.second == 2 })
            val uniformNames = names + listOfNotNull(sizeName, encodedName) + extraUniforms.map { it.first }
            require(uniformNames.distinct().size == uniformNames.size)
            try {
                // The shared compiler owns even partially constructed program/shader names.
                val gl = acquire({ media3CompileOwnedFullscreenProgram(vertex, media3FragmentSamplerPrecision(fragment)) },
                    ::media3DeleteOwnedFullscreenProgram)
                GLES20.glUseProgram(gl)
                GlUtil.checkGlError()
                val position = GLES20.glGetAttribLocation(gl, "aFramePosition")
                val samplers = IntArray(names.size) { GLES20.glGetUniformLocation(gl, names[it]) }
                val size = sizeName?.let { GLES20.glGetUniformLocation(gl, it) } ?: -1
                val encoded = encodedName?.let { GLES20.glGetUniformLocation(gl, it) } ?: -1
                val extraLocations = IntArray(extraUniforms.size) { GLES20.glGetUniformLocation(gl, extraUniforms[it].first) }
                val extraWidths = IntArray(extraUniforms.size) { extraUniforms[it].second }
                GlUtil.checkGlError()
                check(gl != 0 && position >= 0 && samplers.all { it >= 0 }) { "Invalid graph shader" }
                Media3GraphPass(gl, vertices, position, samplers, inputUnits.copyOf(), size, encoded, extraLocations, extraWidths)
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }
    }
}

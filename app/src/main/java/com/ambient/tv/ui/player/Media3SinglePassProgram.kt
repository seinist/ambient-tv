@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import java.nio.FloatBuffer

/** All private LUTs, or none, plus an optional dynamically bound auxiliary input. */
internal class Media3FullscreenPassSpec(
    val lutNames: List<String> = emptyList(),
    val auxiliaryName: String? = null,
)

/** Fullscreen effects own their program uniforms and private LUTs, but not shared texture/vertex state. */
internal class Media3SinglePassProgram private constructor(
    private val program: Int,
    private val vertices: FloatBuffer,
    private val position: Int,
    private val sampler: Int,
    private val inputSize: Int,
    private val gamma: Int,
    private val seed: Int,
    private val lutTextures: IntArray,
    private val lutLocations: IntArray,
    private val ownsProgram: Boolean,
    private val auxiliary: Int,
) {
    private val uniformLocations = mutableMapOf<String, Int>()
    private var configured = false
    private var uniformsDirty = true
    private var lutSamplingInitialized = false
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
        val location = uniformLocations.getOrPut(name) { GLES20.glGetUniformLocation(program, name) }
        if (location >= 0) GLES20.glUniform1f(location, value)
    }

    fun setVec2(name: String, x: Float, y: Float) {
        val location = uniformLocations.getOrPut(name) { GLES20.glGetUniformLocation(program, name) }
        if (location >= 0) GLES20.glUniform2f(location, x, y)
    }

    fun draw(inputTexId: Int, frameSeed: Float, uniforms: () -> Unit) =
        drawInternal(inputTexId, 0, frameSeed, uniforms)

    fun drawWithAuxiliary(inputTexId: Int, auxiliaryTexId: Int, frameSeed: Float, uniforms: () -> Unit) =
        drawInternal(inputTexId, auxiliaryTexId, frameSeed, uniforms)

    /** Reuse one linked program for multiple axes, retaining static uniforms and LUT sampling. */
    fun drawWithPassUniforms(inputTexId: Int, uniforms: () -> Unit, passUniforms: () -> Unit) =
        drawInternal(inputTexId, 0, 0f, uniforms, passUniforms)

    private fun drawInternal(inputTexId: Int, auxiliaryTexId: Int, frameSeed: Float, uniforms: () -> Unit,
                             passUniforms: (() -> Unit)? = null) {
        check(configured) { "Single-pass shader is not configured" }
        check(inputTexId != 0) { "Single-pass shader requires a texture" }
        check((auxiliary >= 0) == (auxiliaryTexId != 0)) { "Invalid auxiliary texture" }
        GLES20.glUseProgram(program)
        GlUtil.checkGlError()
        if (uniformsDirty) {
            GLES20.glUniform1i(sampler, 0)
            if (inputSize >= 0) GLES20.glUniform2f(inputSize, width.toFloat(), height.toFloat())
            if (gamma >= 0) GLES20.glUniform1f(gamma, outGamma)
            if (auxiliary >= 0) GLES20.glUniform1i(auxiliary, lutTextures.size + 1)
            uniforms()
            GlUtil.checkGlError()
            uniformsDirty = false
        }
        passUniforms?.invoke()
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
        // The LUT textures belong exclusively to this effect; only their unit bindings
        // are shared context state. Match GlProgram's actual legacy LINEAR/CLAMP_TO_EDGE
        // sampling, even for LUTs whose initial upload requested NEAREST.
        for (i in lutTextures.indices) {
            val unit = i + 1
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
            if (!lutSamplingInitialized) {
                GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, lutTextures[i], GLES20.GL_LINEAR)
                GLES20.glUniform1i(lutLocations[i], unit)
            } else {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTextures[i])
            }
        }
        if (lutTextures.isNotEmpty()) {
            GlUtil.checkGlError()
            lutSamplingInitialized = true
        }
        if (auxiliary >= 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + lutTextures.size + 1)
            GlUtil.checkGlError()
            // Intermediate textures can be recreated on resize, or alias the input
            // in the single-pass fallback. Never cache their bindings or parameters.
            GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, auxiliaryTexId, GLES20.GL_LINEAR)
        }
        if (seed >= 0) GLES20.glUniform1f(seed, frameSeed)
        GlUtil.checkGlError()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
    }

    fun release() {
        configured = false
        if (ownsProgram) media3DeleteOwnedFullscreenProgram(program)
    }

    companion object {
        // GlProgram remains the owner of borrowed LUT programs. Read its linked
        // name via the existing public GL query; never delete it from this binder.
        private fun borrowedProgramName(gl: GlProgram): Int {
            gl.use()
            val current = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, current, 0)
            GlUtil.checkGlError()
            return current[0]
        }

        private fun fromLinked(
            program: Int,
            vertices: FloatBuffer,
            lutTextures: IntArray,
            lutNames: List<String>,
            ownsProgram: Boolean,
            auxiliaryName: String? = null,
        ): Media3SinglePassProgram {
            require(lutTextures.size == lutNames.size && lutNames.distinct().size == lutNames.size)
            require(lutTextures.all { it != 0 })
            require(auxiliaryName == null || (auxiliaryName != "uTexSampler" && auxiliaryName !in lutNames))
            // Direct location queries need neither a current program nor the
            // upstream reflection maps/buffers for every active uniform.
            check(program != 0) { "Missing fullscreen program" }
            val position = GLES20.glGetAttribLocation(program, "aFramePosition")
            val sampler = GLES20.glGetUniformLocation(program, "uTexSampler")
            val inputSize = GLES20.glGetUniformLocation(program, "uInputSize")
            val gamma = GLES20.glGetUniformLocation(program, "uOutGamma")
            val seed = GLES20.glGetUniformLocation(program, "uSeed")
            val locations = IntArray(lutNames.size) { GLES20.glGetUniformLocation(program, lutNames[it]) }
            val auxiliary = auxiliaryName?.let { GLES20.glGetUniformLocation(program, it) } ?: -1
            GlUtil.checkGlError()
            check(position >= 0 && sampler >= 0 && locations.all { it >= 0 } &&
                (auxiliaryName == null || auxiliary >= 0)) {
                "Invalid fullscreen shader"
            }
            return Media3SinglePassProgram(program, vertices, position, sampler, inputSize, gamma, seed,
                lutTextures, locations, ownsProgram, auxiliary)
        }

        fun create(fragment: String): Media3SinglePassProgram = create(RAVU_VERTEX, fragment)

        fun create(vertex: String, fragment: String): Media3SinglePassProgram {
            val vertices = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())
            try {
                val program = media3CompileOwnedFullscreenProgram(vertex, media3FragmentSamplerPrecision(fragment))
                try {
                    val binder = fromLinked(program, vertices, IntArray(0), emptyList(), true)
                    // Preserve the prior successful setup's current-program contract.
                    GLES20.glUseProgram(program)
                    GlUtil.checkGlError()
                    return binder
                } catch (failure: Throwable) {
                    media3ShaderRollback(failure) { media3DeleteOwnedFullscreenProgram(program) }
                    throw failure
                }
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }

        /** Borrow the linked program and private textures; the resource owner deletes them. */
        fun forLuts(resources: Media3LutGlResources, samplerNames: List<String>): Media3SinglePassProgram {
            try {
                val vertices = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())
                return fromLinked(borrowedProgramName(resources.programs.single()), vertices, resources.textures.copyOf(), samplerNames, false)
            } catch (failure: Throwable) {
                // The caller is still constructing the effect. Do not leak its acquired resources.
                media3ShaderRollback(failure) { resources.release() }
                if (failure is GlUtil.GlException) throw VideoFrameProcessingException(failure)
                throw failure
            }
        }

        /** One vertex buffer for the borrowed fullscreen passes; their owner releases all GL objects. */
        fun forPasses(resources: Media3LutGlResources, specs: List<Media3FullscreenPassSpec>): List<Media3SinglePassProgram> {
            try {
                require(resources.programs.size == specs.size)
                val vertices = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())
                return specs.mapIndexed { index, spec ->
                    val textures = if (spec.lutNames.isEmpty()) IntArray(0) else resources.textures.copyOf()
                    fromLinked(borrowedProgramName(resources.programs[index]), vertices, textures, spec.lutNames, false, spec.auxiliaryName)
                }
            } catch (failure: Throwable) {
                media3ShaderRollback(failure) { resources.release() }
                if (failure is GlUtil.GlException) throw VideoFrameProcessingException(failure)
                throw failure
            }
        }
    }
}

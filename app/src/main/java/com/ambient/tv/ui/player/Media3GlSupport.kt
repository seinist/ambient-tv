package com.ambient.tv.ui.player

import android.opengl.GLES20
import android.opengl.GLES30
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil

/*
 * GL capability checks and intermediate textures for the multi-pass Media3 shaders (RAVU, NIS,
 * MPV kernels). They run on the effect chain's GL thread, inside its current context.
 */

/** Whether fragment shaders get highp floats; mediump (fp16) cannot address 4K texels exactly. */
internal fun media3FragmentHighp(): Boolean {
    val range = IntArray(2)
    val precision = IntArray(1)
    GLES20.glGetShaderPrecisionFormat(GLES20.GL_FRAGMENT_SHADER, GLES20.GL_HIGH_FLOAT, range, 0, precision, 0)
    return precision[0] > 0
}

/**
 * The LUT shaders index texels and decode 16-bit weights; without highp they would sample the
 * wrong texels. Throwing hands the failure to [Media3ImageProcessing]'s fallback (effects off).
 */
internal fun media3RequireFragmentHighp(what: String) {
    if (!media3FragmentHighp()) throw VideoFrameProcessingException("$what needs highp fragment floats")
}

internal fun media3MaxTextureSize(): Int =
    IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, it, 0) }[0]

/**
 * Chains of two or more passes keep 16 bit between passes like MPV: Media3 hands SDR passes
 * RGBA8 output textures, so deband, gamma, scaler and sharpen each quantise their result and
 * the sum bands visibly. Single passes write straight to the 8-bit output anyway. Low-end and
 * Sparsam playback keep RGBA8: half-float doubles the bandwidth of every pass.
 */
internal fun media3HalfFloatPasses(passCount: Int, lowEndDevice: Boolean, reducedPlayback: Boolean): Boolean =
    passCount >= 2 && !lowEndDevice && !reducedPlayback

/**
 * Precision of a pass's output texture. [useHdr] is Media3's own request (HDR chains); SDR
 * multi-pass chains upgrade where the context can render to RGBA16F through Media3's pool
 * (ES3 context, which DefaultVideoFrameProcessor creates first and only falls back from).
 */
internal fun media3IntermediatePrecision(useHdr: Boolean): Boolean =
    Media3EffectPrecision.resolve(useHdr, ::media3HalfFloatRenderable)

/** Immutable capability snapshot for one allocation batch on the current GL thread. */
internal data class Media3GlCapabilities(
    val es3: Boolean,
    val halfFloatPool: Boolean,
    val halfFloatTarget: Boolean,
)

internal fun media3GlCapabilities(version: String, extensions: String): Media3GlCapabilities {
    val es3 = version.contains("OpenGL ES 3")
    // Extension strings are space-delimited. Do not accept partial extension names.
    val tokens = " $extensions "
    val half = " GL_EXT_color_buffer_half_float " in tokens
    val float = " GL_EXT_color_buffer_float " in tokens
    val renderable = half || (es3 && float)
    val filterable = es3 || (" GL_OES_texture_half_float " in tokens &&
        " GL_OES_texture_half_float_linear " in tokens)
    return Media3GlCapabilities(es3, es3 && renderable, renderable && filterable)
}

internal fun media3CurrentGlCapabilities(): Media3GlCapabilities = media3GlCapabilities(
    GLES20.glGetString(GLES20.GL_VERSION).orEmpty(),
    GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty(),
)

/** Read the current context, not a process-wide result from a possibly destroyed context. */
internal fun media3HalfFloatRenderable(): Boolean = media3CurrentGlCapabilities().halfFloatPool

/** Format of a successfully allocated and attached intermediate, not a capability prediction. */
internal enum class Media3IntermediateFormat { R16F, RGBA16F, RGBA_COMPATIBLE, RG16F }

/** A render target between passes: texture and its framebuffer. */
internal class Media3Intermediate(
    val texture: Int, val fbo: Int, val format: Media3IntermediateFormat? = null,
) {
    private var released = false

    fun release() {
        if (released) return
        released = true
        media3ReleaseShaderResources({ GlUtil.deleteFbo(fbo) }, { GlUtil.deleteTexture(texture) })
    }
}

/**
 * Half-float target where the context can render to and filter it (MPV keeps its intermediate
 * passes at 16 bit too), else RGBA8. [highPrecision] (HDR chains) retains Media3's texture layout.
 * Share [capabilities] only within a synchronous allocation batch in the same context.
 */
internal fun media3Intermediate(
    width: Int, height: Int, highPrecision: Boolean,
    capabilities: Media3GlCapabilities = media3CurrentGlCapabilities(),
): Media3Intermediate {
    if (!highPrecision) halfFloatTexture(width, height, capabilities)?.let { return it }
    return try {
        val texture = media3CreateCompatibleTexture(width, height, highPrecision)
        media3AttachIntermediate(texture, capabilities.es3,
            if (highPrecision) Media3IntermediateFormat.RGBA16F else Media3IntermediateFormat.RGBA_COMPATIBLE)
            ?: throw VideoFrameProcessingException("Intermediate framebuffer incomplete")
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
}

/** SSim correction stores variances and contrast ratios which cannot be represented in RGBA8. */
internal fun media3SsimIntermediate(
    width: Int, height: Int,
    capabilities: Media3GlCapabilities = media3CurrentGlCapabilities(),
): Media3Intermediate =
    halfFloatTexture(width, height, capabilities)
        ?: throw VideoFrameProcessingException("SSim needs a renderable half-float texture")

/** SSimSuper variance writes only two observed FP16 components. Never fall back to RGBA8. */
internal fun media3SsimVarianceIntermediate(
    width: Int, height: Int, capabilities: Media3GlCapabilities,
): Media3Intermediate {
    if (capabilities.es3 && capabilities.halfFloatTarget &&
        " GL_EXT_color_buffer_float " in " ${GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()} ") {
        val texture = media3AllocateHalfFloatTexture(width, height, es3 = true,
            strict = false, internalFormat = GLES30.GL_RG16F)
        if (texture != null) {
            media3AttachIntermediate(texture, es3 = true, format = Media3IntermediateFormat.RG16F)?.let { return it }
        }
    }
    return media3SsimIntermediate(width, height, capabilities)
}

/**
 * The neural prepare pass writes (Y, 0, 0, 1). Sampling R16F supplies exactly the
 * same RGBA components, including the default alpha, with one quarter of the
 * nominal texel storage. Require the current context's renderable red-float
 * capability and a complete FBO; keep the existing RGBA16F fallback.
 * Callers whose existing prediction target also allows RGBA8 may opt into
 * that original fallback; compute preparation remains strictly FP16.
 */
internal fun media3NeuralLumaIntermediate(
    width: Int, height: Int, allowCompatibleFallback: Boolean = false,
): Media3Intermediate {
    val version = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
    val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
    val capabilities = media3GlCapabilities(version, extensions)
    if (capabilities.es3 && " GL_EXT_color_buffer_float " in " $extensions ") {
        val texture = media3AllocateHalfFloatTexture(width, height, es3 = true,
            strict = false, internalFormat = GLES30.GL_R16F)
        if (texture != null) {
            media3AttachIntermediate(texture, es3 = true, format = Media3IntermediateFormat.R16F)?.let { return it }
        }
    }
    return if (allowCompatibleFallback) media3Intermediate(width, height, false, capabilities)
    else media3SsimIntermediate(width, height, capabilities)
}

/** Takes ownership of the texture on entry, including on an incomplete FBO or exception. */
private fun media3AttachIntermediate(
    texture: Int, es3: Boolean, format: Media3IntermediateFormat,
): Media3Intermediate? {
    var fbo = 0
    try {
        fbo = media3CreateFramebuffer(texture, es3) ?: 0
        if (fbo != 0) return Media3Intermediate(texture, fbo, format)
    } catch (failure: Throwable) {
        if (fbo != 0) media3ShaderRollback(failure) { GlUtil.deleteFbo(fbo) }
        media3ShaderRollback(failure) { GlUtil.deleteTexture(texture) }
        throw failure
    }
    GlUtil.deleteTexture(texture)
    return null
}

private fun halfFloatTexture(
    width: Int, height: Int, capabilities: Media3GlCapabilities,
): Media3Intermediate? {
    if (!capabilities.halfFloatTarget) return null
    val texture = media3AllocateHalfFloatTexture(width, height, capabilities.es3, strict = false)
        ?: return null
    return media3AttachIntermediate(texture, capabilities.es3, Media3IntermediateFormat.RGBA16F)
}

/** Compute images require immutable FP16 storage and must never silently fall back to RGBA8. */
internal fun media3CreateHalfFloatStorage(width: Int, height: Int): Int =
    checkNotNull(media3AllocateHalfFloatTexture(width, height, es3 = true, strict = true))

/** Same texture layout and sampling for framebuffer targets and storage-only images. */
private fun media3AllocateHalfFloatTexture(
    width: Int, height: Int, es3: Boolean, strict: Boolean,
    internalFormat: Int = GLES30.GL_RGBA16F,
): Int? =
    media3AllocateTextureName(if (strict) "Neural storage texture allocation failed" else null) { texture ->
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        if (es3) {
            GLES30.glTexStorage2D(GLES20.GL_TEXTURE_2D, 1, internalFormat, width, height)
        } else {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GL_HALF_FLOAT_OES, null)
        }
    }

/** Retain Media3 1.11.1's mutable fallback formats and sampler setup, but own the name immediately. */
private fun media3CreateCompatibleTexture(width: Int, height: Int, highPrecision: Boolean): Int {
    val maxSize = media3MaxTextureSize()
    GlUtil.checkGlError()
    check(maxSize > 0) { "Create a OpenGL context first or run the GL methods on an OpenGL thread." }
    if (width < 0 || height < 0) throw GlUtil.GlException("width or height is less than 0")
    if (width > maxSize || height > maxSize)
        throw GlUtil.GlException("width or height is greater than GL_MAX_TEXTURE_SIZE $maxSize")
    return checkNotNull(media3AllocateTextureName("Intermediate texture allocation returned zero") { texture ->
        GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, texture, GLES20.GL_LINEAR)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0,
            if (highPrecision) GLES30.GL_RGBA16F else GLES20.GL_RGBA,
            width, height, 0, GLES20.GL_RGBA,
            if (highPrecision) GLES30.GL_HALF_FLOAT else GLES20.GL_UNSIGNED_BYTE, null)
    })
}

/** Null failureMessage allows the existing optional FP16 fallback; all other paths are strict. */
private inline fun media3AllocateTextureName(failureMessage: String?, allocate: (Int) -> Unit): Int? {
    val strict = failureMessage != null
    val name = IntArray(1)
    try {
        GLES20.glGenTextures(1, name, 0)
        val texture = name[0]
        if (media3TextureAllocationSucceeded(strict) && texture != 0) {
            allocate(texture)
            if (media3TextureAllocationSucceeded(strict)) return texture
        }
        if (failureMessage != null) throw VideoFrameProcessingException(failureMessage)
    } catch (failure: Throwable) {
        if (name[0] != 0) media3ShaderRollback(failure) { GlUtil.deleteTexture(name[0]) }
        throw failure
    }
    if (name[0] != 0) GlUtil.deleteTexture(name[0])
    return null
}

private fun media3TextureAllocationSucceeded(strict: Boolean): Boolean {
    // Keep diagnostic GL exceptions for mandatory allocations, while the
    // optional framebuffer path may try its existing compatible alternative.
    if (strict) {
        GlUtil.checkGlError()
        return true
    }
    return GLES20.glGetError() == GLES20.GL_NO_ERROR
}

/** Allocate only a draw FBO on ES3; leave an independently bound read FBO untouched. */
private fun media3CreateFramebuffer(texture: Int, es3: Boolean): Int? {
    val target = if (es3) GLES30.GL_DRAW_FRAMEBUFFER else GLES20.GL_FRAMEBUFFER
    val previous = IntArray(1)
    GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, previous, 0)
    GlUtil.checkGlError()
    val name = IntArray(1)
    try {
        GLES20.glGenFramebuffers(1, name, 0)
        val fbo = name[0]
        val generated = GLES20.glGetError() == GLES20.GL_NO_ERROR
        if (fbo != 0 && generated) {
            val complete = try {
                GLES20.glBindFramebuffer(target, fbo)
                GLES20.glFramebufferTexture2D(target, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0)
                val attached = GLES20.glCheckFramebufferStatus(target) == GLES20.GL_FRAMEBUFFER_COMPLETE
                val noError = GLES20.glGetError() == GLES20.GL_NO_ERROR
                attached && noError
            } catch (failure: Throwable) {
                media3ShaderRollback(failure) {
                    GLES20.glBindFramebuffer(target, previous[0])
                    GlUtil.checkGlError()
                }
                throw failure
            }
            // Do not publish a target until the previous binding is restored.
            GLES20.glBindFramebuffer(target, previous[0])
            GlUtil.checkGlError()
            if (complete) return fbo
        }
    } catch (failure: Throwable) {
        if (name[0] != 0) media3ShaderRollback(failure) { GlUtil.deleteFbo(name[0]) }
        throw failure
    }
    if (name[0] != 0) GlUtil.deleteFbo(name[0])
    return null
}

private const val GL_HALF_FLOAT_OES = 0x8D61

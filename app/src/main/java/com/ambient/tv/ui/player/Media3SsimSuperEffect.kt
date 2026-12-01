@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.Size
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.BaseGlShaderProgram

/**
 * SSimSuperRes adapted from the LGPL-3.0-or-later quality_ssim_super_*.glsl shader.
 *
 * A single Media3 effect wraps the selected upscaler: the original input survives until
 * the SSim correction finishes. This avoids a race-prone global PREKERNEL frame cache and
 * retains the chosen scaler (including its internal multiple passes).
 */
internal class Media3SsimSuperEffect(private val upscale: GlEffect) : GlEffect {
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        upscale.isNoOp(inputWidth, inputHeight)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        media3RequireFragmentHighp("SSimSuperRes")
        if (useHdr) throw VideoFrameProcessingException("SSimSuperRes is SDR only")
        return Media3ShaderResources().build {
            val program = acquire({ upscale.toGlShaderProgram(context, false) }, { it.release() })
            // GlShaderProgram by itself exposes only queueInputFrame, not configure/drawFrame.
            // All SSim-compatible scalers implement the synchronous Base subclass.
            if (program !is BaseGlShaderProgram)
                throw VideoFrameProcessingException("SSimSuperRes needs a synchronous scaler shader")
            Media3SsimSuperShaderProgram(program, this, ssimShader(SSIM_RESIZE_SHADER),
                ssimShader(SSIM_SUPER_VARIANCE), ssimShader(SSIM_SUPER_CORRECT))
        }
    }
}

private class Media3SsimSuperShaderProgram(
    private val upscale: BaseGlShaderProgram,
    resources: Media3ShaderResources,
    private val resize: GlProgram,
    private val variance: GlProgram,
    private val correct: GlProgram,
) : Media3SsimProgram(resources) {
    private var inputWidth = 1
    private var inputHeight = 1
    private var outWidth = 1
    private var outHeight = 1
    private lateinit var enlarged: Media3Intermediate
    private lateinit var lowHorizontal: Media3Intermediate
    private lateinit var low: Media3Intermediate
    private lateinit var localVariance: Media3Intermediate

    private var configured = false
    private var commands = emptyArray<SsimResizeCommand>()
    private val framebufferState = IntArray(1)
    private val viewportState = IntArray(4)

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        checkOpen()
        // Drop incompatible scratch before configuring the wrapped scaler so
        // a resize does not retain both generations' peak GPU allocation.
        if (configured && (this.inputWidth != inputWidth || this.inputHeight != inputHeight)) {
            configured = false
            commands = emptyArray()
            clearTargets()
        }
        // Always respect the wrapped scaler's configuration and actual output size.
        try {
            val result = upscale.configure(inputWidth, inputHeight)
            if (result.width <= inputWidth || result.height <= inputHeight)
                throw VideoFrameProcessingException("SSimSuperRes requires enlargement on both axes")
            if (configured && this.inputWidth == inputWidth && this.inputHeight == inputHeight &&
                outWidth == result.width && outHeight == result.height) return result
            configured = false
            commands = emptyArray()
            clearTargets()
            this.inputWidth = inputWidth
            this.inputHeight = inputHeight
            outWidth = result.width
            outHeight = result.height
            val capabilities = media3CurrentGlCapabilities()
            enlarged = newTarget(outWidth, outHeight, capabilities)
            lowHorizontal = newTarget(outWidth, inputHeight, capabilities)
            low = newTarget(inputWidth, inputHeight, capabilities)
            localVariance = newTarget(inputWidth, inputHeight, capabilities)
            commands = arrayOf(
                SsimResizeCommand(enlarged, lowHorizontal, outWidth, outHeight,
                    outWidth, inputHeight, false, 0.334f, 0.333f, 0f, 1f),
                SsimResizeCommand(lowHorizontal, low, outWidth, inputHeight,
                    inputWidth, inputHeight, true, 0.334f, 0.333f, 0f, 2f),
            )
            variance.setSamplerTexIdUniform("uLow", low.texture, 1)
            variance.setFloatsUniformIfPresent("uTextureSize", dimensions(inputWidth, inputHeight))
            correct.setSamplerTexIdUniform("uEnlarged", enlarged.texture, 0)
            correct.setSamplerTexIdUniform("uLow", low.texture, 2)
            correct.setSamplerTexIdUniform("uVariance", localVariance.texture, 3)
            correct.setFloatsUniformIfPresent("uSourceSize", dimensions(inputWidth, inputHeight))
            configured = true
            return result
        } catch (t: Throwable) {
            configured = false
            commands = emptyArray()
            media3ShaderRollback(t) { clearTargets() }
            throw t
        }
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        check(configured)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, framebufferState, 0)
        val finalFbo = framebufferState[0]
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewportState, 0)
        val finalWidth = viewportState[2]
        val finalHeight = viewportState[3]
        try {
            // The selected Media3 scaler renders the baseline.
            focus(enlarged, outWidth, outHeight)
            upscale.drawFrame(inputTexId, presentationTimeUs)
            // LOWRES moments, vertical then horizontal.
            for (command in commands) command.draw(resize, inputTexId)
            focus(localVariance, inputWidth, inputHeight)
            variance.use()
            variance.setSamplerTexIdUniform("uOriginal", inputTexId, 0)
            media3DrawQuad(variance)
            GlUtil.focusFramebufferUsingCurrentContext(finalFbo, finalWidth, finalHeight)
            correct.use()
            correct.setSamplerTexIdUniform("uOriginal", inputTexId, 1)
            media3DrawQuad(correct)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        } finally {
            GlUtil.focusFramebufferUsingCurrentContext(finalFbo, finalWidth, finalHeight)
        }
    }

    override fun release() {
        configured = false
        commands = emptyArray()
        super.release()
    }
}

/** Source/LOWRES variance cross-kernel, as in the reference SSSR var pass. */
private const val SSIM_SUPER_VARIANCE = """
uniform sampler2D uOriginal;
uniform sampler2D uLow;
uniform vec2 uTextureSize;
void main() {
    vec3 meanOriginal = vec3(0.0);
    vec3 meanLow = vec3(0.0);
    // Center and four cross-neighbours: center weight 1, each neighbour weight 0.25.
    for (int y=-1; y<=1; y++) for (int x=-1; x<=1; x++) {
        float w = (x == 0 && y == 0) ? 1.0 : ((x == 0 || y == 0) ? 0.25 : 0.0);
        vec2 uv = vTexSamplingCoord + vec2(float(x), float(y)) / uTextureSize;
        meanOriginal += ssimSample(uOriginal, uv) * w;
        meanLow += ssimSample(uLow, uv) * w;
    }
    meanOriginal *= 0.5;
    meanLow *= 0.5;
    float originalVariance = 0.0;
    float lowVariance = 0.0;
    for (int y=-1; y<=1; y++) for (int x=-1; x<=1; x++) {
        float w = (x == 0 && y == 0) ? 1.0 : ((x == 0 || y == 0) ? 0.25 : 0.0);
        vec2 uv = vTexSamplingCoord + vec2(float(x), float(y)) / uTextureSize;
        vec3 a = ssimSample(uOriginal, uv) - meanOriginal;
        vec3 b = ssimSample(uLow, uv) - meanLow;
        originalVariance += w * ssimLuma(a * a);
        lowVariance += w * ssimLuma(b * b);
    }
    gl_FragColor = vec4(max(originalVariance * 0.5, 1e-6),
        max(lowVariance * 0.5, 1e-6), 0.0, 1.0);
}
"""

/** SSSR final reconstruction using the original frame and downscaled error estimate. */
private const val SSIM_SUPER_CORRECT = """
uniform sampler2D uEnlarged;
uniform sampler2D uOriginal;
uniform sampler2D uLow;
uniform sampler2D uVariance;
uniform vec2 uSourceSize;
void main() {
    vec3 c0 = ssimSample(uEnlarged, vTexSamplingCoord);
    vec2 coord = vTexSamplingCoord * uSourceSize - 0.5;
    vec2 nearest = floor(coord + 0.5);
    vec2 offset = coord - nearest;
    float localMoment = 0.0;
    float localWeight = 0.0;
    for (int y=-1; y<=1; y++) for (int x=-1; x<=1; x++) {
        vec2 delta = vec2(float(x), float(y));
        vec2 w = clamp(vec2(1.5) - abs(delta), 0.0, 1.0);
        vec2 uv = (nearest + delta + 0.5) / uSourceSize;
        localMoment += w.x * w.y * texture2D(uLow, ssimClampUv(uv)).a;
        localWeight += w.x * w.y;
    }
    localMoment /= max(localWeight, 1e-6);

    vec3 correction = vec3(0.0);
    float weightSum = 0.0;
    for (int y=-1; y<=1; y++) for (int x=-1; x<=1; x++) {
        vec2 delta = vec2(float(x), float(y));
        vec2 uv = (nearest + delta + 0.5) / uSourceSize;
        vec3 original = ssimSample(uOriginal, uv);
        vec4 low = texture2D(uLow, ssimClampUv(uv));
        vec2 variances = texture2D(uVariance, ssimClampUv(uv)).rg;
        float ratio = -1.5 * sqrt(variances.r / max(variances.g + localMoment, 1e-6));
        vec2 hann = cos(3.141592653589793 * (delta - offset) / 3.0);
        float error = ssimLuma((c0 - low.rgb) * (c0 - low.rgb));
        float w = (hann.x * hann.y) / max(error + low.a, 1e-6);
        correction += w * (original + low.rgb * ratio + (-1.0 - ratio) * c0);
        weightSum += w;
    }
    vec3 result = c0 + correction / max(weightSum, 1e-6);
    gl_FragColor = vec4(clamp(result, 0.0, 1.0), 1.0);
}
"""

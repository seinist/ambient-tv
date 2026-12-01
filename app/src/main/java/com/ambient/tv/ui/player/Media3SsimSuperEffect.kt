@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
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
internal class Media3SsimSuperEffect(
    private val upscale: GlEffect,
    private val forceReferenceResize: Boolean = false,
    private val forceReferenceVariance: Boolean = false,
) : GlEffect {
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
            val vertices = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())
            Media3SsimSuperShaderProgram(program, this, ssimResizeGraphShader(vertices, if (forceReferenceResize) SsimResizeMode.REFERENCE else SsimResizeMode.SUPER),
                ssimGraphShader(vertices, SSIM_SUPER_VARIANCE, listOf("uOriginal", "uLow"),
                    booleanArrayOf(true, false), "uTextureSize"),
                ssimGraphShader(vertices, SSIM_SUPER_CORRECT, listOf("uEnlarged", "uOriginal", "uLow", "uVariance"),
                    booleanArrayOf(false, true, false, false), "uSourceSize"), forceReferenceVariance)
        }
    }
}

private class Media3SsimSuperShaderProgram(
    private val upscale: BaseGlShaderProgram,
    resources: Media3ShaderResources,
    private val resize: SsimResizeGraph,
    private val variance: Media3GraphPass,
    private val correct: Media3GraphPass,
    private val forceReferenceVariance: Boolean,
) : Media3SsimProgram(resources, resize.mode) {
    private var inputWidth = 1
    private var inputHeight = 1
    private var outWidth = 1
    private var outHeight = 1
    private lateinit var enlarged: Media3Intermediate
    private lateinit var lowHorizontal: Media3Intermediate
    private lateinit var low: Media3Intermediate
    private lateinit var localVariance: Media3Intermediate
    internal override val varianceFormat: Media3IntermediateFormat
        get() {
            check(configured)
            return checkNotNull(localVariance.format)
        }

    private var configured = false
    private var commands = emptyArray<SsimResizeCommand>()
    private val frameTargets = Media3FrameTargets()
    private var es3 = false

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
            es3 = capabilities.es3
            enlarged = newTarget(outWidth, outHeight, capabilities)
            lowHorizontal = newTarget(outWidth, inputHeight, capabilities)
            low = newTarget(inputWidth, inputHeight, capabilities)
            localVariance = newTarget(inputWidth, inputHeight, capabilities,
                varianceOnly = !forceReferenceVariance)
            commands = arrayOf(
                SsimResizeCommand(enlarged, lowHorizontal, outWidth, outHeight,
                    outWidth, inputHeight, false, 0.334f, 0.333f, 0f, 1f),
                SsimResizeCommand(lowHorizontal, low, outWidth, inputHeight,
                    inputWidth, inputHeight, true, 0.334f, 0.333f, 0f, 2f),
            )
            variance.setTexture(1, low.texture)
            variance.configure(inputWidth, inputHeight)
            correct.setTexture(0, enlarged.texture)
            correct.setTexture(2, low.texture)
            correct.setTexture(3, localVariance.texture)
            correct.configure(inputWidth, inputHeight)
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
        try {
            frameTargets.render(es3) {
                // Nested scaler can change the framebuffer/viewport independently.
                focus(enlarged.fbo, outWidth, outHeight)
                externalDraw { upscale.drawFrame(inputTexId, presentationTimeUs) }
                // LOWRES moments, vertical then horizontal.
                for (command in commands) command.draw(this, resize.program, inputTexId)
                focus(localVariance.fbo, inputWidth, inputHeight)
                variance.draw(inputTexId)
                output()
                correct.draw(inputTexId)
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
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

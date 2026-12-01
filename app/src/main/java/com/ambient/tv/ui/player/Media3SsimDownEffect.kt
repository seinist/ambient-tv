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

/**
 * SSimDownscaler, adapted from the LGPL-3.0-or-later quality_ssim_down_*.glsl shader.
 * Four conceptual stages: Catmull-Rom second moment, Mitchell baseline, local contrast
 * ratio and ratio-weighted reconstruction. Unlike MPV hooks it receives one input frame;
 * both moment and baseline are recreated before any reference texture can be overwritten.
 */
internal class Media3SsimDownEffect(
    private val targetWidth: Int,
    private val targetHeight: Int,
) : GlEffect {
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        media3DownscaleSize(inputWidth, inputHeight, targetWidth, targetHeight) ==
            (inputWidth to inputHeight)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        media3RequireFragmentHighp("SSimDownscaler")
        if (useHdr) throw VideoFrameProcessingException("SSimDownscaler is SDR only")
        return Media3ShaderResources().build {
            Media3SsimDownShaderProgram(targetWidth, targetHeight, this,
                ssimShader(SSIM_RESIZE_SHADER), ssimShader(SSIM_DOWN_LOCAL),
                ssimShader(SSIM_DOWN_CORRECT))
        }
    }
}

private class Media3SsimDownShaderProgram(
    private val targetWidth: Int,
    private val targetHeight: Int,
    resources: Media3ShaderResources,
    private val resize: GlProgram,
    private val local: GlProgram,
    private val correct: GlProgram,
) : Media3SsimProgram(resources) {
    private var inputWidth = 1
    private var inputHeight = 1
    private var outWidth = 1
    private var outHeight = 1
    private lateinit var horizontal: Media3Intermediate
    private lateinit var baseline: Media3Intermediate
    private lateinit var moment: Media3Intermediate
    private lateinit var localStats: Media3Intermediate

    private var configured = false
    private var commands = emptyArray<SsimResizeCommand>()
    private val framebufferState = IntArray(1)
    private val viewportState = IntArray(4)

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        checkOpen()
        if (configured && this.inputWidth == inputWidth && this.inputHeight == inputHeight)
            return Size(outWidth, outHeight)
        configured = false
        commands = emptyArray()
        clearTargets()
        this.inputWidth = inputWidth
        this.inputHeight = inputHeight
        val (width, height) = media3DownscaleSize(inputWidth, inputHeight, targetWidth, targetHeight)
        outWidth = width
        outHeight = height
        try {
            val capabilities = media3CurrentGlCapabilities()
            horizontal = newTarget(outWidth, inputHeight, capabilities)
            baseline = newTarget(outWidth, outHeight, capabilities)
            moment = newTarget(outWidth, outHeight, capabilities)
            localStats = newTarget(outWidth, outHeight, capabilities)
            commands = arrayOf(
                SsimResizeCommand(null, horizontal, inputWidth, inputHeight,
                    outWidth, inputHeight, true, 0f, 0.5f, 1f, 0f),
                SsimResizeCommand(horizontal, moment, outWidth, inputHeight,
                    outWidth, outHeight, false, 0f, 0.5f, 0f, 0f),
                SsimResizeCommand(null, horizontal, inputWidth, inputHeight,
                    outWidth, inputHeight, true, 1f / 3f, 1f / 3f, 0f, 0f),
                SsimResizeCommand(horizontal, baseline, outWidth, inputHeight,
                    outWidth, outHeight, false, 1f / 3f, 1f / 3f, 0f, 0f),
            )
            local.setSamplerTexIdUniform("uBase", baseline.texture, 0)
            local.setSamplerTexIdUniform("uMoment", moment.texture, 1)
            local.setFloatsUniformIfPresent("uTextureSize", dimensions(outWidth, outHeight))
            correct.setSamplerTexIdUniform("uBase", baseline.texture, 0)
            correct.setSamplerTexIdUniform("uLocal", localStats.texture, 1)
            correct.setFloatsUniformIfPresent("uTextureSize", dimensions(outWidth, outHeight))
            configured = true
        } catch (t: Throwable) {
            commands = emptyArray()
            media3ShaderRollback(t) { clearTargets() }
            throw t
        }
        return Size(outWidth, outHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        check(configured)
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, framebufferState, 0)
        val finalFbo = framebufferState[0]
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewportState, 0)
        val finalWidth = viewportState[2]
        val finalHeight = viewportState[3]
        try {
            // Catmull-Rom moment then Mitchell baseline; preserve pass order.
            for (command in commands) command.draw(resize, inputTexId)
            focus(localStats, outWidth, outHeight)
            local.use()
            media3DrawQuad(local)
            GlUtil.focusFramebufferUsingCurrentContext(finalFbo, finalWidth, finalHeight)
            correct.use()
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

private const val SSIM_DOWN_LOCAL = """
uniform sampler2D uBase;
uniform sampler2D uMoment;
uniform vec2 uTextureSize;
void main() {
    vec3 mean = vec3(0.0);
    vec3 squared = vec3(0.0);
    vec3 moment = vec3(0.0);
    float norm = 0.0;
    for (int y=-1; y<=1; y++) for (int x=-1; x<=1; x++) {
        float w = (x == 0 ? 1.0 : 0.5) * (y == 0 ? 1.0 : 0.5);
        vec2 uv = vTexSamplingCoord + vec2(float(x), float(y)) / uTextureSize;
        vec3 c = ssimSample(uBase, uv);
        mean += c * w;
        squared += c * c * w;
        moment += ssimSample(uMoment, uv) * w;
        norm += w;
    }
    mean /= norm;
    squared /= norm;
    moment /= norm;
    float sLow = ssimLuma(max(squared - mean * mean, vec3(0.0)));
    float sHigh = ssimLuma(max(moment - mean * mean, vec3(0.0)));
    float ratio = sLow > sHigh ? clamp(sHigh / max(sLow, 1e-6), 0.0, 1.0)
        : sqrt((sHigh + 10.0 / 65025.0) / (sLow + 10.0 / 65025.0));
    gl_FragColor = vec4(mean, clamp(ratio, 0.0, 8.0));
}
"""

private const val SSIM_DOWN_CORRECT = """
uniform sampler2D uBase;
uniform sampler2D uLocal;
uniform vec2 uTextureSize;
void main() {
    vec3 mean = vec3(0.0);
    vec3 ratioMean = vec3(0.0);
    float ratio = 0.0;
    float norm = 0.0;
    for (int y=-1; y<=1; y++) for (int x=-1; x<=1; x++) {
        float w = (x == 0 ? 1.0 : 0.5) * (y == 0 ? 1.0 : 0.5);
        vec2 uv = vTexSamplingCoord + vec2(float(x), float(y)) / uTextureSize;
        vec4 mr = texture2D(uLocal, ssimClampUv(uv));
        mean += mr.rgb * w;
        ratioMean += mr.rgb * mr.a * w;
        ratio += mr.a * w;
        norm += w;
    }
    vec3 original = ssimSample(uBase, vTexSamplingCoord);
    vec3 result = mean / norm + (ratio / norm) * original - ratioMean / norm;
    gl_FragColor = vec4(clamp(result, 0.0, 1.0), 1.0);
}
"""

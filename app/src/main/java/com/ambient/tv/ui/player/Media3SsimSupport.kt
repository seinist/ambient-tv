@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import java.nio.FloatBuffer

/**
 * Shared GL plumbing for SSimDownscaler / SSimSuperRes.
 *
 * Adapted from LGPL-3.0-or-later MPV GLSL shader sources bundled with Ambient TV
 * (quality_ssim_down_* and quality_ssim_super_*). MPV's hooks can see PREKERNEL and
 * POSTKERNEL at once; the Media3 equivalents calculate all stages synchronously,
 * keeping the original texture alive for the entire draw call.
 *
 * Media3 supplies linear BT.709 RGB for SDR GlEffects. No extra gamma transform is applied.
 */
internal abstract class Media3SsimProgram(
    private val programs: Media3ShaderResources,
    internal val resizeMode: SsimResizeMode,
) : BaseGlShaderProgram(
    /* useHighPrecisionColorComponents= */ false, /* texturePoolCapacity= */ 1,
) {
    private var targets = Media3ShaderResources()
    private var released = false

    protected fun checkOpen() = check(!released) { "SSim program released" }

    /** Configure-time evidence for the device audit; no per-frame query. */
    internal open val varianceFormat: Media3IntermediateFormat? get() = null

    protected fun newTarget(
        width: Int, height: Int, capabilities: Media3GlCapabilities, varianceOnly: Boolean = false,
    ): Media3Intermediate {
        checkOpen()
        return targets.acquire(
            {
                if (varianceOnly) media3SsimVarianceIntermediate(width, height, capabilities)
                else media3SsimIntermediate(width, height, capabilities)
            },
            Media3Intermediate::release,
        )
    }

    protected fun clearTargets() {
        val old = targets
        // Detach the old generation even if destruction reports an error.
        targets = Media3ShaderResources()
        old.release()
    }

    override fun release() {
        if (released) return
        released = true
        try {
            media3ReleaseShaderResources({ super.release() }, { targets.release() }, { programs.release() })
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}

/** All SSim programs borrow one vertex buffer and retain their program-local uniforms. */
internal fun Media3ShaderResources.ssimGraphShader(
    vertices: FloatBuffer, body: String, names: List<String>, inputUnits: BooleanArray, sizeName: String,
): Media3GraphPass = Media3GraphPass.create(this, vertices, SSIM_FRAGMENT_COMMON + body, names, inputUnits,
    sizeName = sizeName)

internal enum class SsimResizeMode { REFERENCE, DOWN, SUPER }

internal fun media3SsimResizeSource(mode: SsimResizeMode): String = when (mode) {
    SsimResizeMode.REFERENCE -> SSIM_RESIZE_SHADER
    SsimResizeMode.DOWN -> SSIM_RESIZE_SHADER.replace("uniform float uVariance;", "const float uVariance = 0.0;")
    SsimResizeMode.SUPER -> SSIM_RESIZE_SHADER.replace("uniform float uSquare;", "const float uSquare = 0.0;")
}

/** Try the specialized program first; only retry the original on a clean GL construction failure. */
internal fun <T> ssimResizeWithFallback(mode: SsimResizeMode, create: (SsimResizeMode) -> T): T =
    try {
        create(mode)
    } catch (failure: VideoFrameProcessingException) {
        if (mode == SsimResizeMode.REFERENCE || failure.suppressed.isNotEmpty() ||
            failure.cause?.suppressed?.isNotEmpty() == true) throw failure
        try {
            create(SsimResizeMode.REFERENCE)
        } catch (fallback: Throwable) {
            if (fallback !== failure) fallback.addSuppressed(failure)
            throw fallback
        }
    }

internal class SsimResizeGraph(
    val resources: Media3ShaderResources,
    val program: Media3GraphPass,
    val mode: SsimResizeMode,
)

internal fun Media3ShaderResources.ssimResizeGraphShader(
    vertices: FloatBuffer, mode: SsimResizeMode,
): SsimResizeGraph = acquire({
    // A failed specialized compile must not close the parent graph (or its nested scaler).
    ssimResizeWithFallback(mode) { selected ->
        Media3ShaderResources().build {
            val pass = Media3GraphPass.create(this, vertices, SSIM_FRAGMENT_COMMON + media3SsimResizeSource(selected),
                listOf("uSource"), booleanArrayOf(true), extraUniforms = listOf(
                    "uInputSize" to 2, "uOutputSize" to 2, "uDirection" to 2, "uBC" to 2,
                    "uSquare" to 1, "uVariance" to 1,
                )).also { it.configure(0, 0) }
            SsimResizeGraph(this, pass, selected)
        }
    }
}, { it.resources.release() })

/** Configuration-owned resize command; null source means the current external frame. */
internal class SsimResizeCommand(
    private val source: Media3Intermediate?,
    private val output: Media3Intermediate,
    sourceWidth: Int, sourceHeight: Int,
    private val width: Int, private val height: Int,
    horizontal: Boolean, b: Float, c: Float, square: Float, variance: Float,
) {
    private val packed = floatArrayOf(sourceWidth.toFloat(), sourceHeight.toFloat(), width.toFloat(),
        height.toFloat(), if (horizontal) 1f else 0f, if (horizontal) 0f else 1f, b, c, square, variance)

    fun draw(frame: Media3FrameTargets, program: Media3GraphPass, external: Int) {
        frame.focus(output.fbo, width, height)
        program.draw(source?.texture ?: external, packed)
    }

}

internal const val SSIM_FRAGMENT_COMMON = """#version 100
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 vTexSamplingCoord;
vec2 ssimClampUv(vec2 p) { return clamp(p, vec2(0.0), vec2(1.0)); }
vec3 ssimSample(sampler2D tex, vec2 uv) { return texture2D(tex, ssimClampUv(uv)).rgb; }
float ssimLuma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
"""

/**
 * Separable Catmull-Rom (SSimDown squared-color moment), Mitchell (POSTKERNEL baseline),
 * or cubic B/C=0.334/0.333 (SSimSuper LOWRES recovery). Support stretches on reduction,
 * with a 2x maximum as enforced by the planner budget.
 *
 * uSquare=1 squares RGB before filtering (first SSimDown moment pass).
 * uVariance=1 stores first SSimSuper LOWRES variance; 2 adds the earlier contribution.
 */
internal const val SSIM_RESIZE_SHADER = """
uniform sampler2D uSource;
uniform vec2 uInputSize;
uniform vec2 uOutputSize;
uniform vec2 uDirection;
uniform vec2 uBC;
uniform float uSquare;
uniform float uVariance;
float ssimCubic(float distance) {
    float x = abs(distance);
    float B = uBC.x;
    float C = uBC.y;
    if (x < 1.0) return ((12.0 - 9.0*B - 6.0*C)*x*x*x + (-18.0 + 12.0*B + 6.0*C)*x*x + (6.0 - 2.0*B)) / 6.0;
    if (x < 2.0) return ((-B - 6.0*C)*x*x*x + (6.0*B + 30.0*C)*x*x + (-12.0*B - 48.0*C)*x + (8.0*B + 24.0*C)) / 6.0;
    return 0.0;
}
void main() {
    vec2 src = vTexSamplingCoord * uInputSize - 0.5;
    float along = dot(src, uDirection);
    float factor = min(1.0, dot(uOutputSize, uDirection) / dot(uInputSize, uDirection));
    float base = floor(along);
    vec4 sum = vec4(0.0);
    float weightedSquaredLuma = 0.0;
    float sumWeight = 0.0;
    for (int i = -4; i <= 5; i++) {
        float w = ssimCubic(abs(float(i) - fract(along)) * factor);
        if (w != 0.0) {
            vec2 uv = vTexSamplingCoord;
            if (uDirection.x > 0.5) uv.x = (base + float(i) + 0.5) / uInputSize.x;
            else uv.y = (base + float(i) + 0.5) / uInputSize.y;
            vec4 sampleColor = texture2D(uSource, ssimClampUv(uv));
            if (uSquare > 0.5) sampleColor.rgb *= sampleColor.rgb;
            sum += w * sampleColor;
            weightedSquaredLuma += w * ssimLuma(sampleColor.rgb * sampleColor.rgb);
            sumWeight += w;
        }
    }
    vec4 avg = sum / max(sumWeight, 1e-6);
    if (uVariance > 0.5) {
        float difference = abs(weightedSquaredLuma / max(sumWeight, 1e-6) - ssimLuma(avg.rgb * avg.rgb));
        float accumulated = uVariance > 1.5 ? max(avg.a, 0.0) : 0.0;
        avg.a = max(difference, 5e-7) + accumulated;
    } else avg.a = 1.0;
    gl_FragColor = avg;
}
"""

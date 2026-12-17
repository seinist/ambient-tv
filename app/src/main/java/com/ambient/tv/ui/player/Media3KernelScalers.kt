@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * MPV's built-in scalers (video/out/filter_kernels.c) for Media3. Like MPV, each kernel is
 * evaluated exactly on the CPU and sampled into a lookup table the shader interpolates; orthogonal
 * kernels run as two separable passes (horizontal, then vertical), polar (EWA) kernels as one
 * radial pass over every texel inside the radius. Weights are normalized per output pixel.
 * Explicit downscaling stretches the support to prevent aliasing, within a GPU budget.
 *
 * Like MPV's sigmoid-upscaling (center 0.75, slope 6.5), the already linear SDR RGB
 * samples are mapped into sigmoid space and back. Media3 GlEffect input is linear BT.709;
 * applying MPV's source gamma-2.4 linearization again would double-linearize midtones.
 * Between the separable passes the picture stays in sigmoid space in a half-float target.
 */

/**
 * One MPV filter: [base] at x / [blur], times [window] stretched over the whole [support]
 * ([windowRadius] is the window's own radius). As in MPV's mp_init_filter, blur also scales the
 * support: radius = blur * f.radius. Zero beyond [support].
 */
internal class Media3Kernel(
    val radius: Double,
    val polar: Boolean,
    val base: (Double) -> Double,
    val window: ((Double) -> Double)? = null,
    val windowRadius: Double = 1.0,
    val blur: Double = 1.0,
) {
    /** The kernel's extent in source pixels (MPV: filter->radius = blur * f.radius). */
    val support: Double get() = radius * blur

    /** MPV's sample_filter for |x| in source pixels. */
    fun value(x: Double): Double {
        val ax = abs(x)
        if (ax >= support) return 0.0
        val w = window?.let { it(ax / support * windowRadius) } ?: 1.0
        return w * base(ax / blur)
    }

    /** Taps per side the shader loops over. */
    val taps: Int get() = ceil(support).toInt().coerceAtLeast(1)

    /** The fixed catalog kernel has one context-independent packed table. */
    val packedLut: Media3PackedRgLut by lazy { media3PackRgLut(media3KernelLut(this)) }

    // At most three populated variants per kernel; no geometry, driver or GL handle is cached.
    private val upscaleShader by lazy { generateMedia3KernelShader(this, false, 0, referencePolar = true) }
    private val upscaleAntiRingShader by lazy { generateMedia3KernelShader(this, false, 1) }
    private val prunedPolarShader by lazy { generateMedia3KernelShader(this, false, 0) }
    private val downscaleShader by lazy { generateMedia3KernelShader(this, true, 0) }

    fun shaderSource(downscaling: Boolean, antiring: Int, referencePolar: Boolean = false): String = when {
        downscaling -> downscaleShader
        !referencePolar && media3UsePrunedPolarSupport(this, downscaling) -> prunedPolarShader
        antiring > 0 && (!polar || (!referencePolar && media3ReusePolarCenter(this, downscaling, antiring))) -> upscaleAntiRingShader
        else -> upscaleShader
    }
}

internal const val JINC_R3 = 3.2383154841662362
internal const val JINC_R4 = 4.2410628637960699
/** First zero of jinc: the radius of the jinc window. */
internal const val JINC_WINDOW_RADIUS = 1.2196698912665045

internal fun media3Sinc(x: Double): Double = if (abs(x) < 1e-8) 1.0 else sin(PI * x) / (PI * x)

internal fun media3Jinc(x: Double): Double = if (abs(x) < 1e-8) 1.0 else 2.0 * besselJ1(PI * x) / (PI * x)

/** Bessel J1 (Numerical Recipes' bessj1, ~1e-8), as MPV's jinc uses libm's j1. */
internal fun besselJ1(x: Double): Double {
    val ax = abs(x)
    return if (ax < 8.0) {
        val y = x * x
        val a = x * (72362614232.0 + y * (-7895059235.0 + y * (242396853.1 + y * (-2972611.439 + y * (15704.48260 + y * -30.16036606)))))
        val b = 144725228442.0 + y * (2300535178.0 + y * (18583304.74 + y * (99447.43394 + y * (376.9991397 + y))))
        a / b
    } else {
        val z = 8.0 / ax
        val y = z * z
        val xx = ax - 2.356194491
        val a = 1.0 + y * (0.183105e-2 + y * (-0.3516396496e-4 + y * (0.2457520174e-5 + y * -0.240337019e-6)))
        val b = 0.04687499995 + y * (-0.2002690873e-3 + y * (0.8449199096e-5 + y * (-0.88228987e-6 + y * 0.105787412e-6)))
        val r = sqrt(0.636619772 / ax) * (cos(xx) * a - z * sin(xx) * b)
        if (x < 0.0) -r else r
    }
}

/** Mitchell-Netravali cubic with MPV's B and C. */
internal fun media3CubicBc(b: Double, c: Double): (Double) -> Double = { x ->
    val ax = abs(x)
    when {
        ax < 1.0 -> ((12 - 9 * b - 6 * c) * ax * ax * ax + (-18 + 12 * b + 6 * c) * ax * ax + (6 - 2 * b)) / 6
        ax < 2.0 -> ((-b - 6 * c) * ax * ax * ax + (6 * b + 30 * c) * ax * ax + (-12 * b - 48 * c) * ax + (8 * b + 24 * c)) / 6
        else -> 0.0
    }
}

private fun spline16(x: Double): Double = if (x < 1.0) ((x - 9.0 / 5.0) * x - 1.0 / 5.0) * x + 1.0
    else { val t = x - 1.0; ((-1.0 / 3.0 * t + 4.0 / 5.0) * t - 7.0 / 15.0) * t }

private fun spline36(x: Double): Double = when {
    x < 1.0 -> ((13.0 / 11.0 * x - 453.0 / 209.0) * x - 3.0 / 209.0) * x + 1.0
    x < 2.0 -> { val t = x - 1.0; ((-6.0 / 11.0 * t + 270.0 / 209.0) * t - 156.0 / 209.0) * t }
    else -> { val t = x - 2.0; ((1.0 / 11.0 * t - 45.0 / 209.0) * t + 26.0 / 209.0) * t }
}

private fun spline64(x: Double): Double = when {
    x < 1.0 -> ((49.0 / 41.0 * x - 6387.0 / 2911.0) * x - 3.0 / 2911.0) * x + 1.0
    x < 2.0 -> { val t = x - 1.0; ((-24.0 / 41.0 * t + 4032.0 / 2911.0) * t - 2328.0 / 2911.0) * t }
    x < 3.0 -> { val t = x - 2.0; ((6.0 / 41.0 * t - 1008.0 / 2911.0) * t + 582.0 / 2911.0) * t }
    else -> { val t = x - 3.0; ((-1.0 / 41.0 * t + 168.0 / 2911.0) * t - 97.0 / 2911.0) * t }
}

private val SQRT2 = sqrt(2.0)
private val ROBIDOUX = media3CubicBc(12 / (19 + 9 * SQRT2), 113 / (58 + 216 * SQRT2))
private val ROBIDOUX_SHARP = media3CubicBc(6 / (13 + 7 * SQRT2), 7 / (2 + 12 * SQRT2))

/** MPV's built-in kernels Media3 does not already have (bilinear, bicubic, Catmull-Rom, Lanczos). */
internal val MEDIA3_KERNELS: Map<String, Media3Kernel> = linkedMapOf(
    "mitchell" to Media3Kernel(2.0, false, media3CubicBc(1.0 / 3.0, 1.0 / 3.0)),
    "hermite" to Media3Kernel(1.0, false, media3CubicBc(0.0, 0.0)),
    "robidoux" to Media3Kernel(2.0, false, ROBIDOUX),
    "robidouxsharp" to Media3Kernel(2.0, false, ROBIDOUX_SHARP),
    "spline16" to Media3Kernel(2.0, false, ::spline16),
    "spline36" to Media3Kernel(3.0, false, ::spline36),
    "spline64" to Media3Kernel(4.0, false, ::spline64),
    "sinc" to Media3Kernel(2.0, false, ::media3Sinc),
    // MPV: sinc windowed by jinc.
    "ginseng" to Media3Kernel(3.0, false, ::media3Sinc, ::media3Jinc, JINC_WINDOW_RADIUS),
    "gaussian" to Media3Kernel(2.0, false, { x -> exp(-2.0 * x * x) }),
    "ewa_lanczos" to Media3Kernel(JINC_R3, true, ::media3Jinc, ::media3Jinc, JINC_WINDOW_RADIUS),
    "ewa_lanczossharp" to Media3Kernel(JINC_R3, true, ::media3Jinc, ::media3Jinc, JINC_WINDOW_RADIUS, blur = 0.9812505837223707),
    "ewa_lanczos4sharpest" to Media3Kernel(JINC_R4, true, ::media3Jinc, ::media3Jinc, JINC_WINDOW_RADIUS, blur = 0.8845120932605005),
    "ewa_lanczossoft" to Media3Kernel(JINC_R3, true, ::media3Jinc, ::media3Jinc, JINC_WINDOW_RADIUS, blur = 1.0164667662867047),
    "ewa_robidoux" to Media3Kernel(2.0, true, ROBIDOUX),
    "ewa_robidouxsharp" to Media3Kernel(2.0, true, ROBIDOUX_SHARP),
    "nearest" to Media3Kernel(0.5, false, { 1.0 }),
    // SSimSuperRes must render its chosen upscale synchronously while retaining the
    // source frame. Media3's LanczosResample uses an asynchronous GlShaderProgram;
    // this private Lanczos-3 kernel is its synchronous windowed-sinc equivalent.
    "ssim_lanczos3" to Media3Kernel(3.0, false, ::media3Sinc, ::media3Sinc),
)

/**
 * MPV's remaining separable kernels as downscalers. As upscalers Media3 runs these keys through
 * its own effects (cubic shader, display bilinear), so they are looked up only for downscaling.
 */
internal val MEDIA3_DOWNSCALE_ONLY_KERNELS: Map<String, Media3Kernel> = linkedMapOf(
    // MPV's bilinear is the triangle filter.
    "bilinear" to Media3Kernel(1.0, false, { x -> (1.0 - abs(x)).coerceAtLeast(0.0) }),
    "bicubic" to Media3Kernel(2.0, false, media3CubicBc(1.0, 0.0)),
    "catmull_rom" to Media3Kernel(2.0, false, media3CubicBc(0.0, 0.5)),
)

/** Media3 keys handled here: the kernels plus MPV's "oversample". */
internal val MEDIA3_KERNEL_SCALERS: Set<String> = MEDIA3_KERNELS.keys + "oversample"

internal const val MEDIA3_KERNEL_LUT_SIZE = 1024

/** The kernel over |x| in 0..support, LUT_SIZE samples (texel i at x = i / (size - 1) * support). */
internal fun media3KernelLut(kernel: Media3Kernel, size: Int = MEDIA3_KERNEL_LUT_SIZE): FloatArray =
    FloatArray(size) { i ->
        // The last sample sits on the support edge, where MPV's window is already zero; keep the limit.
        val x = minOf(i.toDouble() / (size - 1) * kernel.support, kernel.support * (1 - 1e-9))
        kernel.value(x).toFloat()
    }

/** MPV's scaler [key], fitted to the output size. */
internal class Media3KernelEffect(
    private val key: String,
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val antiring: Int = 0,
    private val sigmoid: Boolean = true,
    private val downscaling: Boolean = false,
) : GlEffect {
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        (if (downscaling) media3DownscaleSize(inputWidth, inputHeight, outputWidth, outputHeight)
         else media3FitSize(inputWidth, inputHeight, outputWidth, outputHeight)) == (inputWidth to inputHeight)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        media3RequireFragmentHighp("MPV scaler $key")
        if (key == "oversample" && !downscaling) return Media3OversampleShaderProgram(useHdr, outputWidth, outputHeight)
        val kernel = MEDIA3_KERNELS[key] ?: MEDIA3_DOWNSCALE_ONLY_KERNELS[key]?.takeIf { downscaling }
            ?: throw VideoFrameProcessingException("Unknown scaler $key")
        // Polar downscaling grows quadratically in taps; offer only separable kernels.
        if (downscaling && kernel.polar) throw VideoFrameProcessingException("Polar downscaling requires a dedicated shader")
        return Media3KernelShaderProgram(useHdr, kernel, outputWidth, outputHeight, antiring, sigmoid, downscaling)
    }
}

private class Media3KernelShaderProgram(
    useHighPrecision: Boolean,
    private val kernel: Media3Kernel,
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val antiring: Int,
    private val sigmoid: Boolean,
    private val downscaling: Boolean,
) : BaseGlShaderProgram(media3IntermediatePrecision(useHighPrecision), /* texturePoolCapacity= */ 1) {
    private val useHighPrecision = media3IntermediatePrecision(useHighPrecision)
    private val packedLut = kernel.packedLut
    /** r = high byte, g = low byte; LINEAR stays exact because the decode is linear in both. */
    private val shaderSetup = media3KernelProgramWithFallback(
        media3ReusePolarCenter(kernel, downscaling, antiring) || media3UsePrunedPolarSupport(kernel, downscaling),
    ) { referencePolar ->
        val resources = media3LutGlResources(
            listOf(media3KernelShader(kernel, downscaling, antiring, referencePolar)),
            listOf(Media3LutUpload(packedLut.rgba, MEDIA3_KERNEL_LUT_SIZE, 1, android.opengl.GLES20.GL_LINEAR)),
        )
        resources to Media3SinglePassProgram.forLuts(resources, listOf("uLut"))
    }
    private val resources = shaderSetup.first
    private val binder = shaderSetup.second
    private val passState = Media3KernelUniformState()
    private var inputWidth = 1
    private var inputHeight = 1
    private var fitWidth = 1
    private var fitHeight = 1
    private var mid: Media3Intermediate? = null
    private lateinit var firstPass: Media3KernelPassUniforms
    private var secondPass: Media3KernelPassUniforms? = null
    private var configured = false
    private val frameTargets = Media3FrameTargets()
    private var es3 = false
    private val configureUniforms: () -> Unit = {
        binder.setVec2("uLutValue", packedLut.min, packedLut.range)
        if (kernel.polar) {
            val uniforms = firstPass
            binder.setVec2("uDir", uniforms.direction[0], uniforms.direction[1])
            binder.setVec2("uSigmoid", uniforms.sigmoid[0], uniforms.sigmoid[1])
            binder.setFloat("uFilterScale", uniforms.filterScale[0])
            binder.setFloat("uAntiRing", uniforms.antiRing[0])
        }
    }
    private val uploadPassUniform: (String, FloatArray) -> Unit = { name, values ->
        if (values.size == 2) binder.setVec2(name, values[0], values[1])
        else binder.setFloat(name, values[0])
    }
    private val verifyPassUniforms: () -> Unit = { GlUtil.checkGlError() }
    private val firstPassUniforms: () -> Unit = {
        passState.apply(firstPass, uploadPassUniform, verifyPassUniforms)
    }
    private val secondPassUniforms: () -> Unit = {
        passState.apply(checkNotNull(secondPass), uploadPassUniform, verifyPassUniforms)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        if (configured && this.inputWidth == inputWidth && this.inputHeight == inputHeight)
            return Size(fitWidth, fitHeight)
        releaseIntermediate()
        this.inputWidth = inputWidth
        this.inputHeight = inputHeight
        val (width, height) = if (downscaling) media3DownscaleSize(inputWidth, inputHeight, outputWidth, outputHeight)
            else media3FitSize(inputWidth, inputHeight, outputWidth, outputHeight)
        fitWidth = width
        fitHeight = height
        try {
            // Horizontal pass result: output width, source height.
            if (!kernel.polar) {
                val capabilities = media3CurrentGlCapabilities()
                mid = media3Intermediate(fitWidth, inputHeight, useHighPrecision, capabilities)
                es3 = capabilities.es3
            }
            firstPass = passUniforms(inputWidth, inputHeight,
                if (kernel.polar) floatArrayOf(1f, 1f) else floatArrayOf(1f, 0f),
                pre = true, post = kernel.polar)
            secondPass = if (kernel.polar) null else
                passUniforms(fitWidth, inputHeight, floatArrayOf(0f, 1f), pre = false, post = true)
            // Keep static uniforms resident, with exact per-axis updates on the shared program.
            binder.configure(inputWidth, inputHeight, 1f)
            configured = true
            return Size(width, height)
        } catch (t: Throwable) {
            media3ShaderRollback(t) { releaseIntermediate() }
            throw t
        }
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        check(configured)
        try {
            if (kernel.polar) {
                binder.draw(inputTexId, 0f, configureUniforms)
                return
            }
            val mid = checkNotNull(mid)
            frameTargets.render(es3) {
                focus(mid.fbo, fitWidth, inputHeight)
                binder.drawWithPassUniforms(inputTexId, configureUniforms, firstPassUniforms)
                output()
                binder.drawWithPassUniforms(mid.texture, configureUniforms, secondPassUniforms)
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    /**
     * One pass reading [width]x[height]; [direction] (1,0)/(0,1) separable, (1,1)
     * polar. [pre] converts samples into sigmoid space, [post] converts the result back.
     */
    private fun passUniforms(width: Int, height: Int, direction: FloatArray, pre: Boolean, post: Boolean): Media3KernelPassUniforms {
        val scale = if (kernel.polar) minOf(fitWidth.toFloat() / inputWidth, fitHeight.toFloat() / inputHeight)
            else if (direction[0] > 0f) fitWidth.toFloat() / inputWidth else fitHeight.toFloat() / inputHeight
        return Media3KernelPassUniforms(
            floatArrayOf(width.toFloat(), height.toFloat()),
            direction,
            floatArrayOf(if (pre && sigmoid) 1f else 0f, if (post && sigmoid) 1f else 0f),
            floatArrayOf(if (downscaling) scale.coerceIn(0.01f, 1f) else 1f),
            floatArrayOf(if (post) antiring.coerceIn(0, 100) / 100f else 0f),
        )
    }

    override fun release() {
        try {
            media3ReleaseShaderResources({ super.release() }, { releaseIntermediate() },
                { binder.release() }, { resources.release() })
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    private fun releaseIntermediate() {
        configured = false
        secondPass = null
        passState.invalidate()
        val old = mid
        mid = null
        old?.release()
    }
}

/** MPV's oversample: nearest neighbour, pixels straddling an output edge blended linearly. */
private class Media3OversampleShaderProgram(
    useHighPrecision: Boolean,
    private val outputWidth: Int,
    private val outputHeight: Int,
) : BaseGlShaderProgram(media3IntermediatePrecision(useHighPrecision), /* texturePoolCapacity= */ 1) {
    private val program = Media3SinglePassProgram.create(MEDIA3_OVERSAMPLE)
    private var scaleX = 1f
    private var scaleY = 1f
    private val configureUniforms: () -> Unit = { program.setVec2("uScale", scaleX, scaleY) }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val (width, height) = media3FitSize(inputWidth, inputHeight, outputWidth, outputHeight)
        scaleX = width.toFloat() / inputWidth
        scaleY = height.toFloat() / inputHeight
        program.configure(inputWidth, inputHeight, 1f)
        return Size(width, height)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            program.draw(inputTexId, 0f, configureUniforms)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        try {
            media3ReleaseShaderResources({ super.release() }, { program.release() })
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}

private const val KERNEL_HEADER = """#version 100
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTexSampler;
uniform sampler2D uLut;
uniform vec2 uInputSize;
uniform vec2 uDir;
uniform vec2 uLutValue;
uniform vec2 uSigmoid;
uniform float uFilterScale;
uniform float uAntiRing;
varying vec2 vTexSamplingCoord;
// MPV's sigmoid constants, but Media3 already provides linear BT.709 RGB.
const float kSigCenter = 0.75;
const float kSigSlope = 6.5;
const float kSigOffset = 0.0075772413;
const float kSigScale = 0.8279063;
vec3 toSigmoid(vec3 c) {
  vec3 l = clamp(c, 0.0, 1.0);
  return kSigCenter - log(1.0 / (l * kSigScale + kSigOffset) - 1.0) / kSigSlope;
}
vec3 fromSigmoid(vec3 c) {
  vec3 l = (1.0 / (1.0 + exp(kSigSlope * (kSigCenter - clamp(c, 0.0, 1.0)))) - kSigOffset) / kSigScale;
  return clamp(l, 0.0, 1.0);
}
vec3 finishColor(vec3 c) { return uSigmoid.y > 0.5 ? fromSigmoid(c) : clamp(c, 0.0, 1.0); }
"""

// Only the measured 52-of-64 tap row-band family. Lanczos4Sharpest retains
// its original loop: dropping four zero-weight positions did not pay off.
internal fun media3UsePrunedPolarSupport(kernel: Media3Kernel, downscaling: Boolean): Boolean =
    kernel.polar && !downscaling && kernel.taps == 4 && kernel.support + 0.25 < sqrt(13.0)

/** Conservative phase-independent support bounds for wide polar upscaling.
 * A texel's closest possible distance to any f in [0,1]^2 is the distance
 * to that unit square. Keep a quarter-pixel safety margin for shader arithmetic.
 * No dynamic radius test, surviving weight, or accumulation order is changed.
 */
internal data class Media3PolarRow(val y: Int, val firstX: Int, val lastX: Int)

internal fun media3PolarSupportRows(kernel: Media3Kernel): List<Media3PolarRow> {
    require(kernel.polar)
    val offsets = 1 - kernel.taps..kernel.taps
    val safeRadius = kernel.support + 0.25
    fun minDistance(o: Int): Int = maxOf(0, -o, o - 1)
    return offsets.mapNotNull { y ->
        val dy = minDistance(y)
        val xs = offsets.filter { x ->
            val dx = minDistance(x)
            dx.toDouble() * dx + dy.toDouble() * dy <= safeRadius * safeRadius
        }
        if (xs.isEmpty()) null else Media3PolarRow(y, xs.first(), xs.last())
    }
}

/** Generated row bands keep static GLES2 loop bounds. */
internal fun media3PolarPrunedLoop(kernel: Media3Kernel, accumulation: String): String = buildString {
    val rows = media3PolarSupportRows(kernel)
    var i = 0
    while (i < rows.size) {
        val first = rows[i]
        var last = first
        i++
        while (i < rows.size && rows[i].y == last.y + 1 &&
            rows[i].firstX == first.firstX && rows[i].lastX == first.lastX) {
            last = rows[i++]
        }
        append("  for (int y = ").append(first.y).append("; y <= ").append(last.y).append("; y++) {\n")
        append("    for (int x = ").append(first.firstX).append("; x <= ").append(first.lastX).append("; x++) {\n")
        append("      vec2 o = vec2(float(x), float(y));\n")
        append("      float w = weight(length(o - f));\n")
        append("      if (w != 0.0) {\n").append(accumulation).append('\n')
        append("        wsum += w;\n      }\n    }\n  }\n")
    }
}

/** Shader for [kernel], with its radius and tap loop baked in like MPV's generated code. */
internal fun media3KernelShader(kernel: Media3Kernel, downscaling: Boolean = false, antiring: Int = 0,
                               referencePolar: Boolean = false): String =
    kernel.shaderSource(downscaling, antiring, referencePolar)

internal fun media3ReusePolarCenter(kernel: Media3Kernel, downscaling: Boolean, antiring: Int): Boolean =
    kernel.polar && !downscaling && kernel.taps == 2 && antiring > 0

/** Retry only a recoverable optimized-program setup failure, after transactional rollback. */
internal fun <T> media3KernelProgramWithFallback(useOptimizedPolar: Boolean, create: (referencePolar: Boolean) -> T): T {
    try {
        return create(false)
    } catch (failure: Exception) {
        if (!useOptimizedPolar || failure.suppressed.isNotEmpty() ||
            failure.cause?.suppressed?.isNotEmpty() == true ||
            (failure !is VideoFrameProcessingException && failure !is IllegalStateException)) throw failure
        try {
            return create(true)
        } catch (fallback: Throwable) {
            if (fallback !== failure) fallback.addSuppressed(failure)
            throw fallback
        }
    }
}

internal fun generateMedia3KernelShader(kernel: Media3Kernel, downscaling: Boolean, antiring: Int,
                                       referencePolar: Boolean = false): String {
    // A 2x reduction needs twice the kernel radius. Beyond 2x the plan uses native Lanczos.
    val taps = kernel.taps * if (downscaling) 2 else 1
    val radius = String.format(java.util.Locale.ROOT, "%.9f", kernel.support)
    val size = MEDIA3_KERNEL_LUT_SIZE
    val weight = """
// Kernel weight at distance d (source pixels) from the LUT; zero at and beyond the radius.
float weight(float d) {
  float t = d * uFilterScale / $radius;
  if (t >= 1.0) return 0.0;
  vec2 q = texture2D(uLut, vec2((t * ${size - 1}.0 + 0.5) / $size.0, 0.5)).rg;
  // 16-bit value from two bytes; factors below 1 keep mediump in range.
  return (q.r * (65280.0 / 65535.0) + q.g * (255.0 / 65535.0)) * uLutValue.y + uLutValue.x;
}
vec3 texel(vec2 t) {
  vec3 c = texture2D(uTexSampler, (t + 0.5) / uInputSize).rgb;
  return uSigmoid.x > 0.5 ? toSigmoid(c) : c;
}
// Prevent new extrema around sharp edges, measured in the active working space.
vec3 antiRing(vec3 color, vec2 base) {
  vec3 a = texel(base);
  vec3 b = texel(base + vec2(1.0, 0.0));
  vec3 c = texel(base + vec2(0.0, 1.0));
  vec3 d = texel(base + vec2(1.0, 1.0));
  vec3 lo = min(min(a, b), min(c, d));
  vec3 hi = max(max(a, b), max(c, d));
  return mix(color, clamp(color, lo, hi), uAntiRing);
}
"""
    // Only the separable upscale with anti-ringing benefits from retaining both
    // central taps. Preserve the original shaders for polar/downscale/disabled.
    val reuseCenter = !kernel.polar && !downscaling && antiring > 0
    val center = if (reuseCenter) "\n  vec3 center = vec3(0.0), nextCenter = vec3(0.0);" else ""
    val accumulation = if (reuseCenter) """
    vec3 sampleColor = texel(across + uDir * (base + float(i)));
    sum += sampleColor * w;
    wsum += w;
    if (i == 0) center = sampleColor;
    if (i == 1) nextCenter = sampleColor;
""".trim('\n') else """
    sum += texel(across + uDir * (base + float(i))) * w;
    wsum += w;
""".trim('\n')
    val output = if (reuseCenter) """
  if (uAntiRing > 0.0) {
    vec2 p = across + uDir * base;
    vec3 a = center;
    vec3 b = uDir.x > 0.5 ? nextCenter : texel(p + vec2(1.0, 0.0));
    vec3 c = uDir.y > 0.5 ? nextCenter : texel(p + vec2(0.0, 1.0));
    vec3 d = texel(p + vec2(1.0, 1.0));
    vec3 lo = min(min(a, b), min(c, d));
    vec3 hi = max(max(a, b), max(c, d));
    color = mix(color, clamp(color, lo, hi), uAntiRing);
  }
  gl_FragColor = vec4(finishColor(color), 1.0);
""".trim('\n') else
        "  gl_FragColor = vec4(finishColor(uAntiRing > 0.0 ? antiRing(color, across + uDir * base) : color), 1.0);"
    // The support-2 EWA kernels benefit from reusing their central texels.
    // Wide EWA timings did not establish a benefit; retain their reference.
    val reusePolarCenter = !referencePolar && media3ReusePolarCenter(kernel, downscaling, antiring)
    val polarCenter = if (reusePolarCenter) """
  vec3 a = texel(base);
  vec3 b = texel(base + vec2(1.0, 0.0));
  vec3 c = texel(base + vec2(0.0, 1.0));
  vec3 d = texel(base + vec2(1.0, 1.0));""" else ""
    val polarAccumulation = if (reusePolarCenter) """
        vec3 sampleColor;
        if (y == 0 && x == 0) sampleColor = a;
        else if (y == 0 && x == 1) sampleColor = b;
        else if (y == 1 && x == 0) sampleColor = c;
        else if (y == 1 && x == 1) sampleColor = d;
        else sampleColor = texel(base + o);
        sum += sampleColor * w;""".trim('\n') else
        "        sum += texel(base + o) * w;"
    val polarOutput = if (reusePolarCenter) """
  if (uAntiRing > 0.0) {
    vec3 lo = min(min(a, b), min(c, d));
    vec3 hi = max(max(a, b), max(c, d));
    color = mix(color, clamp(color, lo, hi), uAntiRing);
  }
  gl_FragColor = vec4(finishColor(color), 1.0);""".trim('\n') else
        "  gl_FragColor = vec4(finishColor(uAntiRing > 0.0 ? antiRing(color, base) : color), 1.0);"
    val polarLoop = if (!referencePolar && media3UsePrunedPolarSupport(kernel, downscaling))
        media3PolarPrunedLoop(kernel, polarAccumulation).trimEnd()
    else """
  for (int y = ${1 - taps}; y <= $taps; y++) {
    for (int x = ${1 - taps}; x <= $taps; x++) {
      vec2 o = vec2(float(x), float(y));
      float w = weight(length(o - f));
      if (w != 0.0) {
$polarAccumulation
        wsum += w;
      }
    }
  }
""".trim('\n')
    val main = if (kernel.polar) """
void main() {
  vec2 src = vTexSamplingCoord * uInputSize - 0.5;
  vec2 base = floor(src);
  vec2 f = src - base;
  vec3 sum = vec3(0.0);
  float wsum = 0.0;$polarCenter
$polarLoop
  vec3 color = wsum > 1e-6 ? sum / wsum : texel(floor(src + 0.5));
$polarOutput
}
""" else """
void main() {
  vec2 src = vTexSamplingCoord * uInputSize - 0.5;
  float along = dot(src, uDir);
  float base = floor(along);
  float f = along - base;
  // The other axis is not scaled in this pass: its texel row or column.
  vec2 across = (1.0 - uDir) * floor(vTexSamplingCoord * uInputSize);
  vec3 sum = vec3(0.0);
  float wsum = 0.0;$center
  for (int i = ${1 - taps}; i <= $taps; i++) {
    float w = weight(abs(float(i) - f));
$accumulation
  }
  vec3 color = abs(wsum) > 1e-6 ? sum / wsum : texel(across + uDir * floor(along + 0.5));
$output
}
"""
    return KERNEL_HEADER + weight + main
}

// MPV's pass_sample_oversample (threshold 0): round to nearest, blend only across the texel edge.
private const val MEDIA3_OVERSAMPLE = """#version 100
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTexSampler;
uniform vec2 uInputSize;
uniform vec2 uScale;
varying vec2 vTexSamplingCoord;
void main() {
  vec2 pos = vTexSamplingCoord - 0.5 / uInputSize;
  vec2 fcoord = fract(pos * uInputSize - 0.5);
  vec2 coeff = clamp(fcoord * uScale, 0.0, 1.0);
  vec3 color = texture2D(uTexSampler, pos + (coeff - fcoord) / uInputSize).rgb;
  gl_FragColor = vec4(color, 1.0);
}
"""

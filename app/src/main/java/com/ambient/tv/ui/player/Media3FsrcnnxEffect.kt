@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.ambient.tv.ui.player.backend.MPV_IMAGE_SHADERS
import com.ambient.tv.ui.player.backend.fsrcnnxGlesSource

/**
 * FSRCNNX (igv, GPL-3.0) uses learned coefficients from the existing MPV shader resources.
 * Unlike the MPV LUMA hook, Media3 receives linear RGB, so the model operates on encoded
 * Rec.709 luma and its 2x prediction is applied as a luminance correction to scaled RGB.
 * Signed feature maps use FP16 textures, reused only after their last reader has finished.
 */
internal val MEDIA3_FSRCNNX_SCALERS: Set<String> = setOf("fsrcnnx8", "fsrcnnx16")

internal data class Media3FsrcnnxPass(
    val description: String,
    val bindings: List<String>,
    val save: String?,
    val body: String,
)

/** Exact MPV layout: 14 or 26 //!HOOK LUMA passes; named feature maps are reusable. */
internal fun media3FsrcnnxPasses(source: String): List<Media3FsrcnnxPass>? {
    val markers = Regex("(?m)^//!HOOK LUMA\\s*$").findAll(source).map { it.range.first }.toList()
    if (markers.size !in setOf(14, 26)) return null
    val known = mutableSetOf("LUMA")
    val symbol = Regex("[A-Z][A-Z0-9]*")
    val passes = mutableListOf<Media3FsrcnnxPass>()
    markers.forEachIndexed { i, start ->
        val block = media3HookBlock(source, start, markers.getOrNull(i + 1) ?: source.length)
        val desc = block.description ?: return null
        val bindings = block.bindings
        val saves = block.saves
        val body = block.body
        if (bindings.isEmpty() || bindings.distinct().size != bindings.size ||
            bindings.any { it !in known || !it.matches(symbol) } ||
            saves.size != (if (i == markers.lastIndex) 0 else 1) ||
            saves.any { it == "LUMA" || !it.matches(symbol) } ||
            !body.contains("vec4 hook()") ||
            body.contains("#version") || "#extension" in body || block.hasCompute) return null
        // No output may be sampled while rendering to itself.
        if (saves.any { it in bindings }) return null
        val pass = Media3FsrcnnxPass(desc, bindings, saves.singleOrNull(), body)
        passes += pass
        pass.save?.let(known::add)
    }
    if (passes.first().bindings != listOf("LUMA") || passes.last().bindings != listOf("SUBCONV1") ||
        !passes.last().description.equals("aggregation", ignoreCase = true) ||
        passes[passes.lastIndex - 1].save != "SUBCONV1" ||
        passes.dropLast(1).any { it.save == null }) return null
    return passes
}

/** Translate only the verified MPV GLSL hook macros, without rewriting model weights. */
internal fun media3FsrcnnxFragment(pass: Media3FsrcnnxPass): String = buildString {
    append("#version 100\nprecision highp float;\nvarying vec2 vTexSamplingCoord;\n")
    append("uniform vec2 uInputSize;\n")
    pass.bindings.forEach { name -> append("uniform sampler2D u").append(name).append(";\n") }
    if ("LUMA" in pass.bindings) append(
        """
float inputLuma(vec2 uv) {
  vec3 linearRgb = texture2D(uLUMA, clamp(uv, vec2(0.0), vec2(1.0))).rgb;
  vec3 encoded = pow(clamp(linearRgb, 0.0, 1.0), vec3(1.0 / 2.2));
  return dot(encoded, vec3(0.2126, 0.7152, 0.0722));
}
"""
    )
    pass.bindings.forEach { name ->
        append("#define ").append(name).append("_pos vTexSamplingCoord\n")
        append("#define ").append(name).append("_size uInputSize\n")
        append("#define ").append(name).append("_pt (1.0 / uInputSize)\n")
        if (name == "LUMA") {
            append("#define LUMA_texOff(offset) inputLuma(vTexSamplingCoord + vec2(offset) / uInputSize)\n")
        } else {
            append("#define ").append(name).append("_texOff(offset) texture2D(u")
                .append(name).append(", clamp(vTexSamplingCoord + vec2(offset) / uInputSize, vec2(0.0), vec2(1.0)))\n")
            append("#define ").append(name).append("_tex(uv) texture2D(u")
                .append(name).append(", clamp((uv), vec2(0.0), vec2(1.0)))\n")
        }
    }
    append(fsrcnnxGlesSource(pass.body).replace(Regex("\\bmat4x4\\b"), "mat4")
        .replace("vec4 hook()", "vec4 cnnHook()")).append('\n')
    append("void main() { gl_FragColor = cnnHook(); }\n")
}

/** Match MPV's 1.3x guard, but cap expensive fragment CNNs until device audits qualify them. */
internal fun media3FsrcnnxBudgetAllows(
    scaler: String, width: Int, height: Int, outputWidth: Int, outputHeight: Int, fps: Float,
): Boolean {
    if (scaler !in MEDIA3_FSRCNNX_SCALERS || width <= 0 || height <= 0 ||
        outputWidth <= 0 || outputHeight <= 0) return false
    val (w, h) = media3FitSize(width, height, outputWidth, outputHeight)
    val scale = minOf(w.toDouble() / width, h.toDouble() / height)
    if (scale <= 1.3 || scale > 2.0) return false
    val rate = fps.takeIf { it.isFinite() && it > 0f } ?: 30f
    // 8-feature: 640x360/30. 16-feature: 480x270/30. MPV's full 2x 4K load is unsafe
    // with 12 simultaneous FP16 feature buffers on many mobile GPUs; keep the budget low.
    val sourcePixels = if (scaler == "fsrcnnx16") 480L * 270L else 640L * 360L
    return width.toLong() * height * rate <= sourcePixels * 30L &&
        w.toLong() * h * rate <= sourcePixels * 120L
}

internal class Media3FsrcnnxEffect(
    private val key: String,
    private val outputWidth: Int,
    private val outputHeight: Int,
    // The existing device audit compares the original RGBA target to the preferred luma target.
    private val preferRedPrediction: Boolean = true,
) : GlEffect {
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        media3FitSize(inputWidth, inputHeight, outputWidth, outputHeight) ==
            (inputWidth to inputHeight)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        if (useHdr) throw VideoFrameProcessingException("FSRCNNX is SDR-only")
        media3RequireFragmentHighp("FSRCNNX")
        val resource = MPV_IMAGE_SHADERS[key]?.resourceId
            ?: throw VideoFrameProcessingException("No FSRCNNX model for " + key)
        val source = context.resources.openRawResource(resource).bufferedReader().use { it.readText() }
        val passes = media3FsrcnnxPasses(source)
            ?: throw VideoFrameProcessingException("Invalid FSRCNNX shader: " + key)
        return Media3FsrcnnxShaderProgram(passes, outputWidth, outputHeight, preferRedPrediction)
    }
}

internal class Media3FsrcnnxShaderProgram(
    private val passes: List<Media3FsrcnnxPass>,
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val preferRedPrediction: Boolean,
) : BaseGlShaderProgram(false, /* texturePoolCapacity= */ 1) {
    private val texturePasses = passes.map { Media3TexturePass(it.bindings, it.save) }
    private val textureSlots = media3TextureSlotPlan(texturePasses)
    private val inputSlots = media3TextureInputSlots(texturePasses, textureSlots, "LUMA")
    private val samplerNames = passes.map { pass -> pass.bindings.map { "u" + it } }
    private val shaderResources = Media3ShaderResources()
    private val vertices = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())
    private val programs: List<Media3GraphPass> = shaderResources.build {
        passes.mapIndexed { index, pass ->
            Media3GraphPass.create(this, vertices, media3FsrcnnxFragment(pass), samplerNames[index],
                BooleanArray(inputSlots[index].size) { inputSlots[index][it] < 0 }, sizeName = "uInputSize")
        }
    }
    private val compose = shaderResources.build {
        Media3GraphPass.create(this, vertices,
            """#version 100
precision highp float;
varying vec2 vTexSamplingCoord;
uniform sampler2D uOriginal;
uniform sampler2D uPrediction;
void main() {
  vec3 original = texture2D(uOriginal, vTexSamplingCoord).rgb;
  vec3 encoded = pow(clamp(original, 0.0, 1.0), vec3(1.0 / 2.2));
  float oldLuma = dot(encoded, vec3(0.2126, 0.7152, 0.0722));
  float predicted = texture2D(uPrediction, vTexSamplingCoord).r;
  // Match the predicted luma while keeping the original chroma differences.
  vec3 corrected = clamp(encoded + vec3(predicted - oldLuma), 0.0, 1.0);
  gl_FragColor = vec4(pow(corrected, vec3(2.2)), 1.0);
}
""", listOf("uOriginal", "uPrediction"), booleanArrayOf(true, false))
    }
    private val targets = mutableListOf<Media3Intermediate>()
    private var prediction: Media3Intermediate? = null
    // Read only during qualification, after successful configure on this GL thread.
    internal val predictionFormat: Media3IntermediateFormat
        get() = checkNotNull(checkNotNull(prediction).format)
    private var width = 1
    private var height = 1
    private var fittedWidth = 1
    private var fittedHeight = 1
    private val frameTargets = Media3FrameTargets()
    private var es3 = false
    private var targetResources: Media3ShaderResources? = null

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        // The entire graph overwrites its scratch targets on every frame.
        // A successful same-size configuration already owns all needed targets.
        if (width == inputWidth && height == inputHeight &&
            prediction != null && targets.size == textureSlots.slotCount) {
            return Size(fittedWidth, fittedHeight)
        }
        releaseTargets()
        width = inputWidth
        height = inputHeight
        val fitted = media3FitSize(inputWidth, inputHeight, targetWidth, targetHeight)
        fittedWidth = fitted.first
        fittedHeight = fitted.second
        val maxTex = media3MaxTextureSize()
        if (inputWidth.toLong() * 2L > maxTex || inputHeight.toLong() * 2L > maxTex)
            throw VideoFrameProcessingException("FSRCNNX prediction exceeds maximum texture size")
        val owner = Media3ShaderResources()
        targetResources = owner
        try {
            val capabilities = media3CurrentGlCapabilities()
            es3 = capabilities.es3
            repeat(textureSlots.slotCount) {
                targets += owner.acquire({ media3SsimIntermediate(width, height, capabilities) }, Media3Intermediate::release)
            }
            // SUBCONV1 predicts a true 2x luma plane; interpolation to the display happens
            // only after the learned subpixel shuffle, never inside its feature maps.
            // The aggregation hook writes (Y, 0, 0, 1); compose samples only Y.
            // R16F retains the same half-float precision at one quarter of the texel payload.
            prediction = owner.acquire({
                if (preferRedPrediction) media3NeuralLumaIntermediate(width * 2, height * 2,
                    allowCompatibleFallback = true)
                else media3Intermediate(width * 2, height * 2, false, capabilities)
            }, Media3Intermediate::release)
            for (index in programs.indices) {
                val program = programs[index]
                program.configure(width, height)
                for (unit in inputSlots[index].indices) {
                    val slot = inputSlots[index][unit]
                    if (slot >= 0) program.setTexture(unit, targets[slot].texture)
                }
            }
            compose.configure(width, height)
            compose.setTexture(1, checkNotNull(prediction).texture)
        } catch (t: Throwable) {
            media3ShaderRollback(t) { releaseTargets() }
            throw t
        }
        return Size(fittedWidth, fittedHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            frameTargets.render(es3) {
                media3LinearFilter(inputTexId)
                for (index in programs.indices) {
                    val last = index == passes.lastIndex
                    val out = if (last) checkNotNull(prediction) else targets[textureSlots.slotByPass[index]]
                    focus(out.fbo,
                        if (last) width * 2 else width, if (last) height * 2 else height)
                    programs[index].draw(inputTexId)
                }
                output()
                media3LinearFilter(checkNotNull(prediction).texture)
                compose.draw(inputTexId)
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun releaseTargets() {
        val old = targetResources
        targetResources = null
        targets.clear()
        prediction = null
        old?.release()
    }

    override fun release() {
        try {
            media3ReleaseShaderResources({ super.release() }, { releaseTargets() }, { shaderResources.release() })
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}

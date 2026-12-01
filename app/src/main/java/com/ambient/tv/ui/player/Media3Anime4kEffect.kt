@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.ambient.tv.ui.player.backend.MPV_IMAGE_SHADERS
import com.ambient.tv.ui.player.backend.anime4kGlesSource

/** The same four Anime4K v3.2 CNN models bundled for MPV (MIT, bloc97). */
internal val MEDIA3_ANIME4K_SCALERS = setOf(
    "anime4k", "anime4k_denoise", "anime4k_m", "anime4k_denoise_m",
)

/**
 * A CNN pass from the existing MPV shader asset. A separate GL program is needed for each
 * //!SAVE: learned feature maps are *signed* and must not be clamped into an RGBA8 texture.
 */
internal data class Media3Anime4kPass(
    val description: String,
    val bindings: List<String>,
    val save: String,
    val body: String,
)

/** Strict parser for the shipped MPV Anime4K shader dialect; malformed assets fail closed. */
internal fun media3Anime4kPasses(source: String): List<Media3Anime4kPass>? {
    val permitted = setOf("MAIN", "conv2d_tf", "conv2d_1_tf", "conv2d_2_tf",
        "conv2d_3_tf", "conv2d_4_tf", "conv2d_5_tf", "conv2d_6_tf", "conv2d_last_tf")
    val starts = Regex("(?m)^//!DESC ").findAll(source).map { it.range.first }.toList()
    if (starts.size !in setOf(5, 9)) return null
    val known = mutableSetOf("MAIN")
    val passes = starts.mapIndexed { i, start ->
        val block = media3HookBlock(source, start, starts.getOrNull(i + 1) ?: source.length)
        val description = block.firstLine.removePrefix("//!DESC ").trim()
        val bindings = block.bindings
        val saves = block.saves
        val code = block.body
        if (!description.startsWith("Anime4K-v3.2-") || bindings.isEmpty() ||
            bindings.any { it !in known || it !in permitted } ||
            saves.size != 1 || saves[0] !in permitted ||
            (saves[0] == "MAIN") != (i == starts.lastIndex) ||
            (saves[0] != "MAIN" && saves[0] in known) ||
            !code.contains("vec4 hook()") || code.contains("#version")) return null
        known += saves[0]
        Media3Anime4kPass(description, bindings, saves[0], code)
    }
    if (passes.first().bindings != listOf("MAIN") ||
        passes.last().bindings != listOf("MAIN", "conv2d_last_tf") ||
        passes[passes.lastIndex - 1].save != "conv2d_last_tf" ||
        passes.dropLast(1).any { it.save == "MAIN" }) return null
    // S: 4 convolution passes; M: 7 convolutions plus a 1x1 feature combination.
    if ((passes.size == 5 && passes.dropLast(1).any { it.bindings.size != 1 }) ||
        (passes.size == 9 && passes[7].bindings.size != 7)) return null
    return passes
}

/** Share positive/negative ReLU input fetches without reordering learned sums.
 * Strictly recognize the two pinned signed-feature convolution layouts.
 * A driver may already coalesce these reads; qualify register pressure and timing before enabling.
 */
internal fun media3Anime4kSharedReluBody(pass: Media3Anime4kPass): String? {
    if ("MAIN" in pass.bindings || pass.save == "MAIN") return null
    val spatial = pass.bindings.size == 1 && pass.description.endsWith("-Conv-4x3x3x8")
    val pointwise = pass.bindings.size == 7 && pass.description.endsWith("-Conv-4x1x1x56")
    if (!spatial && !pointwise) return null
    val lines = pass.body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val samples = if (spatial) 9 else 7
    val macroCount = if (spatial) 2 else 2 * samples
    if (lines.size != macroCount + 2 * samples + 4 || lines[macroCount] != "vec4 hook() {" ||
        lines[lines.lastIndex - 1] != "return result;" || lines.last() != "}") return null
    if (spatial) {
        val name = pass.bindings.single()
        if (lines[0] != "#define go_0(x_off, y_off) (max((" + name + "_texOff(vec2(x_off, y_off))), 0.0))" ||
            lines[1] != "#define go_1(x_off, y_off) (max(-(" + name + "_texOff(vec2(x_off, y_off))), 0.0))") return null
    } else {
        for ((i, name) in pass.bindings.withIndex()) {
            val read = name + "_tex(" + name + "_pos)"
            if (lines[2 * i] != "#define g_" + (2 * i) + " (max((" + read + "), 0.0))" ||
                lines[2 * i + 1] != "#define g_" + (2 * i + 1) + " (max(-(" + read + "), 0.0))") return null
        }
    }
    val number = """[-+]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][-+]?\d+)?"""
    val matrix = List(16) { number }.joinToString(",\\s*")
    val bias = List(4) { number }.joinToString(",\\s*")
    val result = ArrayList<String>(2 * samples)
    for (i in 0 until 2 * samples) {
        val tap = if (spatial) i % samples else i / 2
        val negative = if (spatial) i >= samples else i % 2 == 1
        val coordinates = (tap / 3 - 1).toString() + ".0, " + (tap % 3 - 1) + ".0"
        val suffix = if (spatial) "go_" + (if (negative) 1 else 0) + "(" + coordinates + ")"
            else "g_" + i
        val line = lines[macroCount + 1 + i]
        val prefix = if (i == 0) "vec4 result = " else "result += "
        if (!Regex(Regex.escape(prefix) + """mat4\($matrix\) \* """ + Regex.escape(suffix) + ";").matches(line))
            return null
        result += line.removeSuffix(suffix + ";")
    }
    val biasLine = lines[macroCount + 1 + 2 * samples]
    if (!Regex("""result \+= vec4\($bias\);""").matches(biasLine)) return null
    return buildString {
        append("vec4 hook() {\n")
        // In the pointwise layer each +/- pair is adjacent; only one sample stays live.
        if (pointwise) append("vec4 sharedFeature;\n")
        for (i in 0 until 2 * samples) {
            val tap = if (spatial) i % samples else i / 2
            val negative = if (spatial) i >= samples else i % 2 == 1
            val variable = if (spatial) "sharedFeature" + tap else "sharedFeature"
            if (!negative) {
                if (spatial) {
                    append("vec4 ").append(variable).append(" = ").append(pass.bindings.single())
                        .append("_texOff(vec2(").append(tap / 3 - 1).append(".0, ")
                        .append(tap % 3 - 1).append(".0));\n")
                } else {
                    val name = pass.bindings[tap]
                    append(variable).append(" = ").append(name).append("_tex(")
                        .append(name).append("_pos);\n")
                }
            }
            append(result[i]).append("max(")
            if (negative) append("-")
            append(variable).append(", vec4(0.0));\n")
        }
        append(biasLine).append("\nreturn result;\n}\n")
    }
}

/**
 * MPV MAIN is gamma-encoded in the bundled model, whereas Media3 feeds linear BT.709 RGB
 * into GlEffect. Encode only the original input samples, and decode the final reconstructed RGB.
 * The learned mat4 weights and all intermediate signed feature values remain unchanged.
 */
internal fun media3Anime4kFragment(pass: Media3Anime4kPass, preferSharedRelu: Boolean = false): String = buildString {
    append("#version 100\nprecision highp float;\n")
    append("varying vec2 vTexSamplingCoord;\nuniform vec2 uInputSize;\n")
    // Float arithmetic precision does not set sampler precision. The signed FP16 feature
    // maps must not be read through GLSL ES's default lowp sampler (or driver mediump path).
    pass.bindings.forEach { name -> append("uniform highp sampler2D u").append(name).append(";\n") }
    if ("MAIN" in pass.bindings) {
        append(
            """
vec4 animeInput(vec2 uv) {
  vec4 c = texture2D(uMAIN, clamp(uv, vec2(0.0), vec2(1.0)));
  return vec4(pow(clamp(c.rgb, 0.0, 1.0), vec3(1.0 / 2.2)), c.a);
}
"""
        )
    }
    for (name in pass.bindings) {
        append("#define ").append(name).append("_pos vTexSamplingCoord\n")
        append("#define ").append(name).append("_size uInputSize\n")
        append("#define ").append(name).append("_pt (1.0 / uInputSize)\n")
        if (name == "MAIN") {
            append("#define MAIN_tex(uv) animeInput((uv))\n")
            append("#define MAIN_texOff(offset) animeInput(vTexSamplingCoord + (offset) / uInputSize)\n")
        } else {
            append("#define ").append(name).append("_tex(uv) texture2D(u").append(name).append(", (uv))\n")
            append("#define ").append(name).append("_texOff(offset) texture2D(u").append(name)
                .append(", vTexSamplingCoord + (offset) / uInputSize)\n")
        }
    }
    val body = if (preferSharedRelu) media3Anime4kSharedReluBody(pass) ?: pass.body else pass.body
    append(anime4kGlesSource(body).replace("vec4 hook()", "vec4 animeHook()")).append('\n')
    if (pass.save == "MAIN") {
        append(
            """
void main() {
  vec4 encoded = animeHook();
  gl_FragColor = vec4(pow(clamp(encoded.rgb, 0.0, 1.0), vec3(2.2)), 1.0);
}
"""
        )
    } else append("void main() { gl_FragColor = animeHook(); }\n")
}

/** A conservative bound for multi-pass Anime4K. M uses eight signed feature maps. */
internal fun media3Anime4kBudgetAllows(
    scaler: String, width: Int, height: Int, outputWidth: Int, outputHeight: Int, fps: Float,
): Boolean {
    if (scaler !in MEDIA3_ANIME4K_SCALERS || width <= 0 || height <= 0 ||
        outputWidth <= 0 || outputHeight <= 0) return false
    val (outW, outH) = media3FitSize(width, height, outputWidth, outputHeight)
    val enlargement = minOf(outW.toDouble() / width, outH.toDouble() / height)
    val rate = fps.takeIf { it.isFinite() && it > 0f } ?: 30f
    // MPV's //!WHEN requires at least 1.2x on both axes; no 3x+ CNN extrapolation.
    if (enlargement <= 1.2 || enlargement > 2.0) return false
    val sourceRate = if (scaler.endsWith("_m")) 960L * 540L * 30L else 1280L * 720L * 30L
    return width.toLong() * height * rate <= sourceRate &&
        outW.toLong() * outH * rate <= 4L * sourceRate &&
        width <= 1920 && height <= 1080
}

/** Exact Anime4K model weights from MPV, evaluated on Media3's GL thread. */
internal class Media3Anime4kEffect(
    private val key: String,
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val preferSharedRelu: Boolean = false,
) : GlEffect {
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        media3FitSize(inputWidth, inputHeight, targetWidth, targetHeight) ==
            (inputWidth to inputHeight)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        if (useHdr) throw VideoFrameProcessingException("Anime4K CNN is SDR-only")
        media3RequireFragmentHighp("Anime4K")
        val resource = MPV_IMAGE_SHADERS[key]?.resourceId
            ?: throw VideoFrameProcessingException("Anime4K model " + key + " is unavailable")
        val shaderText = context.resources.openRawResource(resource)
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val passes = media3Anime4kPasses(shaderText)
            ?: throw VideoFrameProcessingException("Invalid Anime4K model " + key)
        return Media3Anime4kProgram(passes, targetWidth, targetHeight, preferSharedRelu)
    }
}

private class Media3Anime4kProgram(
    private val passes: List<Media3Anime4kPass>,
    private val targetWidth: Int,
    private val targetHeight: Int,
    preferSharedRelu: Boolean,
) : BaseGlShaderProgram(false, /* texturePoolCapacity= */ 1) {
    private val texturePasses = passes.map {
        Media3TexturePass(it.bindings, it.save.takeUnless { name -> name == "MAIN" })
    }
    private val textureSlots = media3TextureSlotPlan(texturePasses)
    private val inputSlots = media3TextureInputSlots(texturePasses, textureSlots, "MAIN")
    private val samplerNames = passes.map { pass -> pass.bindings.map { "u" + it } }
    private val shaderResources = Media3ShaderResources()
    private val vertices = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())
    private val programs: List<Media3GraphPass> = shaderResources.build {
        passes.mapIndexed { index, pass ->
            Media3GraphPass.create(this, vertices, media3Anime4kFragment(pass, preferSharedRelu), samplerNames[index],
                BooleanArray(inputSlots[index].size) { inputSlots[index][it] < 0 }, sizeName = "uInputSize")
        }
    }
    private val finish = shaderResources.build {
        Media3GraphPass.create(this, vertices,
            """#version 100
precision highp float;
varying vec2 vTexSamplingCoord;
uniform highp sampler2D uImage;
void main() { gl_FragColor = texture2D(uImage, vTexSamplingCoord); }
""", listOf("uImage"), booleanArrayOf(false))
    }
    private val featureTargets = mutableListOf<Media3Intermediate>()
    private var fitTarget: Media3Intermediate? = null
    private var inputWidth = 1
    private var inputHeight = 1
    private val frameTargets = Media3FrameTargets()
    private var es3 = false
    private var targetResources: Media3ShaderResources? = null
    private var configured = false

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        // No temporal history is stored in these targets; the next frame
        // overwrites them all. Retain the successful configuration in this context.
        if (configured && this.inputWidth == inputWidth && this.inputHeight == inputHeight) {
            val (w, h) = media3FitSize(inputWidth, inputHeight, targetWidth, targetHeight)
            return Size(w, h)
        }
        releaseTextures()
        val maxTexture = media3MaxTextureSize()
        if (inputWidth * 2L > maxTexture || inputHeight * 2L > maxTexture)
            throw VideoFrameProcessingException("Anime4K 2x texture exceeds GPU limit")
        val units = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_IMAGE_UNITS, units, 0)
        if (passes.maxOf { it.bindings.size } > units[0])
            throw VideoFrameProcessingException("Anime4K needs more fragment samplers")
        this.inputWidth = inputWidth
        this.inputHeight = inputHeight
        val (w, h) = media3FitSize(inputWidth, inputHeight, targetWidth, targetHeight)
        val owner = Media3ShaderResources()
        targetResources = owner
        try {
            val capabilities = media3CurrentGlCapabilities()
            es3 = capabilities.es3
            repeat(textureSlots.slotCount) {
                featureTargets += owner.acquire({ media3SsimIntermediate(inputWidth, inputHeight, capabilities) }, Media3Intermediate::release)
            }
            for (index in programs.indices) {
                val program = programs[index]
                program.configure(inputWidth, inputHeight)
                for (unit in inputSlots[index].indices) {
                    val slot = inputSlots[index][unit]
                    if (slot >= 0) program.setTexture(unit, featureTargets[slot].texture)
                }
            }
            if (w != inputWidth * 2 || h != inputHeight * 2) {
                // The model always predicts a 2x feature grid. Its result is fitted to the
                // actual panel with linear RGB; this never forces the display past its mode.
                fitTarget = owner.acquire({ media3Intermediate(inputWidth * 2, inputHeight * 2, false, capabilities) }, Media3Intermediate::release)
                finish.configure(inputWidth, inputHeight)
                finish.setTexture(0, checkNotNull(fitTarget).texture)
            }
            configured = true
        } catch (t: Throwable) {
            media3ShaderRollback(t) { releaseTextures() }
            throw t
        }
        return Size(w, h)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            frameTargets.render(es3) {
                // The final depth-to-space pass samples MAIN at 2x pixel centers: interpolate
                // the decoded input rather than using the driver's previous NEAREST state.
                media3LinearFilter(inputTexId)
                for (index in programs.indices) {
                    val last = index == passes.lastIndex
                    if (last) {
                        fitTarget?.let {
                            focus(it.fbo, inputWidth * 2, inputHeight * 2)
                        } ?: output()
                    } else {
                        val t = featureTargets[textureSlots.slotByPass[index]]
                        focus(t.fbo, inputWidth, inputHeight)
                    }
                    programs[index].draw(inputTexId)
                }
                fitTarget?.let { target ->
                    output()
                    media3LinearFilter(target.texture)
                    finish.draw(inputTexId)
                }
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun releaseTextures() {
        configured = false
        val old = targetResources
        targetResources = null
        featureTargets.clear()
        fitTarget = null
        old?.release()
    }

    override fun release() {
        try {
            media3ReleaseShaderResources({ super.release() }, { releaseTextures() }, { shaderResources.release() })
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}

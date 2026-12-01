@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLES30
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

/** Strictly recognize the pinned first layer. No approximation, reordered sums or
 * intermediate luma quantization: each tap is shared before the original FP16 outputs.
 * Unexpected model syntax cannot enter this candidate path.
 */
internal fun media3FsrcnnxFusedFeatures(passes: List<Media3FsrcnnxPass>): Pair<Int, String>? {
    val count = when (passes.size) { 14 -> 2; 26 -> 4; else -> return null }
    val number = """-?\d+\.\d+"""
    val weights = """($number,$number,$number,$number)"""
    val biasPattern = Regex("""vec4 res = vec4\($weights\);""")
    val tapPattern = Regex("""res \+= vec4\($weights\) \* float\(LUMA_texOff\(vec2\((-?\d+),(-?\d+)\)\)\);""")
    val biases = ArrayList<String>(count)
    val terms = ArrayList<List<String>>(count)
    for (i in 0 until count) {
        val pass = passes[i]
        if (pass.bindings != listOf("LUMA") || pass.save != "FEATURE" + (i + 1) ||
            pass.description != "feature map " + (i + 1)) return null
        val lines = pass.body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size != 30 || lines[0] != "vec4 hook()" || lines[1] != "{" ||
            lines[28] != "return res;" || lines[29] != "}") return null
        biases += biasPattern.matchEntire(lines[2])?.groupValues?.get(1) ?: return null
        val coefficients = ArrayList<String>(25)
        for (tap in 0 until 25) {
            val m = tapPattern.matchEntire(lines[3 + tap]) ?: return null
            if (m.groupValues[2].toIntOrNull() != tap / 5 - 2 ||
                m.groupValues[3].toIntOrNull() != tap % 5 - 2) return null
            coefficients += m.groupValues[1]
        }
        terms += coefficients
    }
    val fragment = buildString {
        // Reuse the reference's RGB sampling/encoding helper verbatim, translated to ES3.
        append(media3FsrcnnxFragment(passes.first()).substringBefore("#define")
            .replace("#version 100", "#version 300 es")
            .replace("varying vec2", "in vec2").replace("texture2D(", "texture("))
        for (i in 0 until count) {
            append("layout(location = ").append(i).append(") out vec4 feature").append(i).append(";\n")
        }
        append("void main() {\n")
        for (i in 0 until count) {
            append("vec4 res").append(i).append(" = vec4(").append(biases[i]).append(");\n")
        }
        // Keep only one sample live at a time; each accumulator follows its original tap order.
        append("float sampleY;\n")
        for (tap in 0 until 25) {
            append("sampleY = inputLuma(vTexSamplingCoord + vec2(")
                .append(tap / 5 - 2).append(",").append(tap % 5 - 2).append(") / uInputSize);\n")
            for (i in 0 until count) {
                append("res").append(i).append(" += vec4(").append(terms[i][tap])
                    .append(") * sampleY;\n")
            }
        }
        for (i in 0 until count) append("feature").append(i).append(" = res").append(i).append(";\n")
        append("}\n")
    }
    return count to fragment
}

/** Share taps only within one independent mapping layer; retain original FP16 boundaries. */
internal fun media3FsrcnnxFusedMapping(passes: List<Media3FsrcnnxPass>, layer: Int): Pair<Int, String>? {
    val count = when (passes.size) { 14 -> 2; 26 -> 4; else -> return null }
    if (layer !in 1..4) return null
    val start = layer * count
    val group = passes.subList(start, start + count)
    val bindings = group.first().bindings
    val expectedInputs = List(count) { i ->
        (when (layer) { 1 -> "FEATURE"; 2, 4 -> "MODEL2"; else -> "MODEL" }) + (i + 1)
    }
    if (bindings != expectedInputs) return null
    val number = """-?\d+\.\d+"""
    val vec = List(4) { number }.joinToString(",")
    val matrix = List(16) { number }.joinToString(",")
    val biasPattern = Regex("""vec4 res = vec4\(($vec)\);""")
    val tapPattern = Regex("""res \+= mat4\(($matrix)\) \* ([A-Z][A-Z0-9]*)_texOff\(vec2\((-?\d+),(-?\d+)\)\);""")
    val activationPattern = Regex("""res = max\(res, vec4\(0\.0\)\) \+ vec4\(($vec)\) \* min\(res, vec4\(0\.0\)\);""")
    val taps = count * 9
    val biases = ArrayList<String>(count)
    val terms = ArrayList<List<String>>(count)
    val activations = ArrayList<String>(count)
    for ((i, pass) in group.withIndex()) {
        val expectedSave = (if (layer % 2 == 1) "MODEL2" else "MODEL") + (i + 1)
        if (pass.description != "mapping " + layer + "_" + (i + 1) ||
            pass.save != expectedSave || pass.bindings != bindings || expectedSave in bindings) return null
        val lines = pass.body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size != taps + 6 || lines[0] != "vec4 hook()" || lines[1] != "{" ||
            lines[taps + 4] != "return res;" || lines[taps + 5] != "}") return null
        biases += biasPattern.matchEntire(lines[2])?.groupValues?.get(1) ?: return null
        val coefficients = ArrayList<String>(taps)
        for (tap in 0 until taps) {
            val m = tapPattern.matchEntire(lines[3 + tap]) ?: return null
            val pos = tap / count
            if (m.groupValues[2] != bindings[tap % count] ||
                m.groupValues[3].toIntOrNull() != pos / 3 - 1 ||
                m.groupValues[4].toIntOrNull() != pos % 3 - 1) return null
            coefficients += m.groupValues[1]
        }
        terms += coefficients
        activations += activationPattern.matchEntire(lines[taps + 3])?.groupValues?.get(1) ?: return null
    }
    return count to buildString {
        append(media3FsrcnnxFragment(group.first()).substringBefore("#define")
            .replace("#version 100", "#version 300 es").replace("varying vec2", "in vec2"))
        for (i in 0 until count) append("layout(location = ").append(i)
            .append(") out vec4 feature").append(i).append(";\n")
        append("void main() {\n")
        for (i in 0 until count) append("vec4 res").append(i)
            .append(" = vec4(").append(biases[i]).append(");\n")
        append("vec4 sampleFeature;\n")
        for (tap in 0 until taps) {
            val pos = tap / count
            append("sampleFeature = texture(u").append(bindings[tap % count])
                .append(", clamp(vTexSamplingCoord + vec2(vec2(")
                .append(pos / 3 - 1).append(",").append(pos % 3 - 1)
                .append(")) / uInputSize, vec2(0.0), vec2(1.0)));\n")
            for (i in 0 until count) append("res").append(i).append(" += mat4(")
                .append(terms[i][tap]).append(") * sampleFeature;\n")
        }
        for (i in 0 until count) {
            append("res").append(i).append(" = max(res").append(i)
                .append(", vec4(0.0)) + vec4(").append(activations[i])
                .append(") * min(res").append(i).append(", vec4(0.0));\n")
            append("feature").append(i).append(" = res").append(i).append(";\n")
        }
        append("}\n")
    }
}

/** Share the final model maps, but keep the distinct residual input and PReLU per output. */
internal fun media3FsrcnnxFusedResidual(passes: List<Media3FsrcnnxPass>): Pair<Int, String>? {
    val count = when (passes.size) { 14 -> 2; 26 -> 4; else -> return null }
    val start = 5 * count
    val models = List(count) { "MODEL" + (it + 1) }
    val features = List(count) { "FEATURE" + (it + 1) }
    val number = """-?\d+\.\d+"""
    val vec = List(4) { number }.joinToString(",")
    val matrix = List(16) { number }.joinToString(",")
    val biasPattern = Regex("""vec4 res = vec4\(($vec)\);""")
    val tapPattern = Regex("""res \+= mat4\(($matrix)\) \* ([A-Z][A-Z0-9]*)_texOff\(0\);""")
    val activationPattern = Regex("""res = max\(res, vec4\(0\.0\)\) \+ vec4\(($vec)\) \* min\(res, vec4\(0\.0\)\);""")
    val biases = ArrayList<String>(count)
    val terms = ArrayList<List<String>>(count)
    val activations = ArrayList<String>(count)
    for (i in 0 until count) {
        val pass = passes[start + i]
        if (pass.description != "sub-band residuals " + (i + 1) || pass.save != "RES" + (i + 1) ||
            pass.bindings != models + features[i]) return null
        val lines = pass.body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size != count + 7 || lines[0] != "vec4 hook()" || lines[1] != "{" ||
            lines[count + 3] != "res += " + features[i] + "_texOff(0);" ||
            lines[count + 5] != "return res;" || lines[count + 6] != "}") return null
        biases += biasPattern.matchEntire(lines[2])?.groupValues?.get(1) ?: return null
        val coefficients = ArrayList<String>(count)
        for (tap in 0 until count) {
            val m = tapPattern.matchEntire(lines[3 + tap]) ?: return null
            if (m.groupValues[2] != models[tap]) return null
            coefficients += m.groupValues[1]
        }
        terms += coefficients
        activations += activationPattern.matchEntire(lines[count + 4])?.groupValues?.get(1) ?: return null
    }
    return count to buildString {
        append("#version 300 es\nprecision highp float;\nin vec2 vTexSamplingCoord;\nuniform vec2 uInputSize;\n")
        for (name in models + features) append("uniform sampler2D u").append(name).append(";\n")
        for (i in 0 until count) append("layout(location = ").append(i)
            .append(") out vec4 feature").append(i).append(";\n")
        append("void main() {\nvec4 sampleFeature;\n")
        for (i in 0 until count) append("vec4 res").append(i)
            .append(" = vec4(").append(biases[i]).append(");\n")
        for (tap in 0 until count) {
            append("sampleFeature = texture(u").append(models[tap])
                .append(", clamp(vTexSamplingCoord + vec2(0) / uInputSize, vec2(0.0), vec2(1.0)));\n")
            for (i in 0 until count) append("res").append(i).append(" += mat4(")
                .append(terms[i][tap]).append(") * sampleFeature;\n")
        }
        for (i in 0 until count) {
            append("res").append(i).append(" += texture(u").append(features[i])
                .append(", clamp(vTexSamplingCoord + vec2(0) / uInputSize, vec2(0.0), vec2(1.0)));\n")
            append("res").append(i).append(" = max(res").append(i)
                .append(", vec4(0.0)) + vec4(").append(activations[i])
                .append(") * min(res").append(i).append(", vec4(0.0));\n")
            append("feature").append(i).append(" = res").append(i).append(";\n")
        }
        append("}\n")
    }
}

/** Candidate MRT FBO owns no textures. Only the draw binding changes, even on failure. */
private fun media3FsrcnnxFeatureFbo(textures: IntArray): Int {
    require(textures.size in 2..4 && textures.distinct().size == textures.size)
    val target = GLES30.GL_DRAW_FRAMEBUFFER
    val previous = IntArray(1)
    val name = IntArray(1)
    GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, previous, 0)
    GlUtil.checkGlError()
    try {
        GLES20.glGenFramebuffers(1, name, 0)
        GlUtil.checkGlError()
        check(name[0] != 0)
        try {
            GLES20.glBindFramebuffer(target, name[0])
            val attachments = IntArray(textures.size) { GLES20.GL_COLOR_ATTACHMENT0 + it }
            for (i in textures.indices) {
                GLES20.glFramebufferTexture2D(target, attachments[i], GLES20.GL_TEXTURE_2D, textures[i], 0)
            }
            GLES30.glDrawBuffers(attachments.size, attachments, 0)
            GlUtil.checkGlError()
            check(GLES20.glCheckFramebufferStatus(target) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                "FSRCNNX feature MRT framebuffer incomplete"
            }
        } catch (failure: Throwable) {
            media3ShaderRollback(failure) {
                GLES20.glBindFramebuffer(target, previous[0])
                GlUtil.checkGlError()
            }
            throw failure
        }
        try {
            GLES20.glBindFramebuffer(target, previous[0])
            GlUtil.checkGlError()
        } catch (failure: Exception) {
            throw Media3FsrcnnxUnsafeGlState(failure)
        }
        return name[0]
    } catch (failure: Throwable) {
        if (name[0] != 0) media3ShaderRollback(failure) { GlUtil.deleteFbo(name[0]) }
        throw failure
    }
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
    // Requested by default (owner directive); admitted per context, see media3FsrcnnxMrtAdmitted.
    // Audits pass false to select the separate-pass reference or a partial candidate.
    private val preferFusedFeatures: Boolean = MEDIA3_FSRCNNX_MRT_DEFAULT,
    private val preferFusedMapping: Boolean = MEDIA3_FSRCNNX_MRT_DEFAULT,
    private val preferFusedResidual: Boolean = MEDIA3_FSRCNNX_MRT_DEFAULT,
    private val auditFault: ((Media3FsrcnnxFaultPoint) -> Unit)? = null,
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
        return Media3FsrcnnxShaderProgram(passes, outputWidth, outputHeight, preferRedPrediction,
            preferFusedFeatures, preferFusedMapping, preferFusedResidual, auditFault)
    }
}

/** Own one graph at a time; a failed candidate never shares a program or target with its reference. */
internal class Media3FsrcnnxRoute<G : Any>(
    private var candidate: Boolean,
    private val create: (Boolean) -> G,
    private val destroy: (G) -> Unit,
    private val canRetry: (Exception) -> Boolean,
) {
    private var graph: G? = null
    private var closed = false
    val current: G get() = checkNotNull(graph)

    private fun get(): G {
        check(!closed)
        return graph ?: create(candidate).also { graph = it }
    }

    fun <R> setup(action: (G) -> R): R = try {
        action(get())
    } catch (failure: Exception) {
        recover(failure, action)
    }

    fun <R> recover(failure: Exception, action: (G) -> R): R {
        if (closed || !candidate || !canRetry(failure)) throw failure
        candidate = false
        try {
            clear()
        } catch (cleanup: Throwable) {
            closed = true
            if (cleanup !== failure) failure.addSuppressed(cleanup)
            throw failure
        }
        return try {
            action(get())
        } catch (referenceFailure: Throwable) {
            if (referenceFailure !== failure) referenceFailure.addSuppressed(failure)
            try {
                clear()
            } catch (cleanup: Throwable) {
                closed = true
                if (cleanup !== referenceFailure) referenceFailure.addSuppressed(cleanup)
            }
            throw referenceFailure
        }
    }

    private fun clear() {
        val old = graph
        graph = null
        if (old != null) destroy(old)
    }

    fun release() {
        if (closed) return
        closed = true
        clear()
    }
}

/**
 * All three fused stages are the normal production request. Limits, slot aliasing, RGBA16F
 * targets and FBO completeness are still verified per graph, and any recoverable candidate
 * failure rebuilds the unchanged separate-pass reference for the same model.
 */
internal const val MEDIA3_FSRCNNX_MRT_DEFAULT = true

/** A GLES2 context selects the reference directly; it never builds a candidate that must fail. */
internal fun media3FsrcnnxMrtAdmitted(requested: Boolean, es3: Boolean): Boolean = requested && es3

/** MRT also needs enough fragment samplers for the union of a fused group's inputs. */
internal fun media3FsrcnnxMrtLimitsAllow(
    outputs: Int, samplers: Int, drawBuffers: Int, colorAttachments: Int, textureUnits: Int,
): Boolean = outputs in 2..4 && samplers > 0 && drawBuffers >= outputs &&
    colorAttachments >= outputs && textureUnits >= samplers

internal enum class Media3FsrcnnxFaultPoint { PROGRAM, TARGET, DRAW }

private class Media3FsrcnnxCandidateDrawFailure(cause: Exception) : Exception(cause)
private class Media3FsrcnnxUnsafeGlState(cause: Exception) : Exception(cause)

/** Keep the Media3 output pool outside the replaceable scratch/program graph. */
internal class Media3FsrcnnxShaderProgram(
    passes: List<Media3FsrcnnxPass>,
    targetWidth: Int,
    targetHeight: Int,
    preferRedPrediction: Boolean,
    preferFusedFeatures: Boolean = MEDIA3_FSRCNNX_MRT_DEFAULT,
    preferFusedMapping: Boolean = MEDIA3_FSRCNNX_MRT_DEFAULT,
    preferFusedResidual: Boolean = MEDIA3_FSRCNNX_MRT_DEFAULT,
    auditFault: ((Media3FsrcnnxFaultPoint) -> Unit)? = null,
) : BaseGlShaderProgram(false, /* texturePoolCapacity= */ 1) {
    private val context = EGL14.eglGetCurrentContext()
    private val route = Media3FsrcnnxRoute(
        media3FsrcnnxMrtAdmitted(preferFusedFeatures || preferFusedMapping || preferFusedResidual,
            media3CurrentGlCapabilities().es3),
        { fused -> Media3FsrcnnxGraph(passes, targetWidth, targetHeight, preferRedPrediction,
            fused && preferFusedFeatures, fused && preferFusedMapping, fused && preferFusedResidual,
            if (fused) auditFault else null) },
        Media3FsrcnnxGraph::release,
        ::canRetry,
    )
    private var inputWidth = 0
    private var inputHeight = 0
    private var outputSize: Size? = null
    private val fallbackTargets = Media3FrameTargets()

    // Preserve the original effect contract: shader compilation occurs at construction.
    init { route.setup { Unit } }

    internal val predictionFormat get() = route.current.predictionFormat
    internal val usesFusedFeatures get() = route.current.usesFusedFeatures
    internal val fusedMappingLayers get() = route.current.fusedMappingLayers
    internal val usesFusedResidual get() = route.current.usesFusedResidual

    private fun canRetry(failure: Exception): Boolean {
        if (context == EGL14.EGL_NO_CONTEXT || EGL14.eglGetCurrentContext() != context) return false
        var cause: Throwable? = failure
        repeat(16) {
            val error = cause ?: return true
            if (error.suppressed.isNotEmpty()) return false
            if (error !is IllegalStateException && error !is IllegalArgumentException &&
                error !is VideoFrameProcessingException && error !is GlUtil.GlException &&
                error !is Media3FsrcnnxCandidateDrawFailure) return false
            val message = error.message.orEmpty().lowercase()
            if ("context lost" in message || "context_lost" in message || "0x507" in message ||
                "0x0507" in message || "1287" in message || "0x300e" in message) return false
            cause = error.cause
        }
        return false
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val size = route.setup { it.configure(inputWidth, inputHeight) }
        this.inputWidth = inputWidth
        this.inputHeight = inputHeight
        outputSize = size
        return size
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            route.current.drawFrame(inputTexId, presentationTimeUs)
        } catch (failure: Media3FsrcnnxCandidateDrawFailure) {
            // Only a failed fused scratch pass can enter here. No output has been composed.
            // Rebuilding may change GL bindings: restore both read and draw state before retrying.
            try {
                if (!canRetry(failure)) throw failure
                val expected = checkNotNull(outputSize)
                fallbackTargets.render(true) {
                    externalDraw {
                        route.recover(failure) { reference ->
                            val size = reference.configure(inputWidth, inputHeight)
                            check(size.width == expected.width && size.height == expected.height)
                        }
                    }
                    output()
                }
                route.current.drawFrame(inputTexId, presentationTimeUs)
            } catch (error: Exception) {
                throw VideoFrameProcessingException(error, presentationTimeUs)
            }
        }
    }

    override fun release() {
        try {
            media3ReleaseShaderResources({ super.release() }, { route.release() })
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}

private class Media3FsrcnnxGraph(
    private val passes: List<Media3FsrcnnxPass>,
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val preferRedPrediction: Boolean,
    preferFusedFeatures: Boolean,
    preferFusedMapping: Boolean,
    preferFusedResidual: Boolean,
    private val auditFault: ((Media3FsrcnnxFaultPoint) -> Unit)?,
) {
    private val texturePasses = passes.map { Media3TexturePass(it.bindings, it.save) }
    private val featureCount = if (passes.size == 14) 2 else 4
    private val residualStart = 5 * featureCount
    private val textureSlots = media3TextureSlotPlan(texturePasses,
        if (preferFusedResidual) residualStart until residualStart + featureCount else null)
    private val inputSlots = media3TextureInputSlots(texturePasses, textureSlots, "LUMA")
    private val samplerNames = passes.map { pass -> pass.bindings.map { "u" + it } }
    private val shaderResources = Media3ShaderResources()
    private val vertices = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())
    private class FusedGroup(val start: Int, val count: Int, val program: Media3GraphPass, val inputs: IntArray) {
        var fbo = 0
    }

    private val fusedGroups: Map<Int, FusedGroup> = shaderResources.build {
        val limits = IntArray(3)
        if (preferFusedFeatures || preferFusedMapping || preferFusedResidual) {
            check(media3CurrentGlCapabilities().es3) { "FSRCNNX MRT needs GLES3" }
            GLES20.glGetIntegerv(GLES30.GL_MAX_DRAW_BUFFERS, limits, 0)
            GLES20.glGetIntegerv(GLES30.GL_MAX_COLOR_ATTACHMENTS, limits, 1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_IMAGE_UNITS, limits, 2)
            GlUtil.checkGlError()
        }
        val groups = linkedMapOf<Int, FusedGroup>()
        fun add(start: Int, candidate: Pair<Int, String>) {
            val (count, fragment) = candidate
            val bindings = linkedMapOf<String, Int>()
            for (index in start until start + count) {
                for (unit in samplerNames[index].indices) {
                    val name = samplerNames[index][unit]
                    val slot = inputSlots[index][unit]
                    val old = bindings.putIfAbsent(name, slot)
                    check(old == null || old == slot)
                }
            }
            val inputs = bindings.values.toIntArray()
            check(media3FsrcnnxMrtLimitsAllow(count, inputs.size, limits[0], limits[1], limits[2])) {
                "FSRCNNX MRT exceeds draw-buffer, attachment or fragment-sampler limits"
            }
            val outputs = IntArray(count) { textureSlots.slotByPass[start + it] }
            check(outputs.distinct().size == count && outputs.all { it >= 0 && it !in inputs })
            val program = Media3GraphPass.create(this, vertices, fragment, bindings.keys.toList(),
                BooleanArray(inputs.size) { inputs[it] < 0 }, vertex = NNEDI3_VERTEX_ES3,
                sizeName = "uInputSize")
            groups[start] = FusedGroup(start, count, program, inputs)
            auditFault?.invoke(Media3FsrcnnxFaultPoint.PROGRAM)
        }
        if (preferFusedFeatures) add(0, requireNotNull(media3FsrcnnxFusedFeatures(passes)))
        if (preferFusedMapping) {
            val count = if (passes.size == 14) 2 else 4
            for (layer in 1..4) add(layer * count, requireNotNull(media3FsrcnnxFusedMapping(passes, layer)))
        }
        if (preferFusedResidual) add(residualStart, requireNotNull(media3FsrcnnxFusedResidual(passes)))
        groups
    }
    // Resolve group starts once; no boxed map lookup in the per-frame pass loop.
    private val fusedByPass = arrayOfNulls<FusedGroup>(passes.size).also { lookup ->
        for (group in fusedGroups.values) lookup[group.start] = group
    }
    private val groupedPasses = BooleanArray(passes.size).also { covered ->
        for (group in fusedGroups.values) for (index in group.start until group.start + group.count) {
            covered[index] = true
        }
    }
    internal val usesFusedFeatures: Boolean get() = fusedGroups[0]?.fbo?.let { it != 0 } == true
    internal val fusedMappingLayers: Int get() = fusedGroups.values.count { it.start in 1 until residualStart && it.fbo != 0 }
    internal val usesFusedResidual: Boolean get() = fusedGroups[residualStart]?.fbo?.let { it != 0 } == true
    private val programs: List<Media3GraphPass?> = shaderResources.build {
        passes.mapIndexed { index, pass ->
            if (groupedPasses[index]) null else Media3GraphPass.create(this, vertices, media3FsrcnnxFragment(pass), samplerNames[index],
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

    fun configure(inputWidth: Int, inputHeight: Int): Size {
        // The entire graph overwrites its scratch targets on every frame.
        // A successful same-size configuration already owns all needed targets.
        if (width == inputWidth && height == inputHeight &&
            prediction != null && targets.size == textureSlots.slotCount) {
            return Size(fittedWidth, fittedHeight)
        }
        try {
            releaseTargets()
        } catch (failure: Exception) {
            // A failed retirement is not a safe condition for rebuilding the graph.
            throw Media3FsrcnnxUnsafeGlState(failure)
        }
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
            for (group in fusedGroups.values) {
                val slots = IntArray(group.count) { textureSlots.slotByPass[group.start + it] }
                check(slots.all { targets[it].format == Media3IntermediateFormat.RGBA16F })
                group.fbo = owner.acquire({
                    media3FsrcnnxFeatureFbo(IntArray(group.count) { targets[slots[it]].texture })
                }, GlUtil::deleteFbo)
                auditFault?.invoke(Media3FsrcnnxFaultPoint.TARGET)
            }
            fun configurePass(index: Int, program: Media3GraphPass) {
                program.configure(width, height)
                for (unit in inputSlots[index].indices) {
                    val slot = inputSlots[index][unit]
                    if (slot >= 0) program.setTexture(unit, targets[slot].texture)
                }
            }
            for (group in fusedGroups.values) {
                group.program.configure(width, height)
                for (unit in group.inputs.indices) {
                    val slot = group.inputs[unit]
                    if (slot >= 0) group.program.setTexture(unit, targets[slot].texture)
                }
            }
            for (index in programs.indices) programs[index]?.let { configurePass(index, it) }
            compose.configure(width, height)
            compose.setTexture(1, checkNotNull(prediction).texture)
        } catch (t: Throwable) {
            media3ShaderRollback(t) { releaseTargets() }
            throw t
        }
        return Size(fittedWidth, fittedHeight)
    }

    fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            frameTargets.render(es3) {
                media3LinearFilter(inputTexId)
                for (index in programs.indices) {
                    val group = fusedByPass[index]
                    if (group != null) {
                        try {
                            focus(group.fbo, width, height)
                            group.program.draw(inputTexId)
                            auditFault?.invoke(Media3FsrcnnxFaultPoint.DRAW)
                        } catch (failure: Exception) {
                            throw Media3FsrcnnxCandidateDrawFailure(failure)
                        }
                        continue
                    }
                    val program = programs[index] ?: continue
                    val last = index == passes.lastIndex
                    val out = if (last) checkNotNull(prediction) else targets[textureSlots.slotByPass[index]]
                    focus(out.fbo, if (last) width * 2 else width, if (last) height * 2 else height)
                    program.draw(inputTexId)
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
        for (group in fusedGroups.values) group.fbo = 0
        old?.release()
    }

    fun release() {
        try {
            media3ReleaseShaderResources({ releaseTargets() }, { shaderResources.release() })
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}

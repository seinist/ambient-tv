@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.ambient.tv.ui.player.backend.MPV_IMAGE_SHADERS
import com.ambient.tv.ui.player.backend.artCnnGlesSource
import kotlin.math.ceil

/**
 * ArtCNN/CuNNy are GLSL compute networks, not fragment shaders. This engine preserves each
 * bundled MPV compute pass and its learned coefficients, translating only libplacebo //!HOOK
 * descriptors into GLES 3.1 shader bindings. The fp16 *render targets* preserve signed output;
 * arithmetic uses fp32, avoiding the Vulkan-only float16 arithmetic extension.
 */
internal val MEDIA3_ARTCNN_SCALERS = setOf(
    "artcnn16", "artcnn32", "artcnn16_ds", "artcnn16_dn", "artcnn32_ds", "artcnn32_dn",
)
internal val MEDIA3_CUNNY_SCALERS = setOf(
    "cunny_fast_ds", "cunny_faster_ds", "cunny_fast_soft",
    "cunny_faster_soft", "cunny_veryfast_soft",
)
internal val MEDIA3_CUNNY_QUANTIZED_SCALERS = setOf(
    "cunny_fast_soft_q", "cunny_faster_soft_q", "cunny_veryfast_soft_q",
)
/**
 * Quantized CuNNy 8-bit weights: emulate signed dp4a on GLES 3.1 integer operations;
 * this retains the packed coefficients without requiring Vulkan SPIR-V extensions.
 * It is slower than native dp4a and receives the strictest frame budget.
 */
internal val MEDIA3_NEURAL_COMPUTE_SCALERS =
    MEDIA3_ARTCNN_SCALERS + MEDIA3_CUNNY_SCALERS + MEDIA3_CUNNY_QUANTIZED_SCALERS

internal data class Media3ComputePass(
    val description: String,
    val bindings: List<String>,
    val save: String?,
    val tileWidth: Int,
    val tileHeight: Int,
    val localWidth: Int,
    val localHeight: Int,
    val widthMultiplier: Int,
    val heightMultiplier: Int,
    val source: String,
)

private fun media3ComputeDimension(meta: String?, axis: String): Int? {
    if (meta == null) return 1
    val m = Regex("""LUMA\.""" + axis + """(?:\s+(\d+(?:\.0+)?)\s+\*)?""")
        .matchEntire(meta.trim()) ?: return null
    return m.groupValues[1].takeIf(String::isNotBlank)?.toDoubleOrNull()?.toInt() ?: 1
}

/** Accept known, unquantized MPV compute shaders only. Unknown hooks fail closed. */
internal fun media3ComputePasses(key: String, text: String): List<Media3ComputePass>? {
    if (key !in MEDIA3_NEURAL_COMPUTE_SCALERS) return null
    if (key !in MEDIA3_CUNNY_QUANTIZED_SCALERS &&
        ("GL_EXT_spirv_intrinsics" in text || "dp4a(" in text)) return null
    if (key in MEDIA3_CUNNY_QUANTIZED_SCALERS &&
        ("GL_EXT_spirv_intrinsics" !in text || "spirv_instruction" !in text)) return null
    val expectedCount = if (key in MEDIA3_ARTCNN_SCALERS) 8 else 4
    val marks = Regex("(?m)^//!DESC ").findAll(text).map { it.range.first }.toList()
    if (marks.size != expectedCount) return null
    val known = mutableSetOf("LUMA")
    val parsed = mutableListOf<Media3ComputePass>()
    marks.forEachIndexed { index, at ->
        val lines = text.substring(at, marks.getOrNull(index + 1) ?: text.length).lines()
        val description = lines.firstOrNull()?.removePrefix("//!DESC ")?.trim() ?: return null
        val compute = lines.firstOrNull { it.startsWith("//!COMPUTE ") }
            ?.removePrefix("//!COMPUTE ")?.trim()?.split(Regex("\\s+"))
            ?.mapNotNull(String::toIntOrNull) ?: return null
        if (compute.size != 4 || compute.any { it <= 0 } ||
            compute[2].toLong() * compute[3] > 1024) return null
        val binds = lines.filter { it.startsWith("//!BIND ") }
            .map { it.removePrefix("//!BIND ").trim() }
        val saves = lines.filter { it.startsWith("//!SAVE ") }
            .map { it.removePrefix("//!SAVE ").trim() }
        val out = saves.singleOrNull()
        val last = index == marks.lastIndex
        if (!lines.any { it == "//!HOOK LUMA" } || binds.isEmpty() ||
            binds.distinct().size != binds.size || binds.any { it !in known } ||
            (last && out != null) || (!last && out == null) ||
            (out != null && (out in known || out in binds))) return null
        val w = media3ComputeDimension(
            lines.firstOrNull { it.startsWith("//!WIDTH ") }?.removePrefix("//!WIDTH "),
            "w") ?: return null
        val h = media3ComputeDimension(
            lines.firstOrNull { it.startsWith("//!HEIGHT ") }?.removePrefix("//!HEIGHT "),
            "h") ?: return null
        if (w !in 1..4 || h !in 1..2) return null
        val body = lines.filterNot { it.startsWith("//!") }.joinToString("\n").trim()
        if (!body.contains("void hook()") || "#version" in body) return null
        parsed += Media3ComputePass(description, binds, out,
            compute[0], compute[1], compute[2], compute[3], w, h, body)
        out?.let(known::add)
    }
    if (parsed.first().bindings != listOf("LUMA") ||
        !parsed.last().bindings.any { it != "LUMA" }) return null
    return parsed
}

/** Original source body is preserved, except for the float16 extension's fp32 fallback. */
internal fun media3ComputeShader(pass: Media3ComputePass): String = buildString {
    append("#version 310 es\nprecision highp float;\nprecision highp int;\n")
    append("layout(local_size_x = ").append(pass.localWidth)
        .append(", local_size_y = ").append(pass.localHeight)
        .append(", local_size_z = 1) in;\n")
    append("layout(rgba16f, binding = 0) writeonly uniform highp image2D out_image;\n")
    append("uniform highp vec2 uOutputSize;\n")
    pass.bindings.forEach { name ->
        append("uniform highp sampler2D u").append(name).append(";\n")
        append("uniform highp vec2 uSize_").append(name).append(";\n")
        append("#define ").append(name).append("_raw u").append(name).append("\n")
        append("#define ").append(name).append("_mul 1.0\n")
        append("#define ").append(name).append("_size uSize_").append(name).append("\n")
        append("#define ").append(name).append("_pt (1.0 / uSize_").append(name).append(")\n")
        append("#define ").append(name).append("_pos ((vec2(gl_GlobalInvocationID.xy) + vec2(0.5)) / uOutputSize)\n")
        append("#define ").append(name).append("_tex(uv) texture(u").append(name).append(", (uv))\n")
        append("#define ").append(name).append("_texOff(offset) texture(u")
            .append(name).append(", ").append(name)
            .append("_pos + (offset) / uSize_").append(name).append(")\n")
    }
    // The packed weights are already float literals. Use fp32 arithmetic even if the
    // device exposes float16, so the same source compiles on normal GLES3.1 hardware.
    val source = if (pass.description.startsWith("ArtCNN")) artCnnGlesSource(pass.source) else pass.source
    val fragment = source.replace(
        Regex("""(?s)#extension GL_EXT_shader_explicit_arithmetic_types_float16\s*:\s*enable\s*#ifdef GL_EXT_shader_explicit_arithmetic_types_float16.*?#endif"""),
        "#define V4 vec4\n#define M4 mat4\n#define F float",
    )
    append(if ("GL_EXT_spirv_intrinsics" in fragment) media3CuNnyDotProductFallback(fragment) else fragment)
    append("\nvoid main() { hook(); }\n")
}

/**
 * SPIR-V's OpSDot packed 4x8-bit signed integer dot-product is exactly the sum of four
 * signed byte multiplications. GLES 3.1 bitwise integer operations can reproduce it,
 * but without hardware dp4a acceleration. Never reinterpret the stored model weights.
 */
internal fun media3CuNnyDotProductFallback(body: String): String {
    val directive = "#extension GL_EXT_spirv_intrinsics : require"
    val instruction = Regex(
        """(?s)spirv_instruction\s*\(extensions = \["SPV_KHR_integer_dot_product"\],\s*capabilities = \[6019, 6018\], id = 4450\)\s*int dp4\(int a, int b, spirv_literal int fmt\);"""
    )
    if (directive !in body || !instruction.containsMatchIn(body))
        throw IllegalArgumentException("Unknown CuNNy packed dot product encoding")
    val fallback = """
int cunnySignedByte(int packedValue, int shift) {
    int v = (packedValue >> shift) & 255;
    return v >= 128 ? v - 256 : v;
}
int dp4(int a, int b, int fmt) {
    int result = 0;
    for (int i = 0; i < 4; i++) {
        int shift = i * 8;
        result += cunnySignedByte(a, shift) * cunnySignedByte(b, shift);
    }
    return result;
}
"""
    return body.replace(directive, "").replace(instruction, fallback)
}

/** Heavy compute is disabled by default on unsupported GPUs and above a strict pixel budget. */
internal fun media3NeuralComputeBudgetAllows(
    key: String, width: Int, height: Int, targetWidth: Int, targetHeight: Int, fps: Float,
): Boolean {
    if (key !in MEDIA3_NEURAL_COMPUTE_SCALERS ||
        width <= 0 || height <= 0 || targetWidth <= 0 || targetHeight <= 0) return false
    val (fitW, fitH) = media3FitSize(width, height, targetWidth, targetHeight)
    val enlargement = minOf(fitW.toDouble() / width, fitH.toDouble() / height)
    if (enlargement <= 1.3 || enlargement > 2.0) return false
    val rate = fps.takeIf { it.isFinite() && it > 0f } ?: 30f
    val maxPixels = when {
        key in MEDIA3_CUNNY_QUANTIZED_SCALERS -> 160L * 90L
        key.startsWith("artcnn32") -> 160L * 90L
        key.startsWith("artcnn16") -> 256L * 144L
        key.contains("veryfast") -> 640L * 360L
        key.contains("faster") -> 480L * 270L
        else -> 400L * 225L
    }
    return width.toLong() * height * rate <= maxPixels * 24L
}

internal class Media3NeuralComputeEffect(
    private val key: String,
    private val targetWidth: Int,
    private val targetHeight: Int,
) : GlEffect {
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        media3FitSize(inputWidth, inputHeight, targetWidth, targetHeight) ==
            (inputWidth to inputHeight)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        if (useHdr) throw VideoFrameProcessingException("Neural compute requires SDR input")
        val version = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
        if (!version.contains("OpenGL ES 3.1") && !version.contains("OpenGL ES 3.2"))
            throw VideoFrameProcessingException("ArtCNN/CuNNy require GLES 3.1 compute")
        media3RequireFragmentHighp("Neural compute")
        val res = MPV_IMAGE_SHADERS[key]?.resourceId
            ?: throw VideoFrameProcessingException("Missing compute shader model " + key)
        val source = context.resources.openRawResource(res)
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val passes = media3ComputePasses(key, source)
            ?: throw VideoFrameProcessingException("Unsupported MPV compute model " + key)
        return Media3NeuralComputeProgram(passes, targetWidth, targetHeight)
    }
}

/** Uniform locations belong to a linked program and remain valid until it is deleted. */
internal class Media3ComputeUniformLocations(bindings: List<String>, find: (String) -> Int) {
    val samplers = IntArray(bindings.size) { find("u" + bindings[it]) }
    val inputSizes = IntArray(bindings.size) { find("uSize_" + bindings[it]) }
    val outputSize = find("uOutputSize")
}

/** Texture IDs and dimensions are fixed until the program is configured again. */
internal data class Media3ComputeTexture(val texture: Int, val width: Int, val height: Int)

internal class Media3ComputeDispatch(
    val inputs: Array<Media3ComputeTexture>,
    val output: Media3ComputeTexture,
    val groupsX: Int,
    val groupsY: Int,
    // Texture bindings are context state, not program state. Only the units
    // whose texture differs from the preceding dispatch need a new bind.
    val bindUnits: IntArray,
)

/** Resolve the model's names and dispatch geometry once for the newly allocated targets. */
internal fun media3ComputeDispatches(
    passes: List<Media3ComputePass>,
    textures: Map<String, Media3ComputeTexture>,
    finalImage: Media3ComputeTexture,
): Array<Media3ComputeDispatch> {
    // Start unknown for every frame: prepareLuma and other Media3 effects may
    // have changed any binding since the previous frame. This plan is valid
    // only inside the uninterrupted compute loop.
    val bound = IntArray(passes.maxOfOrNull { it.bindings.size } ?: 0) { -1 }
    return passes.map { pass ->
        val output = pass.save?.let(textures::getValue) ?: finalImage
        val inputs = pass.bindings.map(textures::getValue).toTypedArray()
        val bindUnits = inputs.indices.filter { unit ->
            val texture = inputs[unit].texture
            val changed = bound[unit] != texture
            bound[unit] = texture
            changed
        }.toIntArray()
        Media3ComputeDispatch(
            inputs, output,
            ceil(output.width.toDouble() / pass.tileWidth).toInt(),
            ceil(output.height.toDouble() / pass.tileHeight).toInt(),
            bindUnits,
        )
    }.toTypedArray()
}

/** A physical RGBA16F slot has one immutable size for the entire configuration. */
internal class Media3NeuralTargetPlan(val slotByPass: IntArray, val slotSizes: List<Pair<Int, Int>>)

/**
 * The admitted compute models have unique named outputs and no cross-frame feedback.
 * Reuse the shared lifetime planner separately for each extent; keep all consumers
 * (including the final pass and consumers at other extents) in every projection.
 * LUMA and the final prediction have separate storage.
 */
internal fun media3NeuralTargetPlan(passes: List<Media3ComputePass>): Media3NeuralTargetPlan {
    val slots = IntArray(passes.size) { -1 }
    val sizes = mutableListOf<Pair<Int, Int>>()
    val extents = passes.filter { it.save != null }
        .map { it.widthMultiplier to it.heightMultiplier }.distinct()
    for (extent in extents) {
        val plan = media3TextureSlotPlan(passes.map { pass ->
            Media3TexturePass(pass.bindings, pass.save.takeIf {
                (pass.widthMultiplier to pass.heightMultiplier) == extent
            })
        })
        val offset = sizes.size
        for (i in slots.indices) {
            if (plan.slotByPass[i] >= 0) slots[i] = offset + plan.slotByPass[i]
        }
        repeat(plan.slotCount) { sizes += extent }
    }
    return Media3NeuralTargetPlan(slots, sizes)
}

/** Compute outputs are storage images and samplers, never framebuffer attachments. */
private class Media3NeuralStorage private constructor(val texture: Int) {
    fun release() = GlUtil.deleteTexture(texture)

    companion object {
        fun create(width: Int, height: Int): Media3NeuralStorage {
            val names = IntArray(1)
            GLES20.glGenTextures(1, names, 0)
            val texture = names[0]
            try {
                GlUtil.checkGlError()
                if (texture == 0) throw VideoFrameProcessingException("Neural storage texture allocation failed")
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES30.glTexStorage2D(GLES20.GL_TEXTURE_2D, 1, GLES30.GL_RGBA16F, width, height)
                GlUtil.checkGlError()
                return Media3NeuralStorage(texture)
            } catch (failure: Throwable) {
                if (texture != 0) {
                    try {
                        GlUtil.deleteTexture(texture)
                    } catch (cleanup: Throwable) {
                        if (cleanup !== failure) failure.addSuppressed(cleanup)
                    }
                }
                throw failure
            }
        }
    }
}

private class Media3LinkedComputeProgram(val id: Int, val uniforms: Media3ComputeUniformLocations)

private class Media3NeuralPrograms(
    val compute: Array<Media3LinkedComputeProgram>,
    val prepareLuma: GlProgram,
    val combineLuma: GlProgram,
)

/** Roll back only handles acquired by this construction, preserving the original failure. */
private inline fun neuralRollback(failure: Throwable, cleanup: () -> Unit) {
    try {
        cleanup()
    } catch (cleanupFailure: Throwable) {
        if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
    }
}

/** Keep the first failure, while attempting each independently owned GL deletion. */
private class Media3NeuralCleanup {
    private var failure: Throwable? = null
    fun run(action: () -> Unit) {
        try {
            action()
        } catch (t: Throwable) {
            val primary = failure
            if (primary == null) failure = t
            else if (primary !== t) primary.addSuppressed(t)
        }
    }
    fun finish() { failure?.let { throw it } }
}

private fun createNeuralPrograms(passes: List<Media3ComputePass>): Media3NeuralPrograms {
    // Allocate bookkeeping before acquiring any GL object. Record each linked ID
    // before querying uniforms, which can fail independently of compilation.
    val acquired = IntArray(passes.size)
    var prepare: GlProgram? = null
    var combine: GlProgram? = null
    try {
        val compute = Array(passes.size) { index ->
            val pass = passes[index]
            val id = compileCompute(media3ComputeShader(pass))
            acquired[index] = id
            Media3LinkedComputeProgram(id, Media3ComputeUniformLocations(pass.bindings) { name ->
                GLES20.glGetUniformLocation(id, name)
            }).also { GlUtil.checkGlError() }
        }
        prepare = media3GlProgram(
            """#version 100
precision highp float;
varying vec2 vTexSamplingCoord;
uniform sampler2D uRgb;
void main() {
    vec3 linear = texture2D(uRgb, vTexSamplingCoord).rgb;
    vec3 encoded = pow(clamp(linear, 0.0, 1.0), vec3(1.0 / 2.2));
    float y = dot(encoded, vec3(0.2126, 0.7152, 0.0722));
    gl_FragColor = vec4(y, 0.0, 0.0, 1.0);
}"""
        )
        combine = media3GlProgram(
            """#version 100
precision highp float;
varying vec2 vTexSamplingCoord;
uniform sampler2D uRgb;
uniform sampler2D uPrediction;
void main() {
    vec3 linear = texture2D(uRgb, vTexSamplingCoord).rgb;
    vec3 encoded = pow(clamp(linear, 0.0, 1.0), vec3(1.0 / 2.2));
    float originalY = dot(encoded, vec3(0.2126, 0.7152, 0.0722));
    float enhancedY = texture2D(uPrediction, vTexSamplingCoord).r;
    vec3 corrected = clamp(encoded + vec3(enhancedY - originalY), 0.0, 1.0);
    gl_FragColor = vec4(pow(corrected, vec3(2.2)), 1.0);
}"""
        )
        return Media3NeuralPrograms(compute, prepare, combine)
    } catch (failure: Throwable) {
        combine?.let { neuralRollback(failure) { it.delete() } }
        prepare?.let { neuralRollback(failure) { it.delete() } }
        for (index in acquired.indices.reversed()) {
            val id = acquired[index]
            if (id != 0) neuralRollback(failure) { GLES31.glDeleteProgram(id) }
        }
        throw failure
    }
}

private class Media3NeuralComputeProgram(
    private val passes: List<Media3ComputePass>,
    private val targetWidth: Int,
    private val targetHeight: Int,
) : BaseGlShaderProgram(false, /* texturePoolCapacity= */ 1) {
    private val programs = createNeuralPrograms(passes)
    private val compute = programs.compute
    private val prepareLuma = programs.prepareLuma
    private val combineLuma = programs.combineLuma
    private val targetPlan = media3NeuralTargetPlan(passes)
    private val targets = mutableListOf<Media3NeuralStorage>()
    private var dispatches = emptyArray<Media3ComputeDispatch>()
    private var width = 1
    private var height = 1
    private var luma: Media3Intermediate? = null
    private var finalImage: Media3NeuralStorage? = null
    // BaseGlShaderProgram invokes the GL lifecycle on its processing thread.
    private val framebufferState = IntArray(1)
    private val viewportState = IntArray(4)

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        // A linked shader program owns one GL context. Media3 recreates the
        // program on context replacement; repeated configuration of this
        // instance with the same geometry needs no new immutable textures.
        if (dispatches.isNotEmpty() && width == inputWidth && height == inputHeight) {
            val (outW, outH) = media3FitSize(width, height, targetWidth, targetHeight)
            return Size(outW, outH)
        }
        clearBuffers()
        width = inputWidth
        height = inputHeight
        val maxSize = media3MaxTextureSize()
        val units = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_IMAGE_UNITS, it, 0) }[0]
        val invocations = IntArray(1).also {
            GLES20.glGetIntegerv(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS, it, 0)
        }[0]
        if (passes.any { it.localWidth * it.localHeight > invocations || it.bindings.size > units } ||
            passes.any { width.toLong() * it.widthMultiplier > maxSize ||
                height.toLong() * it.heightMultiplier > maxSize })
            throw VideoFrameProcessingException("Insufficient neural compute GPU limits")
        try {
            val textures = mutableMapOf<String, Media3ComputeTexture>()
            val lumaTarget = media3SsimIntermediate(width, height)
            luma = lumaTarget
            textures["LUMA"] = Media3ComputeTexture(lumaTarget.texture, width, height)
            // The existing image-access + texture-fetch barrier after each
            // dispatch orders all previous readers/writers before the next
            // dispatch overwrites a dead slot. No pass aliases its own inputs.
            for ((w, h) in targetPlan.slotSizes) {
                targets += Media3NeuralStorage.create(width * w, height * h)
            }
            passes.forEachIndexed { index, pass ->
                pass.save?.let { name ->
                    val target = targets[targetPlan.slotByPass[index]]
                    textures[name] = Media3ComputeTexture(target.texture,
                        width * pass.widthMultiplier, height * pass.heightMultiplier)
                }
            }
            val last = passes.last()
            val finalWidth = width * last.widthMultiplier
            val finalHeight = height * last.heightMultiplier
            val prediction = Media3NeuralStorage.create(finalWidth, finalHeight)
            finalImage = prediction
            val configured = media3ComputeDispatches(passes, textures,
                Media3ComputeTexture(prediction.texture, finalWidth, finalHeight))
            configureUniforms(configured)
            dispatches = configured
        } catch (t: Throwable) { neuralRollback(t) { clearBuffers() }; throw t }
        val (outW, outH) = media3FitSize(width, height, targetWidth, targetHeight)
        return Size(outW, outH)
    }

    /** Sampler units and sizes are program state; other programs cannot overwrite them. */
    private fun configureUniforms(configured: Array<Media3ComputeDispatch>) {
        val previousProgram = IntArray(1).also {
            GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, it, 0)
        }[0]
        try {
            for (i in configured.indices) {
                val program = compute[i]
                val dispatch = configured[i]
                GLES31.glUseProgram(program.id)
                for (unit in dispatch.inputs.indices) {
                    val input = dispatch.inputs[unit]
                    // A location of -1 is an optimized-out uniform; GLES ignores its upload.
                    GLES20.glUniform1i(program.uniforms.samplers[unit], unit)
                    GLES20.glUniform2f(program.uniforms.inputSizes[unit],
                        input.width.toFloat(), input.height.toFloat())
                }
                GLES20.glUniform2f(program.uniforms.outputSize,
                    dispatch.output.width.toFloat(), dispatch.output.height.toFloat())
            }
            GlUtil.checkGlError()
        } finally {
            GLES31.glUseProgram(previousProgram)
        }
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, framebufferState, 0)
        val framebuffer = framebufferState[0]
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewportState, 0)
        val viewport = viewportState
        try {
            val lumaTarget = checkNotNull(luma)
            val prediction = checkNotNull(finalImage)
            GlUtil.focusFramebufferUsingCurrentContext(lumaTarget.fbo, width, height)
            prepareLuma.use()
            prepareLuma.setSamplerTexIdUniform("uRgb", inputTexId, 0)
            media3DrawQuad(prepareLuma)
            var activeUnit = -1
            for (i in dispatches.indices) {
                val dispatch = dispatches[i]
                GLES31.glUseProgram(compute[i].id)
                for (unit in dispatch.bindUnits) {
                    if (activeUnit != unit) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
                        activeUnit = unit
                    }
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dispatch.inputs[unit].texture)
                }
                GLES31.glBindImageTexture(0, dispatch.output.texture, 0, false, 0,
                    GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
                GLES31.glDispatchCompute(dispatch.groupsX, dispatch.groupsY, 1)
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                    GLES31.GL_TEXTURE_FETCH_BARRIER_BIT)
                GlUtil.checkGlError()
            }
            // Preserve the previous loop's final active texture unit for the
            // following fragment pass, even when its last bind was redundant.
            val lastUnit = dispatches.lastOrNull()?.inputs?.lastIndex ?: -1
            if (lastUnit >= 0 && activeUnit != lastUnit) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + lastUnit)
            }
            GlUtil.focusFramebufferUsingCurrentContext(framebuffer, viewport[2], viewport[3])
            media3LinearFilter(prediction.texture)
            combineLuma.use()
            combineLuma.setSamplerTexIdUniform("uRgb", inputTexId, 0)
            combineLuma.setSamplerTexIdUniform("uPrediction", prediction.texture, 1)
            media3DrawQuad(combineLuma)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        } finally {
            GLES31.glUseProgram(0)
            GlUtil.focusFramebufferUsingCurrentContext(framebuffer, viewport[2], viewport[3])
        }
    }

    // Continue independent destruction even when a GL call reports an error.
    // Detach ownership before disposal: a failed delete may already have
    // consumed the name and a subsequent allocation could reuse that name.
    private fun clearBuffers() {
        dispatches = emptyArray()
        val oldLuma = luma
        val oldFinal = finalImage
        luma = null
        finalImage = null
        val cleanup = Media3NeuralCleanup()
        oldLuma?.let {
            cleanup.run { GlUtil.deleteFbo(it.fbo) }
            cleanup.run { GlUtil.deleteTexture(it.texture) }
        }
        targets.forEach { target -> cleanup.run { target.release() } }
        targets.clear()
        oldFinal?.let { cleanup.run { it.release() } }
        cleanup.finish()
    }

    override fun release() {
        val cleanup = Media3NeuralCleanup()
        cleanup.run { super.release() }
        cleanup.run { clearBuffers() }
        compute.forEach { program -> cleanup.run { GLES31.glDeleteProgram(program.id) } }
        cleanup.run { prepareLuma.delete() }
        cleanup.run { combineLuma.delete() }
        try {
            cleanup.finish()
        } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
    }
}

private fun compileCompute(source: String): Int {
    var shader = 0
    var program = 0
    try {
        shader = GLES31.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        GlUtil.checkGlError()
        if (shader == 0) throw VideoFrameProcessingException("Compute shader allocation failed")
        GLES31.glShaderSource(shader, source)
        GLES31.glCompileShader(shader)
        val ok = IntArray(1)
        GLES31.glGetShaderiv(shader, GLES31.GL_COMPILE_STATUS, ok, 0)
        GlUtil.checkGlError()
        if (ok[0] == 0) {
            val info = GLES31.glGetShaderInfoLog(shader).take(1200)
            throw VideoFrameProcessingException("Neural compute compile failed: " + info)
        }
        program = GLES31.glCreateProgram()
        GlUtil.checkGlError()
        if (program == 0) throw VideoFrameProcessingException("Compute program allocation failed")
        GLES31.glAttachShader(program, shader)
        GLES31.glLinkProgram(program)
        GLES31.glGetProgramiv(program, GLES31.GL_LINK_STATUS, ok, 0)
        GlUtil.checkGlError()
        if (ok[0] == 0) {
            val info = GLES31.glGetProgramInfoLog(program).take(1200)
            throw VideoFrameProcessingException("Neural compute link failed: " + info)
        }
        // Deleting an attached shader marks it for deletion; the linked program
        // keeps it alive until the program is deleted, as before.
        GLES31.glDeleteShader(shader)
        shader = 0
        GlUtil.checkGlError()
        return program
    } catch (failure: Throwable) {
        if (program != 0) neuralRollback(failure) { GLES31.glDeleteProgram(program) }
        if (shader != 0) neuralRollback(failure) { GLES31.glDeleteShader(shader) }
        throw failure
    }
}

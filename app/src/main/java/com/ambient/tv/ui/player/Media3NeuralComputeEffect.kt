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
    val sharedMemoryBytes: Long = 0L,
)

private val MEDIA3_COMPUTE_WIDTH = Regex("""LUMA\.w(?:\s+(\d+(?:\.0+)?)\s+\*)?""")
private val MEDIA3_COMPUTE_HEIGHT = Regex("""LUMA\.h(?:\s+(\d+(?:\.0+)?)\s+\*)?""")
private val MEDIA3_COMPUTE_MARKER = Regex("(?m)^//!DESC ")
private val MEDIA3_COMPUTE_WHITESPACE = Regex("\\s+")

private fun media3ComputeDimension(meta: String?, pattern: Regex): Int? {
    if (meta == null) return 1
    val m = pattern.matchEntire(meta.trim()) ?: return null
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
    val marks = MEDIA3_COMPUTE_MARKER.findAll(text).map { it.range.first }.toList()
    if (marks.size != expectedCount) return null
    val known = mutableSetOf("LUMA")
    val parsed = mutableListOf<Media3ComputePass>()
    marks.forEachIndexed { index, at ->
        val block = media3HookBlock(text, at, marks.getOrNull(index + 1) ?: text.length,
            readComputeMetadata = true)
        val metadata = checkNotNull(block.computeMetadata)
        val description = block.firstLine.removePrefix("//!DESC ").trim()
        val compute = metadata.compute?.trim()?.split(MEDIA3_COMPUTE_WHITESPACE)
            ?.mapNotNull(String::toIntOrNull) ?: return null
        if (compute.size != 4 || compute.any { it <= 0 } ||
            compute[2].toLong() * compute[3] > 1024) return null
        val binds = block.bindings
        val saves = block.saves
        val out = saves.singleOrNull()
        val last = index == marks.lastIndex
        if (!metadata.hasLumaHook || binds.isEmpty() ||
            binds.distinct().size != binds.size || binds.any { it !in known } ||
            (last && out != null) || (!last && out == null) ||
            (out != null && (out in known || out in binds))) return null
        val w = media3ComputeDimension(metadata.width, MEDIA3_COMPUTE_WIDTH) ?: return null
        val h = media3ComputeDimension(metadata.height, MEDIA3_COMPUTE_HEIGHT) ?: return null
        if (w !in 1..4 || h !in 1..2) return null
        val body = block.body
        if (!body.contains("void hook()") || "#version" in body) return null
        parsed += Media3ComputePass(description, binds, out,
            compute[0], compute[1], compute[2], compute[3], w, h, body)
        out?.let(known::add)
    }
    if (parsed.first().bindings != listOf("LUMA") ||
        !parsed.last().bindings.any { it != "LUMA" }) return null
    return parsed
}

/** Decode exactly the signed little-endian lanes of SPIR-V's packed SDot operand. */
internal fun media3CuNnySignedWeight(packed: UInt): List<Int> =
    List(4) { lane -> ((packed shr (lane * 8)) and 255u).toByte().toInt() }

/** Recognize every call of the pinned D macro before changing any of them.
 * Keep the original accumulation order; unpack the dynamic activation once for four
 * output channels and express each constant coefficient directly as a signed literal.
 */
internal fun media3CuNnySharedDotSource(body: String): String? {
    val macro = "#define D(r, s, a, b, c, d) r + ivec4(dp4(s, a, 0), dp4(s, b, 0), dp4(s, c, 0), dp4(s, d, 0))"
    if (body.lineSequence().count { it == macro } != 1) return null
    val withoutMacro = body.replace(macro, "")
    val call = Regex("""(?m)^([ \t]*)(r\d+) = D\((r\d+), (s\d+_\d+_\d+), (0x[0-9A-Fa-f]{8}), (0x[0-9A-Fa-f]{8}), (0x[0-9A-Fa-f]{8}), (0x[0-9A-Fa-f]{8})\);$""")
    val matches = call.findAll(withoutMacro).toList()
    if (matches.isEmpty() || matches.size != Regex("""\bD\(""").findAll(withoutMacro).count() ||
        matches.any { it.groupValues[2] != it.groupValues[3] }) return null
    val functions = """
ivec4 cunnyUnpackSigned(int packedValue) {
    return ivec4(bitfieldExtract(packedValue, 0, 8), bitfieldExtract(packedValue, 8, 8),
                 bitfieldExtract(packedValue, 16, 8), bitfieldExtract(packedValue, 24, 8));
}
int cunnyDotSigned(ivec4 a, ivec4 b) {
    ivec4 products = a * b;
    return products.x + products.y + products.z + products.w;
}
ivec4 cunnySharedDot(int packedValue, ivec4 a, ivec4 b, ivec4 c, ivec4 d) {
    ivec4 sampleValue = cunnyUnpackSigned(packedValue);
    return ivec4(cunnyDotSigned(sampleValue, a), cunnyDotSigned(sampleValue, b),
                 cunnyDotSigned(sampleValue, c), cunnyDotSigned(sampleValue, d));
}
"""
    // Literal expansion is lossless; it avoids requiring the GLES compiler to
    // fold a function call on a packed unsigned-looking hexadecimal constant.
    // Insert at the original macro position, after the extension/declaration
    // section. Never move a GLSL extension directive after a function.
    return body.replace(macro, functions).let { withFunctions ->
        call.replace(withFunctions) { match ->
            val weights = (5..8).map { index ->
                "ivec4(" + media3CuNnySignedWeight(match.groupValues[index].removePrefix("0x").toUInt(16))
                    .joinToString(", ") + ")"
            }
            match.groupValues[1] + match.groupValues[2] + " = " + match.groupValues[3] +
                " + cunnySharedDot(" + match.groupValues[4] + ", " + weights.joinToString(", ") + ");"
        }
    }
}

/** The pinned ArtCNN convolution derives its tile from gl_WorkGroupSize and uses a
 * cooperative 3x3 halo. Shrink that tile without touching any convolution expression.
 * Keep the depth-to-space dispatch unchanged. Qualification must compare exact pixels
 * and sustained GPU time: smaller groups load relatively more halo texels.
 */
internal fun media3ArtCnnCompactPasses(passes: List<Media3ComputePass>): List<Media3ComputePass>? {
    if (passes.size != 8 || !passes.last().description.endsWith("(Depth-To-Space)")) return null
    val model = passes.first().description.substringBefore(" (")
    val planes = when (model) { "ArtCNN C4F16" -> 4; "ArtCNN C4F32" -> 8; else -> return null }
    return passes.mapIndexed { index, pass ->
        if (index == passes.lastIndex) return@mapIndexed pass
        val body = pass.source
        val scaleX = if (index == 6) 1 else if (planes == 4) 2 else 4
        val scaleY = if (index == 6) 1 else 2
        val shared = if (index == 0) "shared F inp[1][isize.y][isize.x];"
            else "shared V4 inp[$planes][isize.y][isize.x];"
        if (!pass.description.startsWith("$model (Conv2D") ||
            pass.localWidth != 12 || pass.localHeight != 16 ||
            pass.tileWidth != 12 * scaleX || pass.tileHeight != 16 * scaleY ||
            "const ivec2 ksize = ivec2(3, 3);" !in body ||
            "const ivec2 wg_size = ivec2(gl_WorkGroupSize);" !in body ||
            "const ivec2 isize = wg_size + ksize - 1;" !in body ||
            shared !in body ||
            "ivec2 base = ivec2(gl_WorkGroupID) * wg_size;" !in body ||
            "for (uint y = local_xy.y; y < isize.y; y += wg_size.y)" !in body ||
            "for (uint x = local_xy.x; x < isize.x; x += wg_size.x)" !in body ||
            "const ivec2 output_base = ivec2(gl_GlobalInvocationID) * ivec2($scaleX, $scaleY);" !in body ||
            "barrier();" !in body) return null
        pass.copy(localWidth = 8, localHeight = 8, tileWidth = 8 * scaleX, tileHeight = 8 * scaleY)
    }
}

/** Original source body is preserved, except for the float16 extension's fp32 fallback. */
internal fun media3ComputeShader(pass: Media3ComputePass, preferSharedDot: Boolean = false): String = buildString {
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
    if ("GL_EXT_spirv_intrinsics" in fragment) {
        val fallback = media3CuNnyDotProductFallback(fragment)
        append(if (preferSharedDot) media3CuNnySharedDotSource(fallback) ?: fallback else fallback)
    } else append(fragment)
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

private val preparedNeuralModels = Media3PreparedComputeCache()

/** Snapshot once per linked program's current GL context, using compute-stage limits. */
private fun media3CurrentNeuralLimits(): Media3NeuralLimits {
    val value = IntArray(1)
    fun integer(name: Int): Int {
        GLES20.glGetIntegerv(name, value, 0)
        return value[0]
    }
    fun axis(name: Int, index: Int): Int {
        GLES30.glGetIntegeri_v(name, index, value, 0)
        return value[0]
    }
    return Media3NeuralLimits(
        textureSize = integer(GLES20.GL_MAX_TEXTURE_SIZE),
        samplerUnits = minOf(integer(GLES31.GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS),
            integer(GLES20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS)),
        imageUniforms = minOf(integer(GLES31.GL_MAX_COMPUTE_IMAGE_UNIFORMS),
            integer(GLES31.GL_MAX_IMAGE_UNITS)),
        localX = axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 0),
        localY = axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 1),
        localZ = axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 2),
        invocations = integer(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS),
        groupsX = axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 0),
        groupsY = axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 1),
        groupsZ = axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 2),
        sharedMemoryBytes = integer(GLES31.GL_MAX_COMPUTE_SHARED_MEMORY_SIZE),
    ).also { GlUtil.checkGlError() }
}

internal class Media3NeuralComputeEffect(
    private val key: String,
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val preferSharedDot: Boolean = false,
    private val preferCompactArtCnn: Boolean = false,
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
        // Keep the CPU-only cache variant-specific; reference and candidate may
        // be linked back-to-back on the same device during qualification.
        val sharedDot = preferSharedDot && key in MEDIA3_CUNNY_QUANTIZED_SCALERS
        val compact = preferCompactArtCnn && key in MEDIA3_ARTCNN_SCALERS
        val cacheKey = when {
            sharedDot -> "$key:shared-dot"
            compact -> "$key:compact-workgroup"
            else -> key
        }
        val model = preparedNeuralModels.getOrLoad(cacheKey, res) {
            val source = context.resources.openRawResource(res)
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val original = media3ComputePasses(key, source) ?: return@getOrLoad null
            val passes = if (compact) media3ArtCnnCompactPasses(original) ?: return@getOrLoad null else original
            media3PrepareComputeModel(passes, sharedDot)
        } ?: throw VideoFrameProcessingException("Unsupported MPV compute model " + key)
        // A qualification request must never silently compare the reference to itself.
        if (sharedDot && model.sources.count { "ivec4 cunnySharedDot(" in it } != 2)
            throw VideoFrameProcessingException("CuNNy shared-dot candidate was not generated")
        if (compact && model.passes.take(7).any { it.localWidth != 8 || it.localHeight != 8 })
            throw VideoFrameProcessingException("ArtCNN compact workgroups were not selected")
        val limits = media3CurrentNeuralLimits()
        if (!media3NeuralModelFits(model.passes, limits))
            throw VideoFrameProcessingException("Insufficient neural compute GPU limits")
        return Media3ShaderResources().build {
            Media3NeuralComputeProgram(model.passes, targetWidth, targetHeight, limits, this, createNeuralPrograms(model))
        }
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
            val texture = media3CreateHalfFloatStorage(width, height)
            try {
                return Media3NeuralStorage(texture)
            } catch (failure: Throwable) {
                media3ShaderRollback(failure) { GlUtil.deleteTexture(texture) }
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

private fun Media3ShaderResources.createNeuralPrograms(model: Media3PreparedComputeModel): Media3NeuralPrograms {
    val compute = Array(model.passes.size) { index ->
        val pass = model.passes[index]
        val id = acquire({ compileCompute(model.sources[index]) }, { GLES31.glDeleteProgram(it) })
        Media3LinkedComputeProgram(id, Media3ComputeUniformLocations(pass.bindings) { name ->
            GLES20.glGetUniformLocation(id, name)
        }).also { GlUtil.checkGlError() }
    }
    val prepare = acquire({ media3GlProgram(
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
    ) }, GlProgram::delete)
    val combine = acquire({ media3GlProgram(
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
    ) }, GlProgram::delete)
    return Media3NeuralPrograms(compute, prepare, combine)
}

private class Media3NeuralComputeProgram(
    private val passes: List<Media3ComputePass>,
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val limits: Media3NeuralLimits,
    private val shaderResources: Media3ShaderResources,
    programs: Media3NeuralPrograms,
) : BaseGlShaderProgram(false, /* texturePoolCapacity= */ 1) {
    private val compute = programs.compute
    private val prepareLuma = programs.prepareLuma
    private val combineLuma = programs.combineLuma
    private val targetPlan = media3NeuralTargetPlan(passes)
    private var targetResources: Media3ShaderResources? = null
    private var released = false
    private var dispatches = emptyArray<Media3ComputeDispatch>()
    private var width = 1
    private var height = 1
    private var luma: Media3Intermediate? = null
    private var finalImage: Media3NeuralStorage? = null
    // BaseGlShaderProgram invokes the GL lifecycle on its processing thread.
    private val frameTargets = Media3FrameTargets()

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        check(!released) { "Neural compute program released" }
        // A linked shader program owns one GL context. Media3 recreates the
        // program on context replacement; repeated configuration of this
        // instance with the same geometry needs no new immutable textures.
        if (dispatches.isNotEmpty() && width == inputWidth && height == inputHeight) {
            val (outW, outH) = media3FitSize(width, height, targetWidth, targetHeight)
            return Size(outW, outH)
        }
        clearBuffers()
        val allocation = media3NeuralAllocation(passes, targetPlan, inputWidth, inputHeight, limits)
            ?: throw VideoFrameProcessingException("Insufficient neural compute geometry or GPU limits")
        width = inputWidth
        height = inputHeight
        val owner = Media3ShaderResources()
        targetResources = owner
        try {
            val textures = mutableMapOf<String, Media3ComputeTexture>()
            val lumaTarget = owner.acquire({ media3NeuralLumaIntermediate(width, height) }) { target ->
                media3ReleaseShaderResources(
                    { GlUtil.deleteFbo(target.fbo) },
                    { GlUtil.deleteTexture(target.texture) },
                )
            }
            luma = lumaTarget
            textures["LUMA"] = Media3ComputeTexture(lumaTarget.texture, width, height)
            // The existing image-access + texture-fetch barrier after each
            // dispatch orders all previous readers/writers before the next
            // dispatch overwrites a dead slot. No pass aliases its own inputs.
            val targets = allocation.slots.map { (w, h) ->
                owner.acquire({ Media3NeuralStorage.create(w, h) }, Media3NeuralStorage::release)
            }
            passes.forEachIndexed { index, pass ->
                pass.save?.let { name ->
                    val target = targets[targetPlan.slotByPass[index]]
                    textures[name] = Media3ComputeTexture(target.texture,
                        width * pass.widthMultiplier, height * pass.heightMultiplier)
                }
            }
            val finalWidth = allocation.finalWidth
            val finalHeight = allocation.finalHeight
            val prediction = owner.acquire({ Media3NeuralStorage.create(finalWidth, finalHeight) },
                Media3NeuralStorage::release)
            finalImage = prediction
            val configured = media3ComputeDispatches(passes, textures,
                Media3ComputeTexture(prediction.texture, finalWidth, finalHeight))
            configureUniforms(configured)
            dispatches = configured
        } catch (t: Throwable) {
            media3ShaderRollback(t) { clearBuffers() }
            if (t is GlUtil.GlException || t is VideoFrameProcessingException)
                throw VideoFrameProcessingException(
                    "Neural compute configuration failed (RGBA16F payload upper bound ${allocation.rgba16fPayloadBytes} bytes)", t)
            throw t
        }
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
        check(!released && dispatches.isNotEmpty()) { "Neural compute program not configured" }
        try {
            // Neural compute requires GLES 3.1+. Keep the independent read FBO
            // untouched and restore the caller's exact viewport on every exit.
            frameTargets.render(es3 = true) {
                val lumaTarget = checkNotNull(luma)
                val prediction = checkNotNull(finalImage)
                focus(lumaTarget.fbo, width, height)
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
                output()
                media3LinearFilter(prediction.texture)
                combineLuma.use()
                combineLuma.setSamplerTexIdUniform("uRgb", inputTexId, 0)
                combineLuma.setSamplerTexIdUniform("uPrediction", prediction.texture, 1)
                media3DrawQuad(combineLuma)
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        } finally {
            GLES31.glUseProgram(0)
        }
    }

    // Detach ownership before disposal: a failed delete may already have consumed
    // the name and a subsequent allocation could reuse that name.
    private fun clearBuffers() {
        dispatches = emptyArray()
        luma = null
        finalImage = null
        val old = targetResources
        targetResources = null
        old?.release()
    }

    override fun release() {
        if (released) return
        released = true
        try {
            media3ReleaseShaderResources({ super.release() }, { clearBuffers() }, { shaderResources.release() })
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
        if (program != 0) media3ShaderRollback(failure) { GLES31.glDeleteProgram(program) }
        if (shader != 0) media3ShaderRollback(failure) { GLES31.glDeleteShader(shader) }
        throw failure
    }
}

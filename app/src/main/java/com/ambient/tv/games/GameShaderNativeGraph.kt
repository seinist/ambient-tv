package com.ambient.tv.games

import kotlinx.serialization.Serializable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** V4 graph manifests contain only typed, signed local sources and resource identities.
 * No external preset text is interpreted on the device. */
@Serializable
data class GameShaderNativeGraph(
    val passes: List<GameShaderGraphPass>,
    val parameters: Map<String, Double> = emptyMap(),
    val textures: List<GameShaderGraphTexture> = emptyList(),
    val method: String = "direct",
)

@Serializable
data class GameShaderGraphPass(
    val sha256: String,
    val typeX: String,
    val typeY: String,
    val scaleX: Double,
    val scaleY: Double,
    val linear: Boolean = false,
    val wrap: String = "clamp_to_edge",
    val alias: String = "",
    val floatFramebuffer: Boolean = false,
    val srgbFramebuffer: Boolean = false,
)

@Serializable
data class GameShaderGraphTexture(
    val alias: String,
    val sha256: String,
    val linear: Boolean = false,
    val wrap: String = "clamp_to_edge",
)

internal object GameShaderGraphPolicy {
    const val MAX_PASSES = 16
    const val MAX_TEXTURES = 4
    const val MAX_SOURCE_BYTES = 512 * 1024
    const val MAX_TEXTURE_BYTES = 512 * 1024
    const val MAX_GRAPH_BYTES = 2 * 1024 * 1024
    val transfers = setOf("sdr", "pq", "hlg", "scrgb")
    private val hash = Regex("[0-9a-f]{64}")
    private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]{0,79}")
    private val reserved = Regex("(?i)(shader|scale|scale_type|scale_x|scale_y|scale_type_x|scale_type_y|alias|filter_linear|wrap_mode|float_framebuffer|srgb_framebuffer|mipmap_input|mipmap|repeat_mode|texture_wrap_mode|frame_count_mod)[0-9]+")
    private fun safeSymbol(s: String) = identifier.matches(s) && !reserved.matches(s) &&
        s.lowercase() !in setOf("shaders", "textures", "parameters", "feedback_pass")
    // librashader also registers both <alias>Feedback and
    // <pragma-name>Feedback, plus the corresponding size uniforms.
    // Legacy/simple pack manifests still reject all temporal images.
    // V4 graphs permit OriginalHistory0..2 and numeric pass feedback
    // PassFeedback0..15 (including the final pass). Reflected indices/count and geometry
    // independently enforce the two-image feedback budget at runtime.
    private val historyReference = Regex("\\b(?:(?:OriginalHistory|PassFeedback)[A-Za-z0-9_]*|[A-Za-z_][A-Za-z0-9_]*Feedback(?:Size)?)\\b")
    fun referencesHistory(source: String) = historyReference.containsMatchIn(source)
    private val allowedTemporalReference = Regex("(?:OriginalHistory(?:Size)?[012]|PassFeedback(?:Size)?(?:[0-9]|1[0-5]))")
    private fun unbudgetedHistory(source: String) =
        historyReference.findAll(source).any { !allowedTemporalReference.matches(it.value) }

    private val wraps = setOf("clamp_to_edge", "clamp_to_border", "repeat", "mirrored_repeat")
    private val formats = setOf(
        "R8_UNORM", "R8G8_UNORM", "R8G8B8A8_UNORM", "R8G8B8A8_SRGB",
        "R8_UINT", "R8G8_UINT", "R8G8B8A8_UINT", "R16_UINT", "R16G16_UINT", "R16G16B16A16_UINT",
        "R16_SFLOAT", "R16G16_SFLOAT", "R16G16B16A16_SFLOAT",
        "R32_SFLOAT", "R32G32_SFLOAT", "R32G32B32A32_SFLOAT",
        "R32_UINT", "R32G32_UINT", "R32G32B32A32_UINT",
        "A2B10G10R10_UNORM_PACK32", "A2R10G10B10_UNORM_PACK32",
    )

    fun sourceFile(id: String, transfer: String, i: Int) = "graph/$id-$transfer-$i.slang"
    fun textureFile(id: String, transfer: String, i: Int) = "graph/$id-$transfer-lut$i.png"

    private fun axis(type: String, scale: Double): Boolean = scale.isFinite() && when (type) {
        "source", "viewport" -> scale in 0.125..4.0
        "absolute" -> scale in 1.0..2048.0 && scale == kotlin.math.floor(scale)
        else -> false
    }

    fun valid(graph: GameShaderNativeGraph): Boolean {
        if (graph.passes.size !in 1..MAX_PASSES || graph.textures.size > MAX_TEXTURES ||
            graph.parameters.size > 32 || graph.method !in setOf("direct", "hdr-guided")) return false
        val last = graph.passes.last()
        if (last.typeX != "viewport" || last.typeY != "viewport" || last.scaleX != 1.0 || last.scaleY != 1.0) return false
        val names = HashSet<String>()
        if (graph.passes.any {
            !hash.matches(it.sha256) || !axis(it.typeX, it.scaleX) || !axis(it.typeY, it.scaleY) ||
                it.wrap !in wraps || (it.floatFramebuffer && it.srgbFramebuffer) ||
                (it.alias.isNotEmpty() && (!safeSymbol(it.alias) || !names.add(it.alias.lowercase())))
        }) return false
        if (graph.textures.any {
            !hash.matches(it.sha256) || !safeSymbol(it.alias) ||
                !names.add(it.alias.lowercase()) || it.wrap !in wraps
        }) return false
        // A texture named X_linear would duplicate a generated option for X.
        // Reflection also derives Size and Feedback names from aliases.
        val derived = HashSet<String>()
        for (pass in graph.passes.filter { it.alias.isNotEmpty() }) {
            val alias = pass.alias.lowercase()
            for (name in listOf(alias + "size", alias + "feedback", alias + "feedbacksize")) {
                if (name in names || !derived.add(name)) return false
            }
        }
        for (texture in graph.textures) {
            val alias = texture.alias.lowercase()
            for (name in listOf(alias + "size", alias + "_linear", alias + "_wrap_mode", alias + "_mipmap")) {
                if (name in names || !derived.add(name)) return false
            }
        }
        // Parameter names cannot collide with generated directives or texture options.
        if (graph.parameters.keys.map { it.lowercase() }.toSet().size != graph.parameters.size) return false
        return graph.parameters.all { (key, value) ->
            safeSymbol(key) && value.isFinite() && kotlin.math.abs(value) <= 10000 &&
                key.lowercase() !in names && key.lowercase() !in derived && key !in setOf("shaders", "textures", "parameters") &&
                !Regex("(?i)(shader|scale|scale_type|scale_x|scale_y|scale_type_x|scale_type_y|alias|filter_linear|wrap_mode|float_framebuffer|srgb_framebuffer)[0-9]+").matches(key) &&
                names.none { key.lowercase().startsWith(it + "_") }
        }
    }

    fun validSource(bytes: ByteArray): Boolean {
        if (bytes.size !in 1..MAX_SOURCE_BYTES) return false
        val s = bytes.decodeToString()
        if (!s.startsWith("#version 450") || s.split("#pragma stage vertex").size != 2 ||
            s.split("#pragma stage fragment").size != 2 ||
            s.indexOf("#pragma stage vertex") >= s.indexOf("#pragma stage fragment") ||
            Regex("(?m)^\\s*#\\s*(include|reference)\\b").containsMatchIn(s) ||
            unbudgetedHistory(s)) return false
        // Format pragmas are explicitly bounded; integer/metric surfaces retain their format.
        return Regex("(?m)^\\s*#\\s*pragma\\s+format\\s+(\\S+)").findAll(s)
            .all { it.groupValues[1] in formats }
    }

    fun validTexture(bytes: ByteArray): Boolean {
        if (bytes.size !in 33..MAX_TEXTURE_BYTES ||
            !bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) return false
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        if (header.getInt(8) != 13 || header.getInt(12) != 0x49484452) return false
        val w = header.getInt(16)
        val h = header.getInt(20)
        return w in 1..1024 && h in 1..1024 && w.toLong() * h <= 1024L * 1024 &&
            bytes[24].toInt() in setOf(8, 16) && bytes[25].toInt() in setOf(0, 2, 4, 6)
    }

    fun descriptor(graph: GameShaderNativeGraph): String {
        if (!valid(graph)) throw IOException("Invalid native shader graph")
        return buildString {
            appendLine("shaders = " + graph.passes.size)
            graph.passes.forEachIndexed { i, p ->
                appendLine("shader$i = pass$i.slang")
                appendLine("scale_type_x$i = " + p.typeX)
                appendLine("scale_type_y$i = " + p.typeY)
                appendLine("scale_x$i = " + p.scaleX)
                appendLine("scale_y$i = " + p.scaleY)
                appendLine("filter_linear$i = " + p.linear)
                appendLine("wrap_mode$i = " + p.wrap)
                if (p.alias.isNotEmpty()) appendLine("alias$i = " + p.alias)
                if (p.floatFramebuffer) appendLine("float_framebuffer$i = true")
                if (p.srgbFramebuffer) appendLine("srgb_framebuffer$i = true")
            }
            if (graph.parameters.isNotEmpty()) {
                appendLine("parameters = " + graph.parameters.keys.joinToString(";"))
                graph.parameters.forEach { (key, value) -> appendLine("$key = $value") }
            }
            if (graph.textures.isNotEmpty()) {
                appendLine("textures = " + graph.textures.joinToString(";") { it.alias })
                graph.textures.forEachIndexed { i, t ->
                    appendLine(t.alias + " = lut$i.png")
                    appendLine(t.alias + "_linear = " + t.linear)
                    appendLine(t.alias + "_wrap_mode = " + t.wrap)
                    appendLine(t.alias + "_mipmap = false")
                }
            }
        }
    }
}

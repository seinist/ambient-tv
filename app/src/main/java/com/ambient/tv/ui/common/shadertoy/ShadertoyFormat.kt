package com.ambient.tv.ui.common.shadertoy

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** A shader this renderer cannot show, with the reason the panel names. */
class ShadertoyUnsupportedException(val reason: Reason, detail: String) : IllegalArgumentException(detail) {
    enum class Reason { CUBEMAP, VOLUME, CAMERA_OR_VIDEO, FORMAT }
}

/** One entry of the shipped `presets.json` (see scripts/check_shadertoy_presets.py). */
data class ShadertoyBuiltIn(
    val preset: ShadertoyPreset,
    val shader: String,
    val channels: List<String>,
)

/** A shader as Shadertoy.com's API returns it, read into the renderer's terms. */
data class ShadertoyApiShader(
    val preset: ShadertoyPreset,
    val description: String,
    val spec: ShadertoyProgramSpec,
    /** `/media/a/<file>` paths of the images it samples; stored beside the shader as `<file>`. */
    val media: List<String>,
)

object ShadertoyFormat {
    private val json = Json { ignoreUnknownKeys = true }
    private val idPattern = Regex("[A-Za-z0-9]{4,16}")
    private val mediaPattern = Regex("/media/a/([0-9a-f]{16,128}\\.(?:png|jpg|jpeg))")
    private val legacyBuffer = Regex("/media/previz/buffer0([0-3])\\.png")
    // Shadertoy's fixed output ids of Buffer A–D.
    private val bufferOutputs = listOf("4dXGR8", "XsXGR8", "4sXGR8", "XdfGR8")
    const val DEFAULT_LICENSE = "CC BY-NC-SA 3.0"
    const val MAX_CODE_CHARS = 256 * 1024

    fun isShadertoyId(value: String): Boolean = idPattern.matches(value)

    // ---- Shipped collection ----

    fun builtIns(text: String): List<ShadertoyBuiltIn> {
        val root = json.parseToJsonElement(text).jsonObject
        require(root.int("schema") == 1) { "Unknown preset list" }
        return root["presets"]?.jsonArray.orEmpty().mapNotNull { element ->
            runCatching {
                val entry = element.jsonObject
                val id = entry.string("id")?.takeIf { it.matches(Regex("[a-z0-9][a-z0-9_-]{0,63}")) } ?: return@runCatching null
                val channels = entry["channels"]?.jsonArray?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
                    ?.takeIf { it.size == 4 } ?: return@runCatching null
                val shader = entry.string("shader")?.takeIf { it.matches(Regex("shaders/[a-z0-9_-]+\\.glsl")) } ?: return@runCatching null
                ShadertoyBuiltIn(
                    preset = ShadertoyPreset(
                        key = ShadertoyPreset.BUILT_IN_PREFIX + id,
                        name = entry.string("name") ?: id,
                        author = entry.string("author").orEmpty(),
                        license = entry.string("license"),
                        shadertoyId = entry.string("shadertoy")?.takeIf(::isShadertoyId),
                        load = entry.int("load")?.coerceIn(1, 4) ?: 2,
                    ),
                    shader = shader,
                    channels = channels,
                )
            }.getOrNull()
        }
    }

    /** Kodi's single-pass presets: audio or a texture per channel, linear and repeating like Kodi. */
    fun builtInSpec(entry: ShadertoyBuiltIn, code: String): ShadertoyProgramSpec {
        val inputs = entry.channels.map { channel ->
            when {
                channel == "audio" -> ShadertoyInput.Audio
                channel.matches(Regex("textures/[A-Za-z0-9_.-]+\\.png")) ->
                    ShadertoyInput.Image("asset:$channel", ShadertoySampler(ShadertoySampler.Filter.LINEAR, repeat = true))
                else -> null
            }
        }
        return ShadertoyProgramSpec("", listOf(ShadertoyPass(ShadertoyPass.IMAGE, code, inputs)),
            prepareAudio = "#ifdef AMBIENT_VERTEX" in code)
    }

    // ---- Shadertoy.com API ----

    /** The ids of a query answer, `{"Shaders":n,"Results":[...]}`; an `Error` answer throws. */
    fun queryResults(text: String): Pair<Int, List<String>> {
        val root = json.parseToJsonElement(text).jsonObject
        root.string("Error")?.let { throw IllegalStateException(it) }
        val results = root["Results"] ?: error("No results array")
        val ids = results.jsonArray.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(::isShadertoyId) }
        return (root.int("Shaders") ?: root.int("ShadersCount") ?: ids.size).coerceAtLeast(ids.size) to ids
    }

    /** Reads `{"Shader":{...}}` or the inner object. */
    fun apiShader(text: String): ShadertoyApiShader {
        val root = json.parseToJsonElement(text).jsonObject
        root.string("Error")?.let { throw IllegalStateException(it) }
        return apiShader(root["Shader"]?.jsonObject ?: root)
    }

    fun apiShader(shader: JsonObject): ShadertoyApiShader {
        val info = shader["info"]?.jsonObject ?: unsupported(ShadertoyUnsupportedException.Reason.FORMAT, "no info")
        val id = info.string("id")?.takeIf(::isShadertoyId) ?: unsupported(ShadertoyUnsupportedException.Reason.FORMAT, "no id")
        val passes = shader["renderpass"]?.jsonArray?.map { it.jsonObject }.orEmpty()
        var common = ""
        val media = linkedSetOf<String>()
        data class Raw(val buffer: Int, val code: String, val inputs: List<JsonObject>)
        val raws = mutableListOf<Raw>()
        val bufferIds = mutableMapOf<String, Int>()
        var bufferPosition = 0
        passes.forEach { pass ->
            val type = pass.string("type").orEmpty()
            val code = pass.string("code").orEmpty()
            if (code.length > MAX_CODE_CHARS) unsupported(ShadertoyUnsupportedException.Reason.FORMAT, "code too long")
            val inputs = pass["inputs"]?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()
            when (type) {
                "common" -> common = code
                "image" -> raws += Raw(ShadertoyPass.IMAGE, code, inputs)
                "buffer" -> {
                    val index = bufferIndex(pass, bufferPosition++)
                    outputId(pass)?.let { id ->
                        if (bufferIds.put(id, index) != null)
                            unsupported(ShadertoyUnsupportedException.Reason.FORMAT, "duplicate buffer id")
                    }
                    raws += Raw(index, code, inputs)
                }
                "sound" -> Unit // Its own audio output is never played here.
                "cubemap" -> unsupported(ShadertoyUnsupportedException.Reason.CUBEMAP, "cube map pass")
                else -> unsupported(ShadertoyUnsupportedException.Reason.FORMAT, "pass $type")
            }
        }
        val ordered = raws.filter { it.buffer != ShadertoyPass.IMAGE }.sortedBy { it.buffer } +
            raws.filter { it.buffer == ShadertoyPass.IMAGE }
        val spec = runCatching {
            ShadertoyProgramSpec(common, ordered.map { raw ->
                val channels = arrayOfNulls<ShadertoyInput>(4)
                raw.inputs.forEach { entry ->
                    val channel = requireNotNull(entry.int("channel")?.takeIf { it in 0..3 })
                    require(channels[channel] == null) { "Duplicate input channel" }
                    channels[channel] = channelInput(entry, bufferIds, media)
                }
                ShadertoyPass(raw.buffer, raw.code, channels.toList())
            })
        }.getOrElse { error ->
            if (error is ShadertoyUnsupportedException) throw error
            unsupported(ShadertoyUnsupportedException.Reason.FORMAT, error.message ?: "passes")
        }
        val code = common + spec.passes.joinToString("\n") { it.code }
        return ShadertoyApiShader(
            preset = ShadertoyPreset(
                key = ShadertoyPreset.DOWNLOADED_PREFIX + id,
                name = info.string("name")?.takeIf(String::isNotBlank) ?: id,
                author = info.string("username").orEmpty(),
                license = licenseIn(code),
                shadertoyId = id,
                // Unmeasured: multipass shaders start one step lower.
                load = if (spec.passes.size > 1) 3 else 2,
            ),
            description = info.string("description").orEmpty(),
            spec = spec,
            media = media.toList(),
        )
    }

    /** Local file name of a `/media/a/` path, or null when the path is not an image asset. */
    fun mediaFileName(path: String): String? = mediaPattern.matchEntire(path)?.groupValues?.get(1)

    /** Shadertoy's default license unless the code states another one. */
    fun licenseIn(code: String): String = when {
        code.contains("MIT License", ignoreCase = true) || code.contains("MIT licence", ignoreCase = true) -> "MIT"
        code.contains("CC0", ignoreCase = false) || code.contains("public domain", ignoreCase = true) -> "CC0"
        code.contains("Attribution-ShareAlike", ignoreCase = true) && !code.contains("NonCommercial", ignoreCase = true) -> "CC BY-SA"
        else -> DEFAULT_LICENSE
    }

    private fun channelInput(input: JsonObject, bufferIds: Map<String, Int>, media: MutableSet<String>): ShadertoyInput? {
        val type = input.string("type") ?: input.string("ctype")
        val path = input.string("filepath") ?: input.string("src")
        val sampler = input["sampler"] as? JsonObject
        return when (type) {
            "music", "musicstream", "mic" -> ShadertoyInput.Audio
            "keyboard" -> ShadertoyInput.Keyboard
            "texture" -> {
                val source = path?.takeIf { mediaFileName(it) != null }
                    ?: unsupported(ShadertoyUnsupportedException.Reason.FORMAT, "texture $path")
                media += source
                ShadertoyInput.Image(source, sampler(sampler, ShadertoySampler.Filter.MIPMAP, repeat = true, vflip = true))
            }
            "buffer" -> {
                val index = input.string("id")?.let(bufferIds::get)
                    ?: path?.let { legacyBuffer.matchEntire(it)?.groupValues?.get(1)?.toInt() }
                    ?: input.string("id")?.let(::knownBufferIndex)
                    ?: unsupported(ShadertoyUnsupportedException.Reason.FORMAT, "buffer ${input.string("id")}")
                ShadertoyInput.Buffer(index, sampler(sampler, ShadertoySampler.Filter.LINEAR, repeat = false, vflip = false))
            }
            "cubemap" -> unsupported(ShadertoyUnsupportedException.Reason.CUBEMAP, "cube map input")
            "volume" -> unsupported(ShadertoyUnsupportedException.Reason.VOLUME, "volume input")
            "webcam", "video" -> unsupported(ShadertoyUnsupportedException.Reason.CAMERA_OR_VIDEO, "$type input")
            else -> unsupported(ShadertoyUnsupportedException.Reason.FORMAT, "input $type")
        }
    }

    private fun sampler(value: JsonObject?, filter: ShadertoySampler.Filter, repeat: Boolean, vflip: Boolean) = ShadertoySampler(
        filter = when (value?.string("filter")) {
            "nearest" -> ShadertoySampler.Filter.NEAREST
            "linear" -> ShadertoySampler.Filter.LINEAR
            "mipmap" -> ShadertoySampler.Filter.MIPMAP
            else -> filter
        },
        repeat = when (value?.string("wrap")) {
            "repeat" -> true
            "clamp" -> false
            else -> repeat
        },
        vflip = when (value?.string("vflip")) {
            "true" -> true
            "false" -> false
            else -> vflip
        },
    )

    private fun outputId(pass: JsonObject): String? =
        (pass["outputs"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonObject)?.string("id") }

    private fun bufferIndex(pass: JsonObject, position: Int): Int {
        outputId(pass)?.let(::knownBufferIndex)?.let { return it }
        val name = pass.string("name").orEmpty().trim()
        Regex("(?i)buf(?:fer)?\\s*([A-D])").find(name)?.let { return it.groupValues[1].uppercase()[0] - 'A' }
        return position.coerceIn(0, 3)
    }

    /** Buffer A-D by Shadertoy's output id: "4dXGR8"... or, in newer exports, 257-260. */
    private fun knownBufferIndex(id: String): Int? =
        bufferOutputs.indexOf(id).takeIf { it >= 0 } ?: id.toIntOrNull()?.minus(257)?.takeIf { it in 0..3 }

    private fun unsupported(reason: ShadertoyUnsupportedException.Reason, detail: String): Nothing =
        throw ShadertoyUnsupportedException(reason, detail)

    private fun JsonObject.string(name: String): String? = when (val value: JsonElement? = this[name]) {
        is JsonPrimitive -> value.contentOrNull
        else -> null
    }

    private fun JsonObject.int(name: String): Int? = string(name)?.toIntOrNull()
}

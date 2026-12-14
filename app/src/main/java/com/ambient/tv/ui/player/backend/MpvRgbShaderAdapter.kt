package com.ambient.tv.ui.player.backend

/**
 * RGB-only frame routes hand mpv one RGB plane instead of separate luma and chroma planes:
 * the Vulkan AHB import with a YCbCr sampler conversion (external formats, e.g. MediaTek) and
 * the SVP resident output. `//!HOOK LUMA` and `//!HOOK CHROMA` passes never run there.
 *
 * Instead of forcing a decoder copy-back (every frame through system memory), each luma
 * shader gets RGB twins appended to the same materialised file. libplacebo runs a hook only
 * for a plane that exists, so exactly one set runs:
 * - separate planes (copy-back, raw planes, Vulkan Video): the original LUMA passes, byte-identical;
 * - one RGB plane: the RGB twins.
 *
 * Exactness on the RGB plane: the plane holds full-range R'G'B' = Y' + linear(Cb, Cr). A filter
 * that changes Y' by d leaves Cb/Cr untouched exactly when it adds d to R', G' and B'. So the
 * twins work on Y' = dot(R'G'B', K) and give back RGB + (Y'new - Y'), interpolating the source
 * RGB for a resized luma (the same as interpolating its chroma, which is linear in RGB).
 *
 * - CAS (SDR/HDR) and film grain: dedicated twins, no extra pass. The HDR CAS reads its 3x3
 *   neighbourhood from RGB in registers; the SDR CAS writes its one-channel linear luma like the
 *   LUMA version and adds the sharpened difference back in its second pass.
 * - Luma upscalers and networks (RAVU, NNEDI3, FSRCNNX, ArtCNN, CuNNy, NIS, FSR): a generic
 *   wrapper keeps the network passes untouched apart from the stage name. A first pass saves the
 *   source RGB, a second writes the one-channel luma the network expects as HOOKED, a last one
 *   recombines. The first pass shrinks to 1x1 and the others skip whenever none of the
 *   network passes would run (same WHEN expressions), so an inactive upscaler costs nothing.
 *
 * Chroma hooks (KrigBilateral, CfL) have no RGB twin: their job (chroma upsampling) was already
 * done by the sampler conversion. They stay inactive on RGB routes instead of forcing copy-back.
 */

/** BT.709 luma weights; the RGB twins of non transfer-aware shaders use them. */
internal const val MPV_RGB_LUMA_709 = "vec3(0.2126, 0.7152, 0.0722)"
/** BT.2020 luma weights for PQ/HLG sources. */
internal const val MPV_RGB_LUMA_2020 = "vec3(0.2627, 0.6780, 0.0593)"

/** Plane-code scale of a limited-range LUMA plane (219/255): film grain keeps its strength on RGB. */
private const val LIMITED_TO_FULL = "(255.0 / 219.0)"

internal const val MPV_RGB_DESC_SUFFIX = " [RGB]"

private val LUMA_TOKEN = Regex("(?<![A-Za-z0-9_])LUMA(?![A-Za-z0-9])")

private class ShaderBlock(val header: List<String>, val body: List<String>) {
    val hooks get() = header.filter { it.startsWith("//!HOOK ") }.map { it.removePrefix("//!HOOK ").trim() }
    val isPass get() = header.any { it.startsWith("//!HOOK ") }
    fun text() = (header + body).joinToString("\n")
}

private class ParsedShader(val preamble: List<String>, val blocks: List<ShaderBlock>, val trailingNewline: Boolean)

private fun parseShader(source: String): ParsedShader {
    val lines = source.split("\n").let { if (source.endsWith("\n")) it.dropLast(1) else it }
    val first = lines.indexOfFirst { it.startsWith("//!") }
    if (first < 0) return ParsedShader(lines, emptyList(), source.endsWith("\n"))
    val blocks = mutableListOf<ShaderBlock>()
    var i = first
    while (i < lines.size) {
        val header = mutableListOf<String>()
        while (i < lines.size && lines[i].startsWith("//!")) header += lines[i++]
        val body = mutableListOf<String>()
        while (i < lines.size && !lines[i].startsWith("//!")) body += lines[i++]
        blocks += ShaderBlock(header, body)
    }
    return ParsedShader(lines.subList(0, first), blocks, source.endsWith("\n"))
}

private fun appendBlocks(source: String, added: List<String>): String {
    val base = if (source.endsWith("\n")) source else source + "\n"
    return base + added.joinToString("\n", postfix = "\n")
}

private fun rgbDesc(header: List<String>, fallback: String): List<String> {
    val withDesc = if (header.any { it.startsWith("//!DESC ") }) header else header + "//!DESC $fallback"
    return withDesc.map { if (it.startsWith("//!DESC ")) it + MPV_RGB_DESC_SUFFIX else it }
}

/** Every pass hooks LUMA and nothing else: the wrapper can run the network on RGB. */
internal fun mpvRgbLumaAdaptable(source: String): Boolean {
    val passes = parseShader(source).blocks.filter { it.isPass }
    return passes.isNotEmpty() && passes.all { it.hooks == listOf("LUMA") } &&
        MPV_RGB_DESC_SUFFIX !in source
}

/** Unique per shader: two wrapped shaders in one chain never share a saved texture. */
private fun rgbTextureTag(fileName: String): String =
    fileName.substringBefore('.').uppercase().replace(Regex("[^A-Z0-9]"), "_")

/**
 * Generic wrapper for luma-only shaders (see the file header). Network passes keep their code;
 * only the stage (LUMA -> RGB, LUMA -> HOOKED) changes, so offsets and resizes stay mpv's job.
 */
internal fun mpvRgbLumaWrappedSource(source: String, fileName: String, luma: String = MPV_RGB_LUMA_709): String {
    if (!mpvRgbLumaAdaptable(source)) return source
    val parsed = parseShader(source)
    val passes = parsed.blocks.filter { it.isPass }
    val src = "AMBIENT_RGB_" + rgbTextureTag(fileName)
    // Union of the network's own conditions, evaluated on the untouched source plane.
    val conditions = passes.map { pass ->
        pass.header.firstOrNull { it.startsWith("//!WHEN ") }?.removePrefix("//!WHEN ")?.trim()
            ?.let { LUMA_TOKEN.replace(it, "HOOKED") }
    }
    val active = if (conditions.any { it == null }) "1" else {
        val distinct = conditions.filterNotNull().distinct()
        distinct.drop(1).fold(distinct.first()) { acc, c -> "$acc $c +" } + " 0 >"
    }
    val name = fileName.substringBefore('.')
    val save = """
        //!HOOK RGB
        //!BIND HOOKED
        //!SAVE $src
        //!WIDTH HOOKED.w $active * 1 $active ! * +
        //!HEIGHT HOOKED.h $active * 1 $active ! * +
        //!COMPONENTS 4
        //!DESC Ambient TV RGB adapter ($name, source)$MPV_RGB_DESC_SUFFIX
        vec4 hook() { return HOOKED_tex(HOOKED_pos); }
    """.trimIndent()
    val luma0 = """
        //!HOOK RGB
        //!BIND HOOKED
        //!WHEN $active
        //!COMPONENTS 1
        //!DESC Ambient TV RGB adapter ($name, luma)$MPV_RGB_DESC_SUFFIX
        vec4 hook() { return vec4(dot(HOOKED_tex(HOOKED_pos).rgb, $luma), 0.0, 0.0, 1.0); }
    """.trimIndent()
    val network = passes.map { pass ->
        // A pass that writes HOOKED itself (no SAVE) carries the luma in .x only. mpv refuses
        // more than three components on the RGB plane and skips the pass (ArtCNN's
        // depth-to-space declares four), so such a pass writes one, as on the LUMA plane.
        val writesHooked = pass.header.none { it.startsWith("//!SAVE ") }
        val header = rgbDesc(pass.header, name).map { line ->
            when {
                line == "//!HOOK LUMA" -> "//!HOOK RGB"
                writesHooked && RGB_OVERSIZED_COMPONENTS.matches(line) -> "//!COMPONENTS 1"
                else -> LUMA_TOKEN.replace(line, "HOOKED")
            }
        }
        ShaderBlock(header, pass.body.map { LUMA_TOKEN.replace(it, "HOOKED") }).text()
    }
    val combine = """
        //!HOOK RGB
        //!BIND HOOKED
        //!BIND $src
        //!WHEN $src.w 1 >
        //!COMPONENTS 3
        //!DESC Ambient TV RGB adapter ($name, combine)$MPV_RGB_DESC_SUFFIX
        vec4 hook() {
            vec4 rgb = ${src}_tex(${src}_pos);
            float y = HOOKED_tex(HOOKED_pos).x;
            rgb.rgb += vec3(y - dot(rgb.rgb, $luma));
            return rgb;
        }
    """.trimIndent()
    return appendBlocks(source, listOf(save, luma0) + network + combine)
}

/** Ambient TV film grain: the same noise added to R', G' and B' is luma grain. */
internal fun mpvRgbGrainSource(source: String): String {
    val pass = parseShader(source).blocks.singleOrNull { it.isPass && it.hooks == listOf("LUMA") } ?: return source
    val grain = "color.x += INTENSITY * 2.0 * g;"
    if (pass.body.none { grain in it } || MPV_RGB_DESC_SUFFIX in source) return source
    val twin = ShaderBlock(
        rgbDesc(pass.header, "film grain").map { if (it == "//!HOOK LUMA") "//!HOOK RGB" else it },
        pass.body.map { it.replace(grain, "color.rgb += vec3(INTENSITY * 2.0 * g * $LIMITED_TO_FULL);") },
    )
    return appendBlocks(source, listOf(twin.text()))
}

/**
 * Two-pass SDR CAS: pass 1 writes the linearised luma of the RGB pixel (one channel, like the
 * LUMA version), pass 2 runs the unchanged CAS on it and adds the re-encoded difference to RGB.
 */
internal fun mpvRgbCasSource(source: String, luma: String = MPV_RGB_LUMA_709): String {
    val passes = parseShader(source).blocks.filter { it.isPass }
    if (passes.size != 2 || passes.any { it.hooks != listOf("LUMA") } || MPV_RGB_DESC_SUFFIX in source) return source
    val (relin, sharpen) = passes
    val fetch = "vec4 col = HOOKED_tex(HOOKED_pos);"
    val ret = "return pix;"
    if (relin.body.none { fetch in it } || sharpen.body.count { it.trim() == ret } != 1) return source
    val lin = "AMBIENT_CAS_LIN"
    val first = ShaderBlock(
        rgbDesc(relin.header, "CAS relinearization").map { if (it == "//!HOOK LUMA") "//!HOOK RGB" else it } +
            listOf("//!SAVE $lin", "//!COMPONENTS 1"),
        relin.body.map { it.replace(fetch, "vec4 col = vec4(dot(HOOKED_tex(HOOKED_pos).rgb, $luma), 0.0, 0.0, 1.0);") },
    )
    val second = ShaderBlock(
        rgbDesc(sharpen.header, "CAS").map { if (it == "//!HOOK LUMA") "//!HOOK RGB" else it } + "//!BIND $lin",
        sharpen.body.map { line ->
            if (line.trim() == ret) line.replace(ret,
                "vec4 ambient_rgb = HOOKED_tex(HOOKED_pos);\n" +
                    "\tambient_rgb.rgb += vec3(pix.r - dot(ambient_rgb.rgb, $luma));\n" +
                    "\treturn ambient_rgb;")
            else line.replace("HOOKED_", "${lin}_")
        },
    )
    return appendBlocks(source, listOf(first.text(), second.text()))
}

/**
 * Single-pass HDR CAS: the nine taps are luma codes computed from RGB in registers (in the
 * plane's own range, so the LUT and range handling are unchanged); the result is added to RGB.
 */
internal fun mpvRgbCasHdrSource(source: String, luma: String = MPV_RGB_LUMA_2020): String {
    val pass = parseShader(source).blocks.singleOrNull { it.isPass } ?: return source
    if (pass.hooks != listOf("LUMA") || MPV_RGB_DESC_SUFFIX in source) return source
    val tap = "#define TAP(x, y) HOOKED_texOff(vec2(x, y)).r"
    val center = "float ec = pix.r;"
    val result = "pix.r = fromLinear(outL);"
    val body = pass.body
    if (body.none { it.trim() == tap } || body.none { it.trim() == center } || body.none { it.trim() == result }) return source
    val twin = ShaderBlock(
        rgbDesc(pass.header, "CAS HDR").map { if (it == "//!HOOK LUMA") "//!HOOK RGB" else it },
        body.map { line ->
            when (line.trim()) {
                tap -> "float ambientCode(vec3 rgb) { return compressRange(clamp(dot(rgb, $luma), 0.0, 1.0)); }\n" +
                    "#define TAP(x, y) ambientCode(HOOKED_texOff(vec2(x, y)).rgb)"
                center -> line.replace(center, "float ec = ambientCode(pix.rgb);")
                result -> line.replace(result, "pix.rgb += vec3((fromLinear(outL) - ec) / (compressRange(1.0) - compressRange(0.0)));")
                else -> line
            }
        },
    )
    return appendBlocks(source, listOf(twin.text()))
}

/** Which RGB twin a bundled shader gets on gpu-next. Chroma shaders and RGB hooks get none. */
internal enum class MpvRgbTwin { NONE, CAS, CAS_HDR, GRAIN, LUMA_WRAPPER }

internal fun mpvRgbTwin(shader: MpvShaderAsset, profile: MpvCasTransferProfile?): MpvRgbTwin = when {
    !shader.requiresCopyBack || shader.outputHook -> MpvRgbTwin.NONE
    shader.transferAware -> if (profile?.singlePassHdr == true) MpvRgbTwin.CAS_HDR else MpvRgbTwin.CAS
    shader.fileName.startsWith("quality_filmgrain_") -> MpvRgbTwin.GRAIN
    shader.fileName in MPV_CHROMA_ONLY_SHADER_FILES -> MpvRgbTwin.NONE
    else -> MpvRgbTwin.LUMA_WRAPPER
}

internal val MPV_CHROMA_ONLY_SHADER_FILES = setOf(
    "quality_krig_8a4798ab.glsl", "quality_cfl_lite_159c1dad.glsl", "quality_cfl_f9d12d38.glsl",
)

/** Appends the RGB twins to an already materialised (transfer, blend) source. */
private val RGB_OVERSIZED_COMPONENTS = Regex("""//!COMPONENTS [4-9]""")

internal fun mpvRgbTwinSource(shader: MpvShaderAsset, source: String, profile: MpvCasTransferProfile?): String =
    when (mpvRgbTwin(shader, profile)) {
        MpvRgbTwin.NONE -> source
        MpvRgbTwin.CAS -> mpvRgbCasSource(source)
        MpvRgbTwin.CAS_HDR -> mpvRgbCasHdrSource(source)
        MpvRgbTwin.GRAIN -> mpvRgbGrainSource(source)
        MpvRgbTwin.LUMA_WRAPPER -> mpvRgbLumaWrappedSource(source, shader.cacheFileName ?: shader.fileName)
    }

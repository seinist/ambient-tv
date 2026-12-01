package com.ambient.tv.ui.player

/** Translated GLES source is CPU-only; the live dispatch graph needs only pass metadata. */
internal class Media3PreparedComputeModel(
    val passes: List<Media3ComputePass>,
    val sources: List<String>,
) {
    val sourceChars: Long = sources.sumOf { it.length.toLong() }
}

private val SHARED_DECLARATION = Regex("""\bshared\b[^\r\n]*""")
private val ART_SHARED = Regex("""shared (F|V4) inp\[(1|4|8)]\[isize\.y]\[isize\.x];""")
private val CUNNY_SHARED = Regex("""shared (F|V4|int) G\[(1|2|3)]\[10]\[10];""")
private val FLOAT_ALIAS = Regex("""(?m)^#[ \t]*define[ \t]+F[ \t]+float[ \t]*$""")
private val VEC4_ALIAS = Regex("""(?m)^#[ \t]*define[ \t]+V4[ \t]+vec4[ \t]*$""")

/** Declared FP32 shared payload of the translated pinned kernel, not driver occupancy. */
internal fun media3ComputeSharedMemoryBytes(pass: Media3ComputePass, source: String): Long? {
    val declarations = SHARED_DECLARATION.findAll(source).map { it.value.trim() }.toList()
    if (declarations.isEmpty()) return 0L
    val declaration = declarations.singleOrNull() ?: return null
    val art = ART_SHARED.matchEntire(declaration)
    val cunny = CUNNY_SHARED.matchEntire(declaration)
    val match = art ?: cunny ?: return null
    val elementBytes = when (match.groupValues[1]) {
        "F" -> if (FLOAT_ALIAS.containsMatchIn(source)) 4L else return null
        "V4" -> if (VEC4_ALIAS.containsMatchIn(source)) 16L else return null
        "int" -> 4L
        else -> return null
    }
    val planes = match.groupValues[2].toInt()
    if (art != null) {
        // ArtCNN's translated globals retain the exact 3x3 halo definition.
        if (pass.localWidth !in 1..1024 || pass.localHeight !in 1..1024 ||
            "const ivec2 ksize = ivec2(3, 3);" !in source ||
            "const ivec2 wg_size = ivec2(gl_WorkGroupSize);" !in source ||
            "const ivec2 isize = wg_size + ksize - 1;" !in source) return null
        return elementBytes * planes * (pass.localWidth + 2) * (pass.localHeight + 2)
    }
    return elementBytes * planes * 10 * 10
}

internal fun media3PrepareComputeModel(
    passes: List<Media3ComputePass>, preferSharedDot: Boolean = false,
): Media3PreparedComputeModel? {
    val sources = passes.map { media3ComputeShader(it, preferSharedDot) }
    val metadata = passes.mapIndexed { i, pass ->
        val shared = media3ComputeSharedMemoryBytes(pass, sources[i]) ?: return null
        pass.copy(source = "", sharedMemoryBytes = shared)
    }
    return Media3PreparedComputeModel(metadata, sources)
}

/** At most the last successfully prepared bundled model, with a conservative source-size cap. */
internal class Media3PreparedComputeCache(private val maxSourceChars: Long = 2L * 1024 * 1024) {
    private class Entry(val key: String, val resource: Int, val model: Media3PreparedComputeModel)
    private var entry: Entry? = null

    @Synchronized
    fun getOrLoad(key: String, resource: Int, load: () -> Media3PreparedComputeModel?): Media3PreparedComputeModel? {
        entry?.let { if (it.key == key && it.resource == resource) return it.model }
        val model = load() ?: return null
        entry = if (model.sourceChars <= maxSourceChars) Entry(key, resource, model) else null
        return model
    }
}

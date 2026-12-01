package com.ambient.tv.ui.player

/** Translated GLES source is CPU-only; the live dispatch graph needs only pass metadata. */
internal class Media3PreparedComputeModel(
    val passes: List<Media3ComputePass>,
    val sources: List<String>,
) {
    val sourceChars: Long = sources.sumOf { it.length.toLong() }
}

internal fun media3PrepareComputeModel(
    passes: List<Media3ComputePass>, preferSharedDot: Boolean = false,
): Media3PreparedComputeModel =
    Media3PreparedComputeModel(passes.map { it.copy(source = "") },
        passes.map { media3ComputeShader(it, preferSharedDot) })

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

package com.ambient.tv.ui.common.shadertoy

/** How one iChannel is sampled, as Shadertoy's per-input sampler settings describe it. */
data class ShadertoySampler(
    val filter: Filter = Filter.LINEAR,
    val repeat: Boolean = false,
    val vflip: Boolean = false,
) {
    enum class Filter { NEAREST, LINEAR, MIPMAP }
}

/** One iChannel of a pass. Inputs the renderer cannot provide are rejected when a shader is read. */
sealed interface ShadertoyInput {
    /** 512×2 texture: row 0 the spectrum, row 1 the waveform (Shadertoy's music/mic inputs). */
    data object Audio : ShadertoyInput

    /** Shadertoy's keyboard texture; nothing is ever pressed here. */
    data object Keyboard : ShadertoyInput

    /** An image: `asset:<path>` inside the preset root, or a file name beside a downloaded shader. */
    data class Image(val source: String, val sampler: ShadertoySampler) : ShadertoyInput

    /** Output of Buffer A–D ([index] 0–3), from this frame when already drawn, else the last one. */
    data class Buffer(val index: Int, val sampler: ShadertoySampler) : ShadertoyInput
}

/** A render pass; [buffer] is 0–3 for Buffer A–D and [IMAGE] for the visible picture. */
data class ShadertoyPass(
    val buffer: Int,
    val code: String,
    val inputs: List<ShadertoyInput?>,
) {
    init {
        require(buffer == IMAGE || buffer in 0..3) { "Unknown pass $buffer" }
        require(inputs.size == 4) { "A pass has four channels" }
    }

    companion object {
        const val IMAGE = -1
    }
}

/** Everything the renderer needs for one shader: shared "Common" code, buffers in order, image last. */
data class ShadertoyProgramSpec(
    val common: String,
    val passes: List<ShadertoyPass>,
    /** Only the shipped collection may opt into the shared audio calculation in the vertex stage. */
    val prepareAudio: Boolean = false,
) {
    init {
        require(passes.isNotEmpty() && passes.last().buffer == ShadertoyPass.IMAGE) { "The image pass comes last" }
        require(passes.count { it.buffer == ShadertoyPass.IMAGE } == 1) { "One image pass" }
        val outputs = passes.map { it.buffer }.toSet()
        require(outputs.size == passes.size) { "Each buffer once" }
        require(passes.all { pass -> pass.inputs.all { it !is ShadertoyInput.Buffer || it.index in 0..3 && it.index in outputs } }) {
            "Missing buffer output"
        }
    }

    val usesAudio: Boolean get() = passes.any { pass -> pass.inputs.any { it == ShadertoyInput.Audio } }
}

/**
 * A preset in the list: the shipped Kodi collection ([key] `kodi:<id>`) or a shader downloaded
 * from Shadertoy.com ([key] `st:<shadertoy id>`).
 */
data class ShadertoyPreset(
    val key: String,
    val name: String,
    val author: String,
    val license: String? = null,
    val shadertoyId: String? = null,
    /** Relative GPU cost per pixel, 1 (light) to 4 (heavy): where the Auto size starts. */
    val load: Int = 2,
) {
    val downloaded: Boolean get() = key.startsWith(DOWNLOADED_PREFIX)

    companion object {
        const val BUILT_IN_PREFIX = "kodi:"
        const val DOWNLOADED_PREFIX = "st:"
    }
}

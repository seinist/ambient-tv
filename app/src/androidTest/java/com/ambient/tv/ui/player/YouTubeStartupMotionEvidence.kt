package com.ambient.tv.ui.player

/**
 * Evidence for a moving, textured fixture, not a decoder clock or first-vsync claim.
 * Coarse RGB quantization rejects tiny codec/color rounding noise. Both captures must
 * contain texture; a transition from a uniform black surface to a spinner cannot pass.
 */
internal fun youtubeStartupMotionEvidence(previous: IntArray, current: IntArray): Boolean {
    if (previous.size != current.size || current.size < 64) return false
    fun quantized(pixel: Int): Int =
        ((pixel ushr 20 and 15) shl 8) or ((pixel ushr 12 and 15) shl 4) or (pixel ushr 4 and 15)
    fun textured(pixels: IntArray): Boolean =
        pixels.asSequence().map(::quantized).distinct().take(17).count() >= 17
    if (!textured(previous) || !textured(current)) return false
    val changed = previous.indices.count { i ->
        val a = previous[i]
        val b = current[i]
        kotlin.math.abs((a ushr 16 and 255) - (b ushr 16 and 255)) >= 24 ||
            kotlin.math.abs((a ushr 8 and 255) - (b ushr 8 and 255)) >= 24 ||
            kotlin.math.abs((a and 255) - (b and 255)) >= 24
    }
    return changed >= maxOf(12, current.size / 20)
}

package com.ambient.tv.ui.player

/** Limits of the current compute context, never inferred from the device name. */
internal data class Media3NeuralLimits(
    val textureSize: Int,
    val samplerUnits: Int,
    val imageUniforms: Int,
    val localX: Int,
    val localY: Int,
    val localZ: Int,
    val invocations: Int,
    val groupsX: Int,
    val groupsY: Int,
    val groupsZ: Int,
    val sharedMemoryBytes: Int,
)

internal fun media3NeuralModelFits(passes: List<Media3ComputePass>, limits: Media3NeuralLimits): Boolean =
    passes.isNotEmpty() && limits.textureSize > 0 && limits.imageUniforms >= 1 &&
        limits.localZ >= 1 && limits.groupsX >= 1 && limits.groupsY >= 1 && limits.groupsZ >= 1 &&
        limits.sharedMemoryBytes > 0 &&
        passes.all { pass ->
            pass.bindings.isNotEmpty() && pass.bindings.size <= limits.samplerUnits &&
                pass.localWidth in 1..limits.localX && pass.localHeight in 1..limits.localY &&
                pass.localWidth.toLong() * pass.localHeight <= limits.invocations &&
                pass.sharedMemoryBytes in 0L..limits.sharedMemoryBytes.toLong() &&
                pass.tileWidth > 0 && pass.tileHeight > 0 &&
                pass.widthMultiplier > 0 && pass.heightMultiplier > 0
        }

internal data class Media3NeuralAllocation(
    val slots: List<Pair<Int, Int>>,
    val finalWidth: Int,
    val finalHeight: Int,
    // Payload upper bound only: driver padding, decoder/output pools and other GL resources are
    // not included. LUMA may use a narrower format. GLES exposes no portable free-VRAM budget.
    val rgba16fPayloadBytes: Long,
)

/** Validate every dispatch and resolve physical extents before allocating any of the targets. */
internal fun media3NeuralAllocation(
    passes: List<Media3ComputePass>, plan: Media3NeuralTargetPlan,
    width: Int, height: Int, limits: Media3NeuralLimits,
): Media3NeuralAllocation? {
    if (!media3NeuralModelFits(passes, limits) || width !in 1..limits.textureSize ||
        height !in 1..limits.textureSize || plan.slotByPass.size != passes.size) return null
    var texels = width.toLong() * height
    val maxTexels = Long.MAX_VALUE / 8 // RGBA16F bytes per texel
    if (texels > maxTexels) return null
    fun extent(w: Int, h: Int): Pair<Int, Int>? {
        val x = width.toLong() * w
        val y = height.toLong() * h
        if (x !in 1..limits.textureSize.toLong() || y !in 1..limits.textureSize.toLong()) return null
        return x.toInt() to y.toInt()
    }
    fun charge(size: Pair<Int, Int>): Boolean {
        val count = size.first.toLong() * size.second
        if (count > maxTexels - texels) return false
        texels += count
        return true
    }
    val slots = plan.slotSizes.map { (w, h) ->
        val size = extent(w, h) ?: return null
        if (!charge(size)) return null
        size
    }
    val last = passes.last()
    val final = extent(last.widthMultiplier, last.heightMultiplier) ?: return null
    if (!charge(final)) return null
    for ((i, pass) in passes.withIndex()) {
        val output = extent(pass.widthMultiplier, pass.heightMultiplier) ?: return null
        if (pass.save == null) {
            if (i != passes.lastIndex || plan.slotByPass[i] != -1) return null
        } else {
            if (i == passes.lastIndex || slots.getOrNull(plan.slotByPass[i]) != output) return null
        }
        // ceil(output / tile), without addition overflow or a floating-point conversion.
        if ((output.first - 1) / pass.tileWidth + 1 > limits.groupsX ||
            (output.second - 1) / pass.tileHeight + 1 > limits.groupsY) return null
    }
    return Media3NeuralAllocation(slots, final.first, final.second, texels * 8)
}

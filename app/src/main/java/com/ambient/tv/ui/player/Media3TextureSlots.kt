package com.ambient.tv.ui.player

/** A pass whose named output can share a same-size, same-format texture with other passes. */
internal data class Media3TexturePass(val inputs: List<String>, val output: String?)

/** A negative slot leaves that pass's output in a separate, caller-owned render target. */
internal class Media3TextureSlotPlan(val slotByPass: IntArray, val slotCount: Int)

/**
 * Plan once, before allocating GL textures. Inputs without an earlier producer are external.
 * Each write is a new value, even when a model reuses an output name such as MODEL1.
 * A slot becomes free only after its last reader: that reader must never render into the
 * texture it is sampling. Null outputs still consume inputs but do not enter the pool.
 */
internal fun media3TextureSlotPlan(
    passes: List<Media3TexturePass>, simultaneous: IntRange? = null,
): Media3TextureSlotPlan {
    if (simultaneous != null) {
        require(!simultaneous.isEmpty() && simultaneous.first >= 0 && simultaneous.last < passes.size)
        val outputs = simultaneous.map { requireNotNull(passes[it].output) }
        require(outputs.distinct().size == outputs.size)
        require(simultaneous.none { index -> passes[index].inputs.any { it in outputs } })
    }
    // Every output of a simultaneous group is live at least through the group end.
    val lastUse = IntArray(passes.size) { if (simultaneous != null && it in simultaneous) simultaneous.last else it }
    val producers = mutableMapOf<String, Int>()
    passes.forEachIndexed { index, pass ->
        pass.inputs.forEach { name ->
            producers[name]?.let { lastUse[it] = if (simultaneous != null && index in simultaneous) simultaneous.last else index }
        }
        pass.output?.let { producers[it] = index }
    }

    val slotByPass = IntArray(passes.size) { -1 }
    val occupiedUntil = mutableListOf<Int>()
    passes.forEachIndexed { index, pass ->
        if (pass.output != null) {
            val free = occupiedUntil.indexOfFirst { it < index }
            val slot = if (free >= 0) free else occupiedUntil.size
            if (free >= 0) occupiedUntil[slot] = lastUse[index]
            else occupiedUntil += lastUse[index]
            slotByPass[index] = slot
        }
    }
    return Media3TextureSlotPlan(slotByPass, occupiedUntil.size)
}

/** Resolve each logical sampler to its physical slot before the frame loop.
 * -1 denotes the caller's external input, never a render-target slot.
 * Resolve reads before writes: a pass may replace an existing logical name.
 */
internal fun media3TextureInputSlots(
    passes: List<Media3TexturePass>, plan: Media3TextureSlotPlan, externalInput: String,
): Array<IntArray> {
    require(passes.size == plan.slotByPass.size)
    val producers = mutableMapOf<String, Int>()
    return Array(passes.size) { index ->
        val pass = passes[index]
        val outputSlot = plan.slotByPass[index]
        val inputs = IntArray(pass.inputs.size) { sampler ->
            val name = pass.inputs[sampler]
            val slot = producers[name] ?: if (name == externalInput) -1
                else error("Unresolved texture input: $name")
            check(slot < 0 || slot != outputSlot) { "Pass samples its own output" }
            slot
        }
        pass.output?.let {
            check(outputSlot in 0 until plan.slotCount)
            producers[it] = outputSlot
        }
        inputs
    }
}

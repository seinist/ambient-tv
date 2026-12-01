package com.ambient.tv.ui.player

import com.ambient.tv.data.local.Media3ImageOptions

/** Only source fields consumed by the CPU planner. Codec/DRM/DV eligibility is checked separately. */
internal data class Media3PlanningSource(
    val width: Int,
    val height: Int,
    val pixelWidthHeightRatio: Float,
    val rotationDegrees: Int,
    val frameRate: Float,
    val colorTransfer: Int?,
)

/** Snapshot of the admitted options and the confirmed (not predicted) render target. */
internal data class Media3ChainPlanningInput(
    val options: Media3ImageOptions,
    val source: Media3PlanningSource?,
    val outputWidth: Int,
    val outputHeight: Int,
)

internal data class Media3ChainPlan(
    val stages: List<Media3Stage>,
    val exclusions: List<Media3FilterBudgetExclusion>,
    val reductions: List<Media3EffectReduction>,
    val fused: List<Media3FusedStage>,
    val workloadSignature: String?,
) {
    companion object {
        val EMPTY = Media3ChainPlan(emptyList(), emptyList(), emptyList(), emptyList(), null)
    }
}

/** One CPU-only entry per player, owned by its application looper. Never stores GL resources. */
internal class Media3ChainPlanningCache(
    private val build: (Media3ChainPlanningInput) -> Media3ChainPlan = ::media3PlanChain,
) {
    private var last: Pair<Media3ChainPlanningInput, Media3ChainPlan>? = null

    fun get(input: Media3ChainPlanningInput): Media3ChainPlan {
        last?.let { if (it.first == input) return it.second }
        val plan = build(input)
        last = input to plan
        return plan
    }

    fun clear() { last = null }
}

/** Pure planning: no player, context, surface ownership, GPU objects or live capability state. */
internal fun media3PlanChain(input: Media3ChainPlanningInput): Media3ChainPlan {
    if (!input.options.enabled) return Media3ChainPlan.EMPTY
    val effective = input.options
    val format = input.source
    val outputWidth = input.outputWidth
    val outputHeight = input.outputHeight
    // Scalers only run while the fitted picture is larger than the source: never past the display.
    val upscaling = format?.let { source ->
        media3NeedsUpscaling(source.width, source.height, outputWidth, outputHeight,
            source.pixelWidthHeightRatio, source.rotationDegrees)
    } == true
    val downscaling = format?.let { source ->
        media3NeedsDownscaling(source.width, source.height, outputWidth, outputHeight,
            source.pixelWidthHeightRatio, source.rotationDegrees)
    } == true
    val configuredStages = media3EffectPlan(effective, upscaling, downscaling = downscaling)
    val fps = format?.frameRate ?: 0f
    // Media3 rotates and expands non-square pixels before custom effects run. The raw
    // format is conservative for decoder crops, but must include that expansion for budgets.
    val processingInputSize = format?.let {
        media3ProcessingInputSize(it.width, it.height, it.pixelWidthHeightRatio, it.rotationDegrees)
    } ?: (0 to 0)
    // NIS, RAVU and the EWA/wide kernels at most 4K30 output; above that they run as Catmull-Rom.
    val heavyScaleAllowed = !upscaling || media3HeavyScalerBudgetAllows(outputWidth, outputHeight, fps)
    val heavyDownscaleAllowed = !downscaling || media3HeavyDownscaleBudgetAllows(
        processingInputSize.first, processingInputSize.second, outputWidth, outputHeight, fps)
    val ssimDownAllowed = !downscaling || media3SsimDownBudgetAllows(
        processingInputSize.first, processingInputSize.second, outputWidth, outputHeight, fps)
    val ssimSuperAllowed = !upscaling || media3SsimSuperBudgetAllows(
        processingInputSize.first, processingInputSize.second, outputWidth, outputHeight, fps)
    val anime4kAllowed = !upscaling || format?.let { source ->
        // The CNN's 2x feature grid assumes square pixels and an unrotated source.
        // Keep Media3's normal geometry path for anamorphic or rotated tracks.
        source.rotationDegrees % 180 == 0 && source.pixelWidthHeightRatio == 1f &&
            media3Anime4kBudgetAllows(effective.scaler, source.width, source.height,
                outputWidth, outputHeight, fps)
    } == true
    val fsrcnnxAllowed = !upscaling || format?.let { source ->
        source.rotationDegrees % 180 == 0 && source.pixelWidthHeightRatio == 1f &&
            media3FsrcnnxBudgetAllows(effective.scaler, source.width, source.height,
                outputWidth, outputHeight, fps)
    } == true
    val nnedi3Allowed = !upscaling || format?.let { source ->
        source.rotationDegrees % 180 == 0 && source.pixelWidthHeightRatio == 1f &&
            media3Nnedi3BudgetAllows(effective.scaler, source.width, source.height,
                outputWidth, outputHeight, fps)
    } == true
    val computeAllowed = !upscaling || format?.let { source ->
        source.rotationDegrees % 180 == 0 && source.pixelWidthHeightRatio == 1f &&
            media3NeuralComputeBudgetAllows(effective.scaler, source.width, source.height,
                outputWidth, outputHeight, fps)
    } == true
    val candidateStages = media3EffectPlan(effective, upscaling,
        heavyScaleAllowed = heavyScaleAllowed, downscaling = downscaling,
        heavyDownscaleAllowed = heavyDownscaleAllowed, ssimDownAllowed = ssimDownAllowed,
        ssimSuperAllowed = ssimSuperAllowed, anime4kAllowed = anime4kAllowed,
        fsrcnnxAllowed = fsrcnnxAllowed, nnedi3Allowed = nnedi3Allowed,
        computeAllowed = computeAllowed)
    // Budget the real stage order after scaler fallbacks. Cleanup reads source pixels;
    // sharpening/grain read the fitted GPU output, or the source with display-only scaling.
    val budget = media3ApplyFilterBudget(candidateStages,
        sourceWidth = processingInputSize.first, sourceHeight = processingInputSize.second,
        outputWidth = outputWidth, outputHeight = outputHeight, fps = fps)
    val stages = budget.stages
    // Keep the original workload signature format for saved acceptance decisions.
    val workload = if (stages.isEmpty()) null else media3RenderWorkloadSignature(stages,
        sourceWidth = processingInputSize.first, sourceHeight = processingInputSize.second,
        outputWidth = outputWidth, outputHeight = outputHeight, fps = fps,
        colorTransfer = format?.colorTransfer)
    return Media3ChainPlan(stages, budget.excluded,
        media3EffectReductions(configuredStages, stages), media3FusedStages(stages), workload)
}
